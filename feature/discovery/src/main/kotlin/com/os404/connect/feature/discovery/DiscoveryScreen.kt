package com.os404.connect.feature.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.model.DiscoveredDevice
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.database.TrustedDeviceRecord
import com.os404.connect.core.protocol.DeviceType
import com.os404.connect.core.security.PairingCrypto
import com.os404.connect.service.connection.DeviceConnectionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DiscoveryUiState(
    val isDiscovering: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val devices: List<DiscoveredDevice> = emptyList(),
    val trustedIds: Set<String> = emptySet(),
    val errorMessage: String? = null,
    val statusNotice: String? = null
)

@HiltViewModel
class DiscoveryViewModel @Inject constructor(
    private val coordinator: DeviceConnectionCoordinator
) : ViewModel() {

    private val localError = MutableStateFlow<String?>(null)
    private val localNotice = MutableStateFlow<String?>(null)

    val uiState: StateFlow<DiscoveryUiState> = combine(
        coordinator.isDiscovering,
        coordinator.connectionState,
        coordinator.discoveredDevices,
        coordinator.trustedDevices,
        combine(localError, localNotice) { err, notice -> err to notice }
    ) { discovering, connState, devices, trusted, errNotice ->
        DiscoveryUiState(
            isDiscovering = discovering,
            connectionState = if (discovering && connState == ConnectionState.DISCONNECTED) {
                ConnectionState.DISCOVERING
            } else if (!discovering && devices.isNotEmpty() && connState == ConnectionState.DISCONNECTED) {
                ConnectionState.DISCOVERED
            } else {
                connState
            },
            devices = devices,
            trustedIds = trusted.map(TrustedDeviceRecord::deviceId).toSet(),
            errorMessage = errNotice.first,
            statusNotice = errNotice.second
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiscoveryUiState())

    fun startDiscovery() {
        localError.value = null
        localNotice.value = null
        coordinator.startDiscovery()
    }

    fun stopDiscovery() {
        coordinator.stopDiscovery()
    }

    fun connectManualHost(
        host: String,
        portText: String,
        deviceId: String?,
        fingerprint: String?,
        onNavigateToPairing: () -> Unit,
        onConnected: () -> Unit
    ) {
        viewModelScope.launch {
            localError.value = null
            localNotice.value = null
            val port = portText.trim().toIntOrNull() ?: 17161
            coordinator.connectManualTrustedOrPair(
                host = host,
                tcpPort = port,
                expectedFingerprint = fingerprint?.takeIf { it.isNotBlank() },
                deviceId = deviceId?.takeIf { it.isNotBlank() }
            ).onSuccess { msg ->
                localNotice.value = msg
                when {
                    coordinator.connectionState.value == ConnectionState.CONNECTED -> onConnected()
                    coordinator.pendingPairing.value != null -> onNavigateToPairing()
                }
            }.onFailure { err ->
                localError.value = err.message ?: "Manual connection failed"
            }
        }
    }

    fun pairWithDevice(device: DiscoveredDevice, onNavigateToPairing: () -> Unit) {
        viewModelScope.launch {
            localError.value = null
            coordinator.pairWithDiscovered(device)
                .onSuccess { onNavigateToPairing() }
                .onFailure { localError.value = it.message ?: "Pairing initiation failed" }
        }
    }

    fun connectTrusted(device: DiscoveredDevice, onConnected: () -> Unit) {
        viewModelScope.launch {
            localError.value = null
            val trusted = TrustedDeviceRecord(
                deviceId = device.deviceId,
                deviceName = device.deviceName,
                deviceType = device.deviceType,
                certFingerprint = device.certFingerprint,
                lastIpAddress = device.ipAddress,
                lastTcpPort = device.tcpPort,
                capabilities = device.capabilities,
                pairedAtEpochSecs = 0L,
                lastSeenEpochSecs = 0L,
                lastSyncEpochSecs = null,
                revoked = false,
                revokedAtEpochSecs = null,
                autoReconnect = true
            )
            coordinator.connectToTrusted(trusted, overrideHost = device.ipAddress)
                .onSuccess { onConnected() }
                .onFailure { localError.value = it.message ?: "Connection failed" }
        }
    }
}

@Composable
fun DiscoveryScreen(
    onOpenQrPairing: () -> Unit,
    onOpenPairingApproval: () -> Unit,
    onConnected: () -> Unit,
    viewModel: DiscoveryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val wifiPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
    }

    var hasWifiPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, wifiPermission) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasWifiPerm = granted
        if (granted) {
            viewModel.startDiscovery()
        }
    }

    var showManualDialog by remember { mutableStateOf(false) }

    if (showManualDialog) {
        ManualHostDialog(
            onDismiss = { showManualDialog = false },
            onSubmit = { host, port, deviceId, fingerprint ->
                showManualDialog = false
                viewModel.connectManualHost(
                    host = host,
                    portText = port,
                    deviceId = deviceId,
                    fingerprint = fingerprint,
                    onNavigateToPairing = onOpenPairingApproval,
                    onConnected = onConnected
                )
            }
        )
    }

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
                        text = "Discover Computers",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ConnectColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Find 404 Connect devices on your Wi-Fi",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusPill(state = state.connectionState)
            }
        }

        item {
            GlassCard(highlighted = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                ) {
                    PrimaryCyanButton(
                        text = "Scan QR Code",
                        icon = Icons.Outlined.QrCodeScanner,
                        onClick = onOpenQrPairing,
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryGlassButton(
                        text = if (state.isDiscovering) "Stop Scan" else "Scan Wi-Fi",
                        icon = if (state.isDiscovering) Icons.Outlined.Radar else Icons.Outlined.Refresh,
                        onClick = {
                            if (state.isDiscovering) {
                                viewModel.stopDiscovery()
                            } else if (hasWifiPerm) {
                                viewModel.startDiscovery()
                            } else {
                                permLauncher.launch(wifiPermission)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                SecondaryGlassButton(
                    text = "Connect by IP Address",
                    icon = Icons.Outlined.Lan,
                    onClick = { showManualDialog = true },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                Text(
                    text = "Nearby computers are never trusted automatically. Pairing verifies both devices with a 6-digit security code.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.TextSecondary
                )
            }
        }

        if (!hasWifiPerm) {
            item {
                GlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Wifi,
                            contentDescription = null,
                            tint = ConnectColors.CyanAccent
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Nearby Wi-Fi Access",
                                style = MaterialTheme.typography.titleMedium,
                                color = ConnectColors.TextPrimary
                            )
                            Text(
                                text = "Grant local network access to discover nearby computers on your Wi-Fi.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ConnectColors.TextSecondary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(ConnectSpacing.md))
                    SecondaryGlassButton(
                        text = "Allow Nearby Wi-Fi",
                        onClick = { permLauncher.launch(wifiPermission) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        state.statusNotice?.let { notice ->
            item {
                GlassCard(highlighted = true) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.CyanAccent
                    )
                }
            }
        }

        state.errorMessage?.let { err ->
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

        item {
            SectionHeader(
                title = "Nearby Devices (${state.devices.size})",
                subtitle = if (state.isDiscovering) "Scanning your local Wi-Fi network..." else "Tap Scan Wi-Fi to refresh"
            )
        }

        if (state.devices.isEmpty()) {
            item {
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                    ) {
                        if (state.isDiscovering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                                color = ConnectColors.CyanAccent
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Radar,
                                contentDescription = null,
                                tint = ConnectColors.TextMuted
                            )
                        }
                        Text(
                            text = if (state.isDiscovering) {
                                "Searching your local Wi-Fi for 404 Connect computers..."
                            } else {
                                "No computers found yet. Ensure your phone and computer are on the same Wi-Fi, or scan a QR code."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = ConnectColors.TextSecondary
                        )
                    }
                }
            }
        } else {
            items(state.devices, key = { it.deviceId }) { device ->
                val isTrusted = device.deviceId in state.trustedIds
                DiscoveredDeviceCard(
                    device = device,
                    isTrusted = isTrusted,
                    onPair = { viewModel.pairWithDevice(device, onOpenPairingApproval) },
                    onConnect = { viewModel.connectTrusted(device, onConnected) }
                )
            }
        }
    }
}

@Composable
private fun DiscoveredDeviceCard(
    device: DiscoveredDevice,
    isTrusted: Boolean,
    onPair: () -> Unit,
    onConnect: () -> Unit
) {
    val icon = when (device.deviceType) {
        DeviceType.LAPTOP -> Icons.Outlined.Laptop
        DeviceType.DESKTOP -> Icons.Outlined.Computer
        else -> Icons.Outlined.PhoneAndroid
    }

    GlassCard(highlighted = isTrusted) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ConnectColors.CyanAccent,
                modifier = Modifier.size(28.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.deviceName,
                    style = MaterialTheme.typography.titleLarge,
                    color = ConnectColors.TextPrimary
                )
                Text(
                    text = "${device.deviceType.wireName.uppercase()} • ${device.source.name}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isTrusted) ConnectColors.StatusConnected else ConnectColors.TextSecondary
                )
            }
        }
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        KeyValueRow("Endpoint", "${device.ipAddress}:${device.tcpPort}", monospaceValue = true)
        KeyValueRow("Availability", if (device.reachable) "Reachable" else "Unreachable")
        KeyValueRow("Fingerprint", PairingCrypto.formatFingerprintShort(device.certFingerprint), monospaceValue = true)
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        if (isTrusted) {
            PrimaryCyanButton(
                text = "Connect (Trusted)",
                onClick = onConnect,
                enabled = device.reachable,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            SecondaryGlassButton(
                text = "Pair Device",
                onClick = onPair,
                enabled = device.reachable,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ManualHostDialog(
    onDismiss: () -> Unit,
    onSubmit: (host: String, port: String, deviceId: String, fingerprint: String) -> Unit
) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("17161") }
    var deviceId by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConnectColors.SurfaceElevated,
        title = {
            Text(
                text = "Manual Host Connection",
                color = ConnectColors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                Text(
                    text = "Use if your computer does not appear automatically on Wi-Fi. Enter its IP address to discover or reconnect.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.TextSecondary
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("IP Address or Hostname") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it },
                    label = { Text("TCP Port (default 17161)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = deviceId,
                    onValueChange = { deviceId = it },
                    label = { Text("Device ID (optional for probe)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = fingerprint,
                    onValueChange = { fingerprint = it },
                    label = { Text("SHA-256 Fingerprint (64 hex, optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (host.isNotBlank()) onSubmit(host, port, deviceId, fingerprint) }
            ) {
                Text("Connect / Probe", color = ConnectColors.CyanAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ConnectColors.TextSecondary)
            }
        }
    )
}
