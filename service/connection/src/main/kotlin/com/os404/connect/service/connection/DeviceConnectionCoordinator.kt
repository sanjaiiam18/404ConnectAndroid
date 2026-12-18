package com.os404.connect.service.connection

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.os404.connect.core.common.model.ConnectionDiagnostics
import com.os404.connect.core.common.model.ConnectionEvent
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.model.ConnectedDeviceInfo
import com.os404.connect.core.common.model.DiscoveredDevice
import com.os404.connect.core.common.model.PendingPairingSession
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.database.DeviceHistoryEntity
import com.os404.connect.core.database.TrustRepository
import com.os404.connect.core.database.TrustedDeviceRecord
import com.os404.connect.core.network.LanDiscoveryManager
import com.os404.connect.core.network.MtlsSessionController
import com.os404.connect.core.security.DeviceIdentityProvider
import com.os404.connect.core.security.LocalDeviceIdentity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeviceConnectionCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val identityProvider: DeviceIdentityProvider,
    private val discoveryManager: LanDiscoveryManager,
    private val sessionController: MtlsSessionController,
    private val trustRepository: TrustRepository,
    private val preferencesRepository: AppPreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val connectionState: StateFlow<ConnectionState> = sessionController.connectionState
    val connectedDevice: StateFlow<ConnectedDeviceInfo?> = sessionController.connectedDevice
    val pendingPairing: StateFlow<PendingPairingSession?> = sessionController.pendingPairing
    val diagnostics: StateFlow<ConnectionDiagnostics> = sessionController.diagnostics
    val events: SharedFlow<ConnectionEvent> = sessionController.events

    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = discoveryManager.discoveredDevices
    val isDiscovering: StateFlow<Boolean> = discoveryManager.isDiscovering
    val trustedDevices: Flow<List<TrustedDeviceRecord>> = trustRepository.observeTrustedDevices()
    val allKnownDevices: Flow<List<TrustedDeviceRecord>> = trustRepository.observeAllKnownDevices()
    val recentHistory: Flow<List<DeviceHistoryEntity>> = trustRepository.observeRecentHistory()
    val preferences = preferencesRepository.preferences

    init {
        scope.launch {
            preferencesRepository.preferences.collect { prefs ->
                sessionController.setAutoReconnect(prefs.autoReconnect)
            }
        }
        scope.launch {
            combine(
                sessionController.connectionState,
                preferencesRepository.preferences
            ) { state, prefs -> state to prefs.foregroundServiceEnabled }
                .collect { (state, fgsEnabled) ->
                    if (fgsEnabled && state == ConnectionState.CONNECTED && hasNotificationPermission()) {
                        runCatching { ConnectForegroundService.start(context) }
                    } else if (state == ConnectionState.DISCONNECTED) {
                        runCatching { ConnectForegroundService.stop(context) }
                    }
                }
        }
        scope.launch {
            discoveryManager.networkAvailable.collect { available ->
                if (available) {
                    sessionController.onNetworkAvailable()
                }
            }
        }
    }

    fun getLocalIdentity(): LocalDeviceIdentity = identityProvider.getOrCreateIdentity()

    fun startDiscovery(timeoutMs: Long = 30_000L) {
        discoveryManager.startDiscovery(timeoutMs)
    }

    fun stopDiscovery() {
        discoveryManager.stopDiscovery()
    }

    fun probeManualHost(host: String, udpPort: Int = com.os404.connect.core.protocol.ProtocolConstants.DEFAULT_UDP_PORT) {
        discoveryManager.probeManualHost(host, udpPort)
    }

    suspend fun connectManualTrustedOrPair(
        host: String,
        tcpPort: Int,
        expectedFingerprint: String?,
        deviceId: String?
    ): Result<String> {
        val cleanHost = host.trim()
        require(cleanHost.isNotEmpty()) { "Host address is required" }
        require(tcpPort in 1..65535) { "TCP port must be 1..65535" }

        val knownByHost = trustRepository.listTrustedDevices().firstOrNull {
            it.lastIpAddress.equals(cleanHost, ignoreCase = true) || (deviceId != null && it.deviceId == deviceId)
        }
        if (knownByHost != null) {
            return connectToTrusted(knownByHost, overrideHost = cleanHost).map {
                "Connected to trusted device ${knownByHost.deviceName} at $cleanHost:$tcpPort"
            }
        }

        if (!expectedFingerprint.isNullOrBlank() && !deviceId.isNullOrBlank()) {
            val manualDiscovered = DiscoveredDevice(
                deviceId = deviceId.trim(),
                deviceName = cleanHost,
                deviceType = com.os404.connect.core.protocol.DeviceType.DESKTOP,
                ipAddress = cleanHost,
                tcpPort = tcpPort,
                certFingerprint = expectedFingerprint.trim().lowercase(),
                capabilities = emptyList(),
                source = com.os404.connect.core.common.model.DiscoverySource.MANUAL,
                lastSeenEpochMs = System.currentTimeMillis(),
                reachable = true
            )
            return pairWithDiscovered(manualDiscovered).map {
                "Initiated cryptographic pairing with $cleanHost:$tcpPort"
            }
        }

        probeManualHost(cleanHost)
        return Result.success("Sent direct discovery probe to $cleanHost. Select the computer below to pair once discovered.")
    }

    suspend fun pairWithQrUri(qrUri: String): Result<PendingPairingSession> =
        sessionController.startQrPairing(qrUri)

    suspend fun pairWithDiscovered(device: DiscoveredDevice): Result<PendingPairingSession> =
        sessionController.startDiscoveredPairing(device)

    suspend fun approvePairing(): Result<Unit> = sessionController.approvePendingPairing()

    suspend fun rejectOrCancelPairing(reason: String = "cancelled by user") {
        sessionController.rejectOrCancelPairing(reason)
    }

    suspend fun connectToTrusted(device: TrustedDeviceRecord, overrideHost: String? = null): Result<Unit> {
        val host = overrideHost ?: device.lastIpAddress
            ?: return Result.failure(IllegalStateException("No known IP address for ${device.deviceName}. Run discovery first."))
        return sessionController.connectToTrustedDevice(
            deviceId = device.deviceId,
            host = host,
            port = device.lastTcpPort,
            expectedFingerprint = device.certFingerprint
        )
    }

    suspend fun disconnect() {
        sessionController.disconnectGracefully("disconnected by user")
    }

    suspend fun revokeTrustedDevice(deviceId: String) {
        sessionController.notifyDeviceRevoked(deviceId)
        trustRepository.revokeDevice(deviceId)
    }

    suspend fun removeDevice(deviceId: String) {
        sessionController.notifyDeviceRevoked(deviceId)
        trustRepository.removeDevice(deviceId)
    }

    suspend fun renameTrustedDevice(deviceId: String, newName: String) {
        trustRepository.renameDevice(deviceId, newName)
    }

    suspend fun setDeviceAutoReconnect(deviceId: String, enabled: Boolean) {
        trustRepository.setAutoReconnect(deviceId, enabled)
    }

    fun onCompanionDeviceAppeared() {
        scope.launch {
            val prefs = preferencesRepository.preferences.first()
            if (prefs.autoReconnect && sessionController.connectionState.value != ConnectionState.CONNECTED) {
                ReconnectWorker.enqueueWhenNetworkReady(context)
            }
        }
    }

    fun onCompanionDeviceDisappeared() {
        // Peer socket heartbeat/EOF handles exact teardown cleanly.
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
