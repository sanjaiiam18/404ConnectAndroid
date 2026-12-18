package com.os404.connect.core.network

import com.os404.connect.core.common.model.ConnectedDeviceInfo
import com.os404.connect.core.common.model.ConnectionDiagnostics
import com.os404.connect.core.common.model.ConnectionEvent
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.model.DiscoveredDevice
import com.os404.connect.core.common.model.PendingPairingSession
import com.os404.connect.core.database.TrustStatus
import com.os404.connect.core.protocol.DeviceStatusPayload
import com.os404.connect.core.protocol.DeviceStatusUpdatePayload
import com.os404.connect.core.protocol.DisconnectPayload
import com.os404.connect.core.protocol.HeartbeatPayload
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.protocol.Packet
import com.os404.connect.core.protocol.PacketFramer
import com.os404.connect.core.protocol.PacketType
import com.os404.connect.core.protocol.PairAcceptPayload
import com.os404.connect.core.protocol.PairRejectPayload
import com.os404.connect.core.protocol.PairRequestPayload
import com.os404.connect.core.protocol.PairingQrPayload
import com.os404.connect.core.protocol.ProtocolConstants
import com.os404.connect.core.security.DeviceIdentityProvider
import com.os404.connect.core.security.LocalDeviceIdentity
import com.os404.connect.core.security.PairingCrypto
import com.os404.connect.core.security.PinningSslContextFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.math.min

/**
 * Callback interface decoupling [MtlsSessionController] from Android Context / Room so the
 * full mTLS 1.3 handshake, pairing, heartbeat, and reconnection engine can be tested directly
 * against the Rust `404-connectd` daemon in pure JVM integration tests.
 */
interface SessionTrustDelegate {
    suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus
    suspend fun onPaired(
        identity: IdentityPayload,
        ipAddress: String,
        tcpPort: Int
    )
    suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int)
    suspend fun onLastSync(deviceId: String)
}

data class ActiveHostTarget(
    val deviceId: String,
    val host: String,
    val port: Int,
    val expectedFingerprint: String
)

