package com.os404.connect.core.network

import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.database.TrustStatus
import com.os404.connect.core.protocol.DeviceType
import com.os404.connect.core.protocol.DisconnectPayload
import com.os404.connect.core.protocol.HeartbeatPayload
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.protocol.Packet
import com.os404.connect.core.protocol.PacketFramer
import com.os404.connect.core.protocol.PacketType
import com.os404.connect.core.protocol.PairAcceptPayload
import com.os404.connect.core.protocol.PairRequestPayload
import com.os404.connect.core.protocol.PairingQrPayload
import com.os404.connect.core.security.PairingCrypto
import com.os404.connect.core.security.PinningSslContextFactory
import com.os404.connect.core.security.SoftwareDeviceIdentityProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class NetworkAndConnectionTests {

    @Test
    fun `two udp discovery transports discover each other and ignore self`() = runBlocking {
        val portA = ServerSocket(0).use { it.localPort }
        val portB = ServerSocket(0).use { it.localPort }

        val idA = IdentityPayload("dev-a", "Phone", DeviceType.PHONE, 1, 17161, "a".repeat(64))
        val idB = IdentityPayload("dev-b", "404OS", DeviceType.LAPTOP, 1, 17161, "b".repeat(64))

        val seenByA = CopyOnWriteArrayList<String>()
        val seenByB = CopyOnWriteArrayList<String>()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val udpA = UdpDiscoveryTransport(portA, listOf(InetSocketAddress("127.0.0.1", portB)))
        val udpB = UdpDiscoveryTransport(portB, listOf(InetSocketAddress("127.0.0.1", portA)))

        udpA.start(scope, idA, announceIntervalMs = 200L) { seenByA.add(it.deviceId) }
        udpB.start(scope, idB, announceIntervalMs = 200L) { seenByB.add(it.deviceId) }

        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && (seenByA.isEmpty() || seenByB.isEmpty())) {
            delay(50)
        }

        udpA.stop()
        udpB.stop()
        scope.cancel()

        assertTrue(seenByA.contains("dev-b"))
        assertTrue(seenByB.contains("dev-a"))
    }

    @Test
    fun `qr pairing, heartbeat, reconnect and revocation over mTLS 1_3`() = runBlocking {
        val serverIdentity = SoftwareDeviceIdentityProvider("host-1", "404OS Laptop", DeviceType.LAPTOP)
            .getOrCreateIdentity()
        val clientIdentityProvider = SoftwareDeviceIdentityProvider("phone-1", "Android Phone", DeviceType.PHONE)
        val clientIdentity = clientIdentityProvider.getOrCreateIdentity()

        val trustMap = ConcurrentHashMap<String, Pair<String, TrustStatus>>()
        val trustDelegate = object : SessionTrustDelegate {
            override suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus {
                val entry = trustMap[deviceId] ?: return TrustStatus.UNKNOWN
                if (entry.second == TrustStatus.REVOKED) return TrustStatus.REVOKED
                return if (entry.first == certFingerprint) TrustStatus.TRUSTED else TrustStatus.FINGERPRINT_MISMATCH
            }

            override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) {
                trustMap[identity.deviceId] = identity.certFingerprint to TrustStatus.TRUSTED
            }

            override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) = Unit
            override suspend fun onLastSync(deviceId: String) = Unit
        }

        val serverCtx = PinningSslContextFactory.createServerSslContext(serverIdentity)
        val serverSock = serverCtx.serverSocketFactory.createServerSocket(0, 4, InetAddress.getLoopbackAddress()) as SSLServerSocket
        serverSock.needClientAuth = true
        serverSock.enabledProtocols = arrayOf("TLSv1.3")

        val challenge = PairingCrypto.generateChallenge()
        val expiresAt = (System.currentTimeMillis() / 1000L) + 120L

        val serverThread = thread(isDaemon = true) {
            // Connection 1: pairing + heartbeat + simulated drop
            val sock1 = serverSock.accept() as SSLSocket
            sock1.startHandshake()
            val cliIdPkt = PacketFramer.readPacket(sock1.inputStream)
            assertEquals(PacketType.DEVICE_IDENTITY, cliIdPkt.packetType)
            PacketFramer.writePacket(
                sock1.outputStream,
                Packet.create(
                    PacketType.DEVICE_IDENTITY,
                    IdentityPayload(
                        serverIdentity.deviceId,
                        serverIdentity.deviceName,
                        serverIdentity.deviceType,
                        1,
                        serverSock.localPort,
                        serverIdentity.certFingerprint,
                        listOf("clipboard", "battery")
                    )
                )
            )
            val pairReq = PacketFramer.readPacket(sock1.inputStream).parsePayload<PairRequestPayload>()
            val transcript = PairingCrypto.pairingTranscript(
                pairReq.deviceId,
                pairReq.certFingerprint,
                serverIdentity.deviceId,
                serverIdentity.certFingerprint,
                pairReq.challenge
            )
            val accSig = PairingCrypto.signTranscriptBase64(serverIdentity.privateKey, transcript)
            PacketFramer.writePacket(
                sock1.outputStream,
                Packet.create(
                    PacketType.DEVICE_PAIR_ACCEPT,
                    PairAcceptPayload(
                        serverIdentity.deviceId,
                        serverIdentity.certFingerprint,
                        pairReq.challenge,
                        pairReq.verificationCode,
                        accSig
                    )
                )
            )
            PacketFramer.writePacket(
                sock1.outputStream,
                Packet.create(PacketType.DEVICE_HEARTBEAT, HeartbeatPayload(1))
            )
            Thread.sleep(250)
            // Simulate abrupt Wi-Fi drop to exercise exponential backoff reconnection.
            sock1.close()

            // Connection 2: automatic reconnect as trusted device
            val sock2 = serverSock.accept() as SSLSocket
            sock2.startHandshake()
            PacketFramer.readPacket(sock2.inputStream)
            PacketFramer.writePacket(
                sock2.outputStream,
                Packet.create(
                    PacketType.DEVICE_IDENTITY,
                    IdentityPayload(
                        serverIdentity.deviceId,
                        serverIdentity.deviceName,
                        serverIdentity.deviceType,
                        1,
                        serverSock.localPort,
                        serverIdentity.certFingerprint,
                        listOf("clipboard", "battery")
                    )
                )
            )
            // Wait for graceful disconnect on revocation
            val disc = runCatching { PacketFramer.readPacket(sock2.inputStream) }.getOrNull()
            if (disc != null && disc.packetType == PacketType.DEVICE_DISCONNECT) {
                disc.parsePayload<DisconnectPayload>()
            }
            runCatching { sock2.close() }
        }

        val controller = MtlsSessionController(
            identityProvider = clientIdentityProvider,
            trustDelegate = trustDelegate,
            baseReconnectDelayMs = 150L,
            heartbeatIntervalMs = 200L
        )

        val qrUri = PairingQrPayload(
            version = 1,
            deviceId = serverIdentity.deviceId,
            deviceName = serverIdentity.deviceName,
            certFingerprint = serverIdentity.certFingerprint,
            challenge = challenge,
            addrs = listOf("127.0.0.1:${serverSock.localPort}"),
            expiresAt = expiresAt
        ).toUri()

        val pending = controller.startQrPairing(qrUri).getOrThrow()
        assertEquals(ConnectionState.PAIRING, controller.connectionState.value)
        assertEquals(
            PairingCrypto.computeVerificationCode(clientIdentity.certFingerprint, serverIdentity.certFingerprint, challenge),
            pending.verificationCode
        )

        controller.approvePendingPairing().getOrThrow()

        // Wait for CONNECTED
        val d1 = System.currentTimeMillis() + 4_000L
        while (System.currentTimeMillis() < d1 && controller.connectionState.value != ConnectionState.CONNECTED) {
            delay(50)
        }
        assertEquals(ConnectionState.CONNECTED, controller.connectionState.value)
        assertNotNull(controller.connectedDevice.value)

        // Wait for reconnect cycle after sock1 drops
        delay(600)
        val d2 = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < d2 && controller.connectionState.value != ConnectionState.CONNECTED) {
            delay(50)
        }
        assertEquals(ConnectionState.CONNECTED, controller.connectionState.value)

        // Revoke device
        trustMap[serverIdentity.deviceId] = serverIdentity.certFingerprint to TrustStatus.REVOKED
        controller.notifyDeviceRevoked(serverIdentity.deviceId)
        assertEquals(ConnectionState.DISCONNECTED, controller.connectionState.value)

        serverThread.join(3000)
        serverSock.close()
    }

    @Test
    fun `formatTransportError translates native BoringSSL EOF errors into user-friendly message`() {
        val rawSslErr = SSLException("Read error: ssl=0xb400006d51644b18: I/O error during system call, Success")
        assertEquals(
            "Secure connection interrupted by remote device",
            MtlsSessionController.formatTransportError(rawSslErr, "Connection failed")
        )
        assertEquals(
            "Timed out waiting for peer",
            MtlsSessionController.formatTransportError(IllegalStateException("Timed out waiting for peer"), "Connection failed")
        )
    }
}
