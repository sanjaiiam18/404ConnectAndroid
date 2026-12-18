package com.os404.connect.core.common.model

import com.os404.connect.core.protocol.DeviceType

/**
 * Required connection states exposed via StateFlow across the 404 Connect stack.
 */
enum class ConnectionState {
    DISCONNECTED,
    DISCOVERING,
    DISCOVERED,
    CONNECTING,
    AUTHENTICATING,
    PAIRING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

enum class DiscoverySource {
    MDNS,
    UDP,
    QR_CODE,
    MANUAL
}

data class DiscoveredDevice(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val ipAddress: String,
    val tcpPort: Int,
    val certFingerprint: String,
    val capabilities: List<String>,
    val source: DiscoverySource,
    val lastSeenEpochMs: Long,
    val reachable: Boolean = true
)

data class PendingPairingSession(
    val peerDeviceId: String,
    val peerDeviceName: String,
    val peerDeviceType: DeviceType,
    val peerFingerprint: String,
    val peerIpAddress: String,
    val peerTcpPort: Int,
    val challenge: String,
    val verificationCode: String,
    val expiresAtEpochSecs: Long,
    val isIncoming: Boolean,
    val userApprovedLocal: Boolean = false,
    val awaitingRemoteApproval: Boolean = false
)

data class ConnectedDeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val ipAddress: String,
    val tcpPort: Int,
    val certFingerprint: String,
    val capabilities: List<String>,
    val activePlugins: List<String>,
    val connectedSinceEpochMs: Long,
    val lastSyncEpochMs: Long?,
    val lastHeartbeatEpochMs: Long?,
    val heartbeatSequence: Long,
    val batteryLevel: Int?,
    val batteryCharging: Boolean?,
    val signalStrengthDbm: Int?,
    val tlsCipherSuite: String?,
    val tlsProtocol: String?,
    val latencyMs: Long?
)

data class ConnectionDiagnostics(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val reconnectAttempt: Int = 0,
    val lastError: String? = null,
    val packetsSent: Long = 0,
    val packetsReceived: Long = 0,
    val tlsVersion: String? = null,
    val cipherSuite: String? = null,
    val networkTransport: String = "Unknown"
)

sealed interface ConnectionEvent {
    data class Paired(val deviceId: String, val deviceName: String) : ConnectionEvent
    data class PairingRejected(val deviceId: String, val reason: String) : ConnectionEvent
    data class Disconnected(val deviceId: String, val reason: String) : ConnectionEvent
    data class Error(val message: String) : ConnectionEvent
}