class MtlsSessionController(
    private val identityProvider: DeviceIdentityProvider,
    private val trustDelegate: SessionTrustDelegate,
    private val connectTimeoutMs: Int = 8_000,
    private val heartbeatIntervalMs: Long = 15_000L,
    private val baseReconnectDelayMs: Long = 2_000L,
    private val maxReconnectDelayMs: Long = 60_000L
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _connectedDevice = MutableStateFlow<ConnectedDeviceInfo?>(null)
    val connectedDevice: StateFlow<ConnectedDeviceInfo?> = _connectedDevice.asStateFlow()

    private val _pendingPairing = MutableStateFlow<PendingPairingSession?>(null)
    val pendingPairing: StateFlow<PendingPairingSession?> = _pendingPairing.asStateFlow()

    private val _diagnostics = MutableStateFlow(ConnectionDiagnostics())
    val diagnostics: StateFlow<ConnectionDiagnostics> = _diagnostics.asStateFlow()

    private val _events = MutableSharedFlow<ConnectionEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ConnectionEvent> = _events.asSharedFlow()

    private val _incomingPackets = MutableSharedFlow<Pair<String, Packet>>(extraBufferCapacity = 128)
    val incomingPackets: SharedFlow<Pair<String, Packet>> = _incomingPackets.asSharedFlow()

    private var activeSocket: SSLSocket? = null
    private var sessionJob: Job? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var pairingTimeoutJob: Job? = null

    private var activePeerCertDer: ByteArray? = null
    private var activeChallenge: String? = null
    private var activePairingExpiresAt: Long = 0L
    private var lastTrustedTarget: ActiveHostTarget? = null
    private var autoReconnectEnabled: Boolean = true
    private var manualDisconnectRequested: Boolean = false

    fun setAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
    }

    fun activePeerTarget(): ActiveHostTarget? = lastTrustedTarget

    suspend fun sendSyncPacket(packet: Packet): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val sock = activeSocket ?: throw IllegalStateException("No active mTLS session")
            if (sock.isClosed || _connectionState.value != ConnectionState.CONNECTED) {
                throw IllegalStateException("mTLS session is not connected")
            }
            sendPacket(sock, packet)
        }
    }

    /**
     * Open an independent certificate-pinned mTLS 1.3 TCP stream (for `404B` binary file transfers)
     * without affecting the control session socket state.
     */
    suspend fun openBinaryMtlsStream(
        host: String,
        port: Int,
        expectedFingerprint: String
    ): Result<SSLSocket> = withContext(Dispatchers.IO) {
        runCatching {
            val local = identityProvider.getOrCreateIdentity()
            createConfiguredMtlsSocket(local, host, port, expectedFingerprint)
        }
    }

    /**
     * Step 2-3 of QR pairing:
     * Parse QR payload, connect over pinned mTLS 1.3, exchange `device.identity`,
     * compute the symmetric 6-digit SAS code, and wait for explicit local approval.
     */
    suspend fun startQrPairing(qrUri: String): Result<PendingPairingSession> = withContext(Dispatchers.IO) {
        runCatching {
            val qr = PairingQrPayload.fromUri(qrUri)
            val local = identityProvider.getOrCreateIdentity()
            if (qr.deviceId == local.deviceId) {
                throw IllegalArgumentException("Cannot pair with self")
            }

            val parsedAddrs = qr.addrs.mapNotNull(::parseHostPort)
            if (parsedAddrs.isEmpty()) {
                throw IllegalArgumentException("QR payload contains no valid socket addresses")
            }

            closeCurrentSession(sendDisconnect = false, reason = "starting new pairing", preserveReconnect = false)
            manualDisconnectRequested = false

            var lastErr: Throwable? = null
            var session: PendingPairingSession? = null
            for ((host, port) in parsedAddrs) {
                for (attempt in 0..1) {
                    try {
                        val sock = openPinnedMtlsSocket(local, host, port, qr.certFingerprint)
                        session = completeIdentityAndEnterPairing(
                            socket = sock,
                            local = local,
                            host = host,
                            port = port,
                            expectedDeviceId = qr.deviceId,
                            expectedFingerprint = qr.certFingerprint,
                            challenge = qr.challenge,
                            expiresAt = qr.expiresAt
                        )
                        break
                    } catch (e: Throwable) {
                        lastErr = e
                        if (attempt == 0 && isTlsPeerCloseEof(e)) {
                            delay(150)
                            continue
                        }
                        break
                    }
                }
                if (session != null) break
            }
            session ?: throw (lastErr ?: IllegalStateException("Unable to reach any advertised address"))
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(recordConnectionFailure(it, "QR pairing failed")) }
        )
    }

    /**
     * Initiate interactive pairing with a peer discovered over mDNS/UDP.
     */
    suspend fun startDiscoveredPairing(device: DiscoveredDevice): Result<PendingPairingSession> = withContext(Dispatchers.IO) {
        runCatching {
            val local = identityProvider.getOrCreateIdentity()
            if (device.deviceId == local.deviceId) {
                throw IllegalArgumentException("Cannot pair with self")
            }
            closeCurrentSession(sendDisconnect = false, reason = "starting pairing", preserveReconnect = false)
            manualDisconnectRequested = false

            val challenge = PairingCrypto.generateChallenge()
            val expiresAt = (System.currentTimeMillis() / 1000L) + ProtocolConstants.PAIRING_CHALLENGE_TTL_SECS

            var lastErr: Throwable? = null
            var session: PendingPairingSession? = null
            for (attempt in 0..1) {
                try {
                    val socket = openPinnedMtlsSocket(local, device.ipAddress, device.tcpPort, device.certFingerprint)
                    session = completeIdentityAndEnterPairing(
                        socket = socket,
                        local = local,
                        host = device.ipAddress,
                        port = device.tcpPort,
                        expectedDeviceId = device.deviceId,
                        expectedFingerprint = device.certFingerprint,
                        challenge = challenge,
                        expiresAt = expiresAt
                    )
                    break
                } catch (e: Throwable) {
                    lastErr = e
                    if (attempt == 0 && isTlsPeerCloseEof(e)) {
                        delay(150)
                        continue
                    }
                    throw e
                }
            }
            session ?: throw (lastErr ?: IllegalStateException("Pairing connection failed"))
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(recordConnectionFailure(it, "Pairing connection failed")) }
        )
    }

    /**
     * Step 4 of pairing: User explicitly confirms the 6-digit verification code on Android.
     * Signs the canonical pairing transcript and sends `device.pair.request` (or `device.pair.accept`
     * if this device was the responder to an incoming request).
     */
    suspend fun approvePendingPairing(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val pending = _pendingPairing.value
                ?: throw IllegalStateException("No pending pairing session")
            val sock = activeSocket
                ?: throw IllegalStateException("TLS session closed")
            val local = identityProvider.getOrCreateIdentity()

            val now = System.currentTimeMillis() / 1000L
            if (now > pending.expiresAtEpochSecs) {
                throw IllegalStateException("Pairing challenge expired")
            }

            if (!pending.isIncoming) {
                val transcript = PairingCrypto.pairingTranscript(
                    initiatorId = local.deviceId,
                    initiatorFp = local.certFingerprint,
                    responderId = pending.peerDeviceId,
                    responderFp = pending.peerFingerprint,
                    challenge = pending.challenge
                )
                val sigB64 = PairingCrypto.signTranscriptBase64(local.privateKey, transcript)
                val req = PairRequestPayload(
                    deviceId = local.deviceId,
                    deviceName = local.deviceName,
                    certFingerprint = local.certFingerprint,
                    challenge = pending.challenge,
                    verificationCode = pending.verificationCode,
                    signature = sigB64,
                    expiresAt = pending.expiresAtEpochSecs
                )
                sendPacket(sock, Packet.create(PacketType.DEVICE_PAIR_REQUEST, req))
                _pendingPairing.value = pending.copy(
                    userApprovedLocal = true,
                    awaitingRemoteApproval = true
                )
            } else {
                val transcript = PairingCrypto.pairingTranscript(
                    initiatorId = pending.peerDeviceId,
                    initiatorFp = pending.peerFingerprint,
                    responderId = local.deviceId,
                    responderFp = local.certFingerprint,
                    challenge = pending.challenge
                )
                val sigB64 = PairingCrypto.signTranscriptBase64(local.privateKey, transcript)
                val peerIdentity = IdentityPayload(
                    deviceId = pending.peerDeviceId,
                    deviceName = pending.peerDeviceName,
                    deviceType = pending.peerDeviceType,
                    protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
                    tcpPort = pending.peerTcpPort,
                    certFingerprint = pending.peerFingerprint,
                    capabilities = emptyList()
                )
                trustDelegate.onPaired(peerIdentity, pending.peerIpAddress, pending.peerTcpPort)
                sendPacket(
                    sock,
                    Packet.create(
                        PacketType.DEVICE_PAIR_ACCEPT,
                        PairAcceptPayload(
                            deviceId = local.deviceId,
                            certFingerprint = local.certFingerprint,
                            challenge = pending.challenge,
                            verificationCode = pending.verificationCode,
                            signature = sigB64
                        )
                    )
                )
                promoteSessionToConnected(sock, peerIdentity, pending.peerIpAddress, pending.peerTcpPort)
            }
        }
    }

    suspend fun rejectOrCancelPairing(reason: String = "cancelled by user") = withContext(Dispatchers.IO) {
        val pending = _pendingPairing.value
        val sock = activeSocket
        val local = identityProvider.getOrCreateIdentity()
        if (pending != null && sock != null && !sock.isClosed) {
            runCatching {
                sendPacket(
                    sock,
                    Packet.create(
                        PacketType.DEVICE_PAIR_REJECT,
                        PairRejectPayload(deviceId = local.deviceId, reason = reason)
                    )
                )
            }
        }
        _pendingPairing.value = null
        closeCurrentSession(sendDisconnect = false, reason = reason, preserveReconnect = false)
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    /**
     * Connect to an already-trusted device over pinned mTLS 1.3.
     */
    suspend fun connectToTrustedDevice(
        deviceId: String,
        host: String,
        port: Int,
        expectedFingerprint: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val trustStatus = trustDelegate.checkTrust(deviceId, expectedFingerprint)
            if (trustStatus != TrustStatus.TRUSTED) {
                throw SecurityException("Refusing connection: trust status is $trustStatus")
            }

            closeCurrentSession(sendDisconnect = false, reason = "switching connection", preserveReconnect = false)
            manualDisconnectRequested = false
            lastTrustedTarget = ActiveHostTarget(deviceId, host, port, expectedFingerprint.lowercase())

            val local = identityProvider.getOrCreateIdentity()
            var connectedSock: SSLSocket? = null
            var peerIdentityResult: IdentityPayload? = null
            for (attempt in 0..1) {
                try {
                    val socket = openPinnedMtlsSocket(local, host, port, expectedFingerprint)
                    _connectionState.value = ConnectionState.AUTHENTICATING
                    _diagnostics.update { it.copy(state = ConnectionState.AUTHENTICATING, lastError = null) }
                    peerIdentityResult = performIdentityExchange(socket, local, deviceId, expectedFingerprint)
                    connectedSock = socket
                    break
                } catch (e: Throwable) {
                    if (attempt == 0 && isTlsPeerCloseEof(e)) {
                        delay(150)
                        continue
                    }
                    throw e
                }
            }
            val socket = connectedSock ?: throw IllegalStateException("Connection failed")
            val peerIdentity = peerIdentityResult ?: throw IllegalStateException("Identity exchange failed")
            val peerTrust = trustDelegate.checkTrust(peerIdentity.deviceId, peerIdentity.certFingerprint)
            if (peerTrust != TrustStatus.TRUSTED) {
                runCatching {
                    sendPacket(
                        socket,
                        Packet.create(PacketType.DEVICE_DISCONNECT, DisconnectPayload("device trust status is $peerTrust"))
                    )
                }
                socket.close()
                throw SecurityException("Peer rejected: trust status $peerTrust")
            }

            trustDelegate.onLastSeen(peerIdentity.deviceId, host, port)
            promoteSessionToConnected(socket, peerIdentity, host, port)
            startSessionReadAndHeartbeatLoops(socket, peerIdentity, host, port, isTrustedInit = true)
            Unit
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(recordConnectionFailure(it, "Connection failed")) }
        )
    }

    private fun recordConnectionFailure(err: Throwable, fallback: String): Throwable {
        val msg = formatTransportError(err, fallback)
        _connectionState.value = ConnectionState.ERROR
        _diagnostics.update { it.copy(state = ConnectionState.ERROR, lastError = msg) }
        _events.tryEmit(ConnectionEvent.Error(msg))
        return if (err is SSLException) SSLException(msg, err) else err
    }

    suspend fun disconnectGracefully(reason: String = "disconnected by user") = withContext(Dispatchers.IO) {
        manualDisconnectRequested = true
        reconnectJob?.cancel()
        reconnectJob = null
        lastTrustedTarget = null
        closeCurrentSession(sendDisconnect = true, reason = reason, preserveReconnect = false)
        _connectionState.value = ConnectionState.DISCONNECTED
        _diagnostics.update { it.copy(state = ConnectionState.DISCONNECTED, reconnectAttempt = 0) }
    }

    suspend fun notifyDeviceRevoked(deviceId: String) = withContext(Dispatchers.IO) {
        if (_connectedDevice.value?.deviceId == deviceId || _pendingPairing.value?.peerDeviceId == deviceId) {
            manualDisconnectRequested = true
            reconnectJob?.cancel()
            lastTrustedTarget = null
            closeCurrentSession(
                sendDisconnect = true,
                reason = "device unpaired and revoked",
                preserveReconnect = false
            )
            _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    fun onNetworkAvailable() {
        val target = lastTrustedTarget ?: return
        if (manualDisconnectRequested || !autoReconnectEnabled) return
        if (_connectionState.value == ConnectionState.RECONNECTING || _connectionState.value == ConnectionState.ERROR) {
            scheduleReconnect(target, immediate = true)
        }
    }

    private fun openPinnedMtlsSocket(
        local: LocalDeviceIdentity,
        host: String,
        port: Int,
        expectedFingerprint: String
    ): SSLSocket {
        _connectionState.value = ConnectionState.CONNECTING
        _diagnostics.update { it.copy(state = ConnectionState.CONNECTING, lastError = null) }

        val sslSocket = createConfiguredMtlsSocket(local, host, port, expectedFingerprint)
        try {
            val peerCert = sslSocket.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: throw SecurityException("Peer presented no TLS certificate")
            activePeerCertDer = peerCert.encoded
            activeSocket = sslSocket

            _diagnostics.update {
                it.copy(
                    tlsVersion = sslSocket.session.protocol,
                    cipherSuite = sslSocket.session.cipherSuite
                )
            }
            return sslSocket
        } catch (t: Throwable) {
            runCatching { sslSocket.close() }
            throw t
        }
    }

    private fun createConfiguredMtlsSocket(
        local: LocalDeviceIdentity,
        host: String,
        port: Int,
        expectedFingerprint: String
    ): SSLSocket {
        val sslContext = PinningSslContextFactory.createClientSslContext(local, expectedFingerprint)
        val rawSocket = java.net.Socket()
        var sslSocket: SSLSocket? = null
        try {
            rawSocket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            rawSocket.tcpNoDelay = true
            rawSocket.soTimeout = 0

            val sock = sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
            sslSocket = sock
            sock.enabledProtocols = sock.supportedProtocols.filter { it == "TLSv1.3" }
                .ifEmpty { listOf("TLSv1.3") }
                .toTypedArray()
            val params = sock.sslParameters
            runCatching { params.serverNames = listOf(SNIHostName("404connect.local")) }
            sock.sslParameters = params
            sock.soTimeout = connectTimeoutMs
            sock.startHandshake()
            sock.soTimeout = 0
            return sock
        } catch (t: Throwable) {
            runCatching { sslSocket?.close() ?: rawSocket.close() }
            throw t
        }
    }

    private suspend fun performIdentityExchange(
        socket: SSLSocket,
        local: LocalDeviceIdentity,
        expectedDeviceId: String,
        expectedFingerprint: String
    ): IdentityPayload {
        val localIdentity = IdentityPayload(
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            deviceType = local.deviceType,
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            tcpPort = ProtocolConstants.DEFAULT_TCP_PORT,
            certFingerprint = local.certFingerprint,
            capabilities = listOf("clipboard", "notifications", "file_transfer", "battery", "media")
        )
        val response = try {
            sendPacket(socket, Packet.create(PacketType.DEVICE_IDENTITY, localIdentity))
            socket.soTimeout = connectTimeoutMs
            PacketFramer.readPacket(socket.inputStream).also {
                socket.soTimeout = 0
            }
        } catch (t: Throwable) {
            runCatching { socket.close() }
            throw t
        }
        _diagnostics.update { it.copy(packetsReceived = it.packetsReceived + 1) }

        if (response.packetType == PacketType.DEVICE_DISCONNECT) {
            val disc = response.parsePayload<DisconnectPayload>()
            socket.close()
            throw IllegalStateException("Connection rejected: ${disc.reason}")
        }
        if (response.packetType != PacketType.DEVICE_IDENTITY) {
            socket.close()
            throw IllegalStateException("Expected device.identity, got ${response.packetType.wireName}")
        }
        val peerIdentity = response.parsePayload<IdentityPayload>().also { it.validate() }
        if (peerIdentity.certFingerprint.lowercase() != expectedFingerprint.lowercase()) {
            socket.close()
            throw SecurityException("Identity fingerprint does not match TLS certificate")
        }
        if (peerIdentity.deviceId != expectedDeviceId) {
            socket.close()
            throw SecurityException("Peer device_id ${peerIdentity.deviceId} != expected $expectedDeviceId")
        }
        return peerIdentity
    }

    private suspend fun completeIdentityAndEnterPairing(
        socket: SSLSocket,
        local: LocalDeviceIdentity,
        host: String,
        port: Int,
        expectedDeviceId: String,
        expectedFingerprint: String,
        challenge: String,
        expiresAt: Long
    ): PendingPairingSession {
        _connectionState.value = ConnectionState.AUTHENTICATING
        val peerIdentity = performIdentityExchange(socket, local, expectedDeviceId, expectedFingerprint)

        val code = PairingCrypto.computeVerificationCode(
            local.certFingerprint,
            peerIdentity.certFingerprint,
            challenge
        )
        activeChallenge = challenge
        activePairingExpiresAt = expiresAt

        val pending = PendingPairingSession(
            peerDeviceId = peerIdentity.deviceId,
            peerDeviceName = peerIdentity.deviceName,
            peerDeviceType = peerIdentity.deviceType,
            peerFingerprint = peerIdentity.certFingerprint.lowercase(),
            peerIpAddress = host,
            peerTcpPort = port,
            challenge = challenge,
            verificationCode = code,
            expiresAtEpochSecs = expiresAt,
            isIncoming = false,
            userApprovedLocal = false,
            awaitingRemoteApproval = false
        )
        _pendingPairing.value = pending
        _connectionState.value = ConnectionState.PAIRING
        _diagnostics.update { it.copy(state = ConnectionState.PAIRING, lastError = null) }

        startPairingTimeoutWatcher(expiresAt)
        startSessionReadAndHeartbeatLoops(socket, peerIdentity, host, port, isTrustedInit = false)
        return pending
    }

    private fun startPairingTimeoutWatcher(expiresAtEpochSecs: Long) {
        pairingTimeoutJob?.cancel()
        pairingTimeoutJob = scope.launch {
            val remainingMs = (expiresAtEpochSecs * 1000L) - System.currentTimeMillis()
            if (remainingMs > 0) {
                delay(remainingMs)
            }
            if (_connectionState.value == ConnectionState.PAIRING && _pendingPairing.value != null) {
                rejectOrCancelPairing("pairing timed out")
                _connectionState.value = ConnectionState.ERROR
                _diagnostics.update {
                    it.copy(state = ConnectionState.ERROR, lastError = "Pairing timed out")
                }
                _events.tryEmit(ConnectionEvent.Error("Pairing timed out"))
            }
        }
    }

    private fun startSessionReadAndHeartbeatLoops(
        socket: SSLSocket,
        peerIdentity: IdentityPayload,
        host: String,
        port: Int,
        isTrustedInit: Boolean
    ) {
        sessionJob?.cancel()
        heartbeatJob?.cancel()

        sessionJob = scope.launch {
            var isTrusted = isTrustedInit
            var hbSeq = 0L

            if (isTrusted) {
                heartbeatJob = launchHeartbeatLoop(socket, peerIdentity.deviceId) { ++hbSeq }
            }

            try {
                while (isActive && !socket.isClosed) {
                    val pkt = PacketFramer.readPacket(socket.inputStream)
                    _diagnostics.update { it.copy(packetsReceived = it.packetsReceived + 1) }

                    if (!isTrusted && !pkt.packetType.allowedUnpaired()) {
                        closeCurrentSession(
                            sendDisconnect = true,
                            reason = "unauthorized packet ${pkt.packetType.wireName} before pairing",
                            preserveReconnect = false
                        )
                        break
                    }

                    when (pkt.packetType) {
                        PacketType.DEVICE_PAIR_ACCEPT -> {
                            val acc = pkt.parsePayload<PairAcceptPayload>().also { it.validate() }
                            val pending = _pendingPairing.value
                                ?: throw IllegalStateException("Unexpected device.pair.accept")
                            if (acc.deviceId != pending.peerDeviceId ||
                                acc.certFingerprint.lowercase() != pending.peerFingerprint ||
                                acc.challenge != pending.challenge ||
                                acc.verificationCode != pending.verificationCode
                            ) {
                                throw SecurityException("Pair accept fields do not match pending challenge")
                            }
                            val local = identityProvider.getOrCreateIdentity()
                            val transcript = PairingCrypto.pairingTranscript(
                                initiatorId = local.deviceId,
                                initiatorFp = local.certFingerprint,
                                responderId = pending.peerDeviceId,
                                responderFp = pending.peerFingerprint,
                                challenge = pending.challenge
                            )
                            val peerCertDer = activePeerCertDer
                                ?: throw SecurityException("Missing peer TLS certificate")
                            if (!PairingCrypto.verifyCertSignatureBase64(peerCertDer, transcript, acc.signature)) {
                                throw SecurityException("Invalid peer ECDSA signature on pair accept")
                            }

                            pairingTimeoutJob?.cancel()
                            trustDelegate.onPaired(peerIdentity, host, port)
                            lastTrustedTarget = ActiveHostTarget(
                                deviceId = peerIdentity.deviceId,
                                host = host,
                                port = port,
                                expectedFingerprint = peerIdentity.certFingerprint.lowercase()
                            )
                            isTrusted = true
                            promoteSessionToConnected(socket, peerIdentity, host, port)
                            if (heartbeatJob == null) {
                                heartbeatJob = launchHeartbeatLoop(socket, peerIdentity.deviceId) { ++hbSeq }
                            }
                        }

                        PacketType.DEVICE_PAIR_REQUEST -> {
                            val req = pkt.parsePayload<PairRequestPayload>().also { it.validate() }
                            val now = System.currentTimeMillis() / 1000L
                            if (now > req.expiresAt) {
                                throw IllegalStateException("Incoming pairing request expired")
                            }
                            val local = identityProvider.getOrCreateIdentity()
                            val expectedCode = PairingCrypto.computeVerificationCode(
                                peerIdentity.certFingerprint,
                                local.certFingerprint,
                                req.challenge
                            )
                            if (req.verificationCode != expectedCode) {
                                throw SecurityException("Verification code mismatch")
                            }
                            val peerCertDer = activePeerCertDer
                                ?: throw SecurityException("Missing peer TLS certificate")
                            val transcript = PairingCrypto.pairingTranscript(
                                initiatorId = peerIdentity.deviceId,
                                initiatorFp = peerIdentity.certFingerprint,
                                responderId = local.deviceId,
                                responderFp = local.certFingerprint,
                                challenge = req.challenge
                            )
                            if (!PairingCrypto.verifyCertSignatureBase64(peerCertDer, transcript, req.signature)) {
                                throw SecurityException("Invalid incoming pairing signature")
                            }
                            _pendingPairing.value = PendingPairingSession(
                                peerDeviceId = peerIdentity.deviceId,
                                peerDeviceName = req.deviceName,
                                peerDeviceType = peerIdentity.deviceType,
                                peerFingerprint = peerIdentity.certFingerprint.lowercase(),
                                peerIpAddress = host,
                                peerTcpPort = port,
                                challenge = req.challenge,
                                verificationCode = expectedCode,
                                expiresAtEpochSecs = req.expiresAt,
                                isIncoming = true
                            )
                            _connectionState.value = ConnectionState.PAIRING
                            startPairingTimeoutWatcher(req.expiresAt)
                        }

                        PacketType.DEVICE_PAIR_REJECT -> {
                            val rej = pkt.parsePayload<PairRejectPayload>()
                            pairingTimeoutJob?.cancel()
                            _pendingPairing.value = null
                            _events.tryEmit(ConnectionEvent.PairingRejected(peerIdentity.deviceId, rej.reason))
                            _connectionState.value = ConnectionState.DISCONNECTED
                            break
                        }

                        PacketType.DEVICE_HEARTBEAT -> {
                            val hb = pkt.parsePayload<HeartbeatPayload>()
                            val nowMs = System.currentTimeMillis()
                            trustDelegate.onLastSeen(peerIdentity.deviceId, host, port)
                            trustDelegate.onLastSync(peerIdentity.deviceId)
                            _connectedDevice.update {
                                it?.copy(
                                    lastHeartbeatEpochMs = nowMs,
                                    lastSyncEpochMs = nowMs,
                                    heartbeatSequence = hb.sequence
                                )
                            }
                        }

                        PacketType.DEVICE_STATUS -> {
                            val status = pkt.parsePayload<DeviceStatusPayload>()
                            val nowMs = System.currentTimeMillis()
                            trustDelegate.onLastSync(peerIdentity.deviceId)
                            _connectedDevice.update {
                                it?.copy(
                                    activePlugins = status.activePlugins,
                                    batteryLevel = status.batteryLevel ?: it.batteryLevel,
                                    batteryCharging = status.batteryCharging ?: it.batteryCharging,
                                    signalStrengthDbm = status.signalStrength ?: it.signalStrengthDbm,
                                    lastSyncEpochMs = nowMs
                                )
                            }
                            _incomingPackets.emit(peerIdentity.deviceId to pkt)
                        }

                        PacketType.DEVICE_STATUS_UPDATE,
                        PacketType.DEVICE_STATUS_RESPONSE -> {
                            val status = pkt.parsePayload<DeviceStatusUpdatePayload>()
                            val nowMs = System.currentTimeMillis()
                            trustDelegate.onLastSync(peerIdentity.deviceId)
                            _connectedDevice.update {
                                it?.copy(
                                    activePlugins = status.activePlugins.ifEmpty { it.activePlugins },
                                    batteryLevel = status.batteryPercent ?: it.batteryLevel,
                                    batteryCharging = status.charging ?: it.batteryCharging,
                                    signalStrengthDbm = status.signalStrengthDbm ?: it.signalStrengthDbm,
                                    lastSyncEpochMs = nowMs
                                )
                            }
                            _incomingPackets.emit(peerIdentity.deviceId to pkt)
                        }

                        PacketType.DEVICE_DISCONNECT -> {
                            val disc = pkt.parsePayload<DisconnectPayload>()
                            _events.tryEmit(ConnectionEvent.Disconnected(peerIdentity.deviceId, disc.reason))
                            if (disc.reason.contains("revoked", ignoreCase = true) ||
                                disc.reason.contains("unpaired", ignoreCase = true)
                            ) {
                                manualDisconnectRequested = true
                                lastTrustedTarget = null
                            }
                            break
                        }

                        else -> {
                            // Phase 3 synchronization packets dispatched to SynchronizationEngine.
                            trustDelegate.onLastSync(peerIdentity.deviceId)
                            _incomingPackets.emit(peerIdentity.deviceId to pkt)
                        }
                    }
                }
            } catch (_: EOFException) {
                // Socket closed cleanly by peer.
            } catch (e: Exception) {
                if (!manualDisconnectRequested && !isTlsPeerCloseEof(e)) {
                    _diagnostics.update {
                        it.copy(lastError = formatTransportError(e, "Session interrupted"))
                    }
                }
            } finally {
                heartbeatJob?.cancel()
                heartbeatJob = null
                runCatching { socket.close() }
                if (activeSocket === socket) {
                    activeSocket = null
                }
                _connectedDevice.value = null
                _pendingPairing.value = null

                val target = lastTrustedTarget
                if (!manualDisconnectRequested && isTrusted && autoReconnectEnabled && target != null) {
                    scheduleReconnect(target, immediate = false)
                } else if (_connectionState.value != ConnectionState.ERROR) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _diagnostics.update { it.copy(state = ConnectionState.DISCONNECTED) }
                }
            }
        }
    }

    private fun launchHeartbeatLoop(
        socket: SSLSocket,
        peerDeviceId: String,
        nextSeq: () -> Long
    ): Job {
        return scope.launch {
            while (isActive && !socket.isClosed) {
                delay(heartbeatIntervalMs)
                if (socket.isClosed) break
                val seq = nextSeq()
                val sent = runCatching {
                    sendPacket(socket, Packet.create(PacketType.DEVICE_HEARTBEAT, HeartbeatPayload(seq)))
                }
                if (sent.isFailure) break
                trustDelegate.onLastSync(peerDeviceId)
            }
        }
    }

    private fun scheduleReconnect(target: ActiveHostTarget, immediate: Boolean) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var attempt = 0
            while (isActive && !manualDisconnectRequested && autoReconnectEnabled) {
                val trust = trustDelegate.checkTrust(target.deviceId, target.expectedFingerprint)
                if (trust != TrustStatus.TRUSTED) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _diagnostics.update { it.copy(state = ConnectionState.DISCONNECTED, reconnectAttempt = 0) }
                    return@launch
                }

                attempt++
                _connectionState.value = ConnectionState.RECONNECTING
                _diagnostics.update {
                    it.copy(state = ConnectionState.RECONNECTING, reconnectAttempt = attempt)
                }

                if (!immediate || attempt > 1) {
                    val shift = min(attempt - 1, 5)
                    val delayMs = min(baseReconnectDelayMs shl shift, maxReconnectDelayMs)
                    delay(delayMs)
                }
                if (!isActive || manualDisconnectRequested) return@launch

                val res = connectToTrustedDevice(
                    deviceId = target.deviceId,
                    host = target.host,
                    port = target.port,
                    expectedFingerprint = target.expectedFingerprint
                )
                if (res.isSuccess) {
                    _diagnostics.update { it.copy(reconnectAttempt = 0, lastError = null) }
                    return@launch
                }
            }
        }
    }

    private fun promoteSessionToConnected(
        socket: SSLSocket,
        peerIdentity: IdentityPayload,
        host: String,
        port: Int
    ) {
        val now = System.currentTimeMillis()
        _pendingPairing.value = null
        _connectionState.value = ConnectionState.CONNECTED
        _connectedDevice.value = ConnectedDeviceInfo(
            deviceId = peerIdentity.deviceId,
            deviceName = peerIdentity.deviceName,
            deviceType = peerIdentity.deviceType,
            ipAddress = host,
            tcpPort = port,
            certFingerprint = peerIdentity.certFingerprint.lowercase(),
            capabilities = peerIdentity.capabilities,
            activePlugins = peerIdentity.capabilities,
            connectedSinceEpochMs = now,
            lastSyncEpochMs = now,
            lastHeartbeatEpochMs = now,
            heartbeatSequence = 0L,
            batteryLevel = null,
            batteryCharging = null,
            signalStrengthDbm = null,
            tlsCipherSuite = socket.session.cipherSuite,
            tlsProtocol = socket.session.protocol,
            latencyMs = null
        )
        _diagnostics.update {
            it.copy(
                state = ConnectionState.CONNECTED,
                reconnectAttempt = 0,
                lastError = null,
                tlsVersion = socket.session.protocol,
                cipherSuite = socket.session.cipherSuite
            )
        }
        lastTrustedTarget = ActiveHostTarget(
            deviceId = peerIdentity.deviceId,
            host = host,
            port = port,
            expectedFingerprint = peerIdentity.certFingerprint.lowercase()
        )
        _events.tryEmit(ConnectionEvent.Paired(peerIdentity.deviceId, peerIdentity.deviceName))
    }

    private fun sendPacket(socket: SSLSocket, packet: Packet) {
        PacketFramer.writePacket(socket.outputStream, packet)
        _diagnostics.update { it.copy(packetsSent = it.packetsSent + 1) }
    }

    private fun closeCurrentSession(
        sendDisconnect: Boolean,
        reason: String,
        preserveReconnect: Boolean
    ) {
        if (!preserveReconnect) {
            reconnectJob?.cancel()
            reconnectJob = null
        }
        pairingTimeoutJob?.cancel()
        pairingTimeoutJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        sessionJob?.cancel()
        sessionJob = null

        val sock = activeSocket
        if (sock != null && !sock.isClosed) {
            if (sendDisconnect) {
                runCatching {
                    sendPacket(sock, Packet.create(PacketType.DEVICE_DISCONNECT, DisconnectPayload(reason)))
                }
            }
            runCatching { sock.close() }
        }
        activeSocket = null
        activePeerCertDer = null
        _connectedDevice.value = null
        _pendingPairing.value = null
    }

    companion object {
        private fun isTlsPeerCloseEof(err: Throwable): Boolean {
            if (err is EOFException) return true
            val msg = err.message ?: return false
            return err is SSLException &&
                (msg.contains("I/O error during system call", ignoreCase = true) ||
                    msg.contains("Connection reset", ignoreCase = true) ||
                    msg.contains("Broken pipe", ignoreCase = true))
        }

        internal fun formatTransportError(err: Throwable, fallback: String): String {
            val raw = err.message?.trim().orEmpty()
            if (raw.isEmpty()) return fallback
            if (err is SSLException &&
                (raw.contains("I/O error during system call", ignoreCase = true) ||
                    raw.contains("ssl=0x", ignoreCase = true))
            ) {
                return "Secure connection closed by remote device — verify both devices are unlocked, on the same network, and not revoked, then retry"
            }
            return raw
        }

        fun parseHostPort(raw: String): Pair<String, Int>? {
            val idx = raw.lastIndexOf(':')
            if (idx <= 0 || idx == raw.length - 1) return null
            val host = raw.substring(0, idx).trim('[', ']')
            val port = raw.substring(idx + 1).toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null
            return host to port
        }
    }
}
