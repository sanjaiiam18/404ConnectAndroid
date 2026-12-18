package com.os404.connect.feature.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.os404.connect.core.common.components.GlassCard
import com.os404.connect.core.common.components.KeyValueRow
import com.os404.connect.core.common.components.PrimaryCyanButton
import com.os404.connect.core.common.components.SecondaryGlassButton
import com.os404.connect.core.common.components.SectionHeader
import com.os404.connect.core.common.components.StatusPill
import com.os404.connect.core.common.model.ConnectedDeviceInfo
import com.os404.connect.core.common.model.ConnectionDiagnostics
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.sync.ActiveStreamState
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.database.TrustedDeviceRecord
import com.os404.connect.core.protocol.DeviceType
import com.os404.connect.core.security.PairingCrypto
import com.os404.connect.service.connection.DeviceConnectionCoordinator
import com.os404.connect.service.synchronization.SynchronizationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class DashboardUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDevice: ConnectedDeviceInfo? = null,
    val diagnostics: ConnectionDiagnostics = ConnectionDiagnostics(),
    val trustedDevices: List<TrustedDeviceRecord> = emptyList(),
    val activeTransferCount: Int = 0,
    val cameraState: ActiveStreamState = ActiveStreamState(kind = "camera"),
    val screenState: ActiveStreamState = ActiveStreamState(kind = "screen"),
    val localDeviceName: String = "",
    val actionError: String? = null
)

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val coordinator: DeviceConnectionCoordinator,
    private val syncEngine: SynchronizationEngine
) : ViewModel() {

    private val actionError = MutableStateFlow<String?>(null)

    private val baseFlow = combine(
        coordinator.connectionState,
        coordinator.connectedDevice,
        coordinator.diagnostics,
        coordinator.trustedDevices,
        actionError
    ) { state, device, diag, trusted, err ->
        BaseSlice(state, device, diag, trusted, err)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        baseFlow,
        syncEngine.transfers,
        Phase5ContinuityBridge.cameraState,
        Phase5ContinuityBridge.screenState
    ) { base, transfers, cam, screen ->
        val activeTx = transfers.count { it.state == "active" || it.state == "pending" || it.state == "awaiting_approval" }
        DashboardUiState(
            connectionState = base.state,
            connectedDevice = base.device,
            diagnostics = base.diag,
            trustedDevices = base.trusted,
            activeTransferCount = activeTx,
            cameraState = cam,
            screenState = screen,
            localDeviceName = coordinator.getLocalIdentity().deviceName,
            actionError = base.err
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUiState())

    private data class BaseSlice(
        val state: ConnectionState,
        val device: ConnectedDeviceInfo?,
        val diag: ConnectionDiagnostics,
        val trusted: List<TrustedDeviceRecord>,
        val err: String?
    )

    fun connectToTrusted(device: TrustedDeviceRecord) {
        viewModelScope.launch {
            actionError.value = null
            coordinator.connectToTrusted(device)
                .onFailure { actionError.value = it.message ?: "Failed to connect to ${device.deviceName}" }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            actionError.value = null
            coordinator.disconnect()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    onOpenQrPairing: () -> Unit,
    onOpenDiscovery: () -> Unit,
    onOpenContinuity: () -> Unit = {},
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ConnectSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ConnectSpacing.lg)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = ConnectSpacing.md)
                ) {
                    Text(
                        text = "404 Connect",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ConnectColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = state.localDeviceName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusPill(state = state.connectionState)
            }
        }

        state.actionError?.let { err ->
            item {
                GlassCard {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.StatusError
                    )
                }
            }
        }

        val connected = state.connectedDevice
        if (connected != null) {
            item {
                ConnectedHostCard(
                    device = connected,
                    onDisconnect = viewModel::disconnect
                )
            }

            item {
                GlassCard {
                    SectionHeader(title = "Continuity & Streaming")
                    Text(
                        text = "Webcam, screen mirroring, media playback, shared links, and remote control",
                        style = MaterialTheme.typography.bodySmall,
                        color = ConnectColors.TextSecondary
                    )
                    Spacer(Modifier.height(ConnectSpacing.sm))
                    KeyValueRow("Active Transfers", "${state.activeTransferCount}")
                    KeyValueRow("Webcam", if (state.cameraState.active) state.cameraState.statusText else "Ready")
                    KeyValueRow("Screen Mirror", if (state.screenState.active) state.screenState.statusText else "Ready")
                    Spacer(Modifier.height(ConnectSpacing.sm))
                    PrimaryCyanButton(
                        text = "Open Continuity Studio",
                        onClick = onOpenContinuity,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                ) {
                    TelemetryTile(
                        title = "Network",
                        value = connected.signalStrengthDbm?.let { "$it dBm" } ?: "Local Wi-Fi",
                        icon = Icons.Outlined.Wifi,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        title = "Computer Battery",
                        value = connected.batteryLevel?.let { lvl ->
                            if (connected.batteryCharging == true) "$lvl% (Charging)" else "$lvl%"
                        } ?: "Unavailable",
                        icon = if (connected.batteryCharging == true) {
                            Icons.Outlined.BatteryChargingFull
                        } else {
                            Icons.Outlined.BatteryStd
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                ) {
                    TelemetryTile(
                        title = "Last Sync",
                        value = connected.lastSyncEpochMs?.let(::formatTimestamp) ?: "Pending",
                        icon = Icons.Outlined.Sync,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryTile(
                        title = "Heartbeat",
                        value = "#${connected.heartbeatSequence}",
                        icon = Icons.Outlined.Radar,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                GlassCard {
                    SectionHeader(
                        title = "Active Features",
                        subtitle = "Available on your paired computer"
                    )
                    Spacer(modifier = Modifier.height(ConnectSpacing.md))
                    val caps = connected.activePlugins.ifEmpty { connected.capabilities }
                    if (caps.isEmpty()) {
                        Text(
                            text = "No active features reported yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ConnectColors.TextMuted
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            caps.forEach { cap ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = ConnectColors.CyanSoft,
                                    border = BorderStroke(1.dp, ConnectColors.BorderCyan)
                                ) {
                                    Text(
                                        text = cap.uppercase(),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ConnectColors.CyanAccent,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            item {
                GlassCard(highlighted = true) {
                    Text(
                        text = when (state.connectionState) {
                            ConnectionState.RECONNECTING -> "Reconnecting to Trusted 404OS Device"
                            ConnectionState.ERROR -> "Connection Interrupted"
                            else -> "No Active 404OS Session"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = ConnectColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                    Text(
                        text = state.diagnostics.lastError
                            ?: "Pair a 404OS computer via QR code or reconnect to a trusted device below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.diagnostics.lastError != null) {
                            ConnectColors.StatusError
                        } else {
                            ConnectColors.TextSecondary
                        }
                    )
                    Spacer(modifier = Modifier.height(ConnectSpacing.lg))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                    ) {
                        PrimaryCyanButton(
                            text = "Connect via QR",
                            icon = Icons.Outlined.QrCodeScanner,
                            onClick = onOpenQrPairing,
                            modifier = Modifier.weight(1f)
                        )
                        SecondaryGlassButton(
                            text = "Discover LAN",
                            icon = Icons.Outlined.Radar,
                            onClick = onOpenDiscovery,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (state.trustedDevices.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = "Trusted Computers",
                        subtitle = "Tap to connect securely to your computer"
                    )
                }
                items(state.trustedDevices, key = { it.deviceId }) { dev ->
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = dev.deviceName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ConnectColors.TextPrimary
                                )
                                Text(
                                    text = dev.lastIpAddress?.let { "$it:${dev.lastTcpPort}" }
                                        ?: "IP unknown — scan Wi-Fi",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ConnectColors.TextSecondary
                                )
                            }
                            SecondaryGlassButton(
                                text = "Connect",
                                onClick = { viewModel.connectToTrusted(dev) },
                                enabled = !dev.lastIpAddress.isNullOrBlank()
                            )
                        }
                    }
                }
            }
        }

        item {
            GlassCard {
                SectionHeader(
                    title = "Session Security",
                    subtitle = "Encrypted peer-to-peer connection status"
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                KeyValueRow("Connection", state.diagnostics.state.name)
                KeyValueRow("Encryption", state.diagnostics.tlsVersion ?: "TLS 1.3 (Encrypted)")
                KeyValueRow("Messages Sent", state.diagnostics.packetsSent.toString(), monospaceValue = true)
                KeyValueRow("Messages Received", state.diagnostics.packetsReceived.toString(), monospaceValue = true)
            }
        }
    }
}

@Composable
private fun ConnectedHostCard(
    device: ConnectedDeviceInfo,
    onDisconnect: () -> Unit
) {
    val icon = when (device.deviceType) {
        DeviceType.LAPTOP -> Icons.Outlined.Laptop
        else -> Icons.Outlined.Computer
    }

    GlassCard(highlighted = true) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ConnectColors.CyanAccent,
                modifier = Modifier.size(34.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.deviceName,
                    style = MaterialTheme.typography.headlineMedium,
                    color = ConnectColors.TextPrimary
                )
                Text(
                    text = "${device.deviceType.wireName.uppercase()} • ${device.ipAddress}:${device.tcpPort}",
                    style = MaterialTheme.typography.labelMedium,
                    color = ConnectColors.StatusConnected
                )
            }
        }
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        KeyValueRow("Fingerprint", PairingCrypto.formatFingerprintShort(device.certFingerprint), monospaceValue = true)
        KeyValueRow("Connected Since", formatTimestamp(device.connectedSinceEpochMs), monospaceValue = true)
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        SecondaryGlassButton(
            text = "Disconnect Session",
            icon = Icons.Outlined.LinkOff,
            onClick = onDisconnect,
            tint = ConnectColors.StatusError,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TelemetryTile(
    title: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    GlassCard(modifier = modifier) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ConnectColors.CyanAccent,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.sm))
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = ConnectColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = ConnectColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatTimestamp(epochMs: Long): String {
    val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
    return sdf.format(Date(epochMs))
}
