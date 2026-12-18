package com.os404.connect.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.os404.connect.core.common.theme.ThemeMode
import com.os404.connect.core.database.SyncPreferencesEntity
import com.os404.connect.service.synchronization.SynchronizationEngine
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.os404.connect.core.common.components.GlassCard
import com.os404.connect.core.common.components.KeyValueRow
import com.os404.connect.core.common.components.SecondaryGlassButton
import com.os404.connect.core.common.components.SectionHeader
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.database.DeviceHistoryEntity
import com.os404.connect.core.database.TrustedDeviceRecord
import com.os404.connect.core.database.UserPreferences
import com.os404.connect.core.security.DeviceIdentityProvider
import com.os404.connect.core.security.PairingCrypto
import com.os404.connect.feature.clipboard.ClipboardAccessPolicy
import com.os404.connect.feature.filetransfer.FileTransferSafHelper
import com.os404.connect.feature.notifications.ConnectNotificationListenerService
import com.os404.connect.service.connection.CompanionAssociationHelper
import com.os404.connect.service.connection.DeviceConnectionCoordinator
import com.os404.connect.service.synchronization.SynchronizationCapabilitiesRegistry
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

data class SettingsUiState(
    val localDeviceId: String = "",
    val localDeviceName: String = "",
    val localFingerprint: String = "",
    val preferences: UserPreferences = UserPreferences(),
    val knownDevices: List<TrustedDeviceRecord> = emptyList(),
    val history: List<DeviceHistoryEntity> = emptyList(),
    val notificationListenerGranted: Boolean = false,
    val statusNotice: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val coordinator: DeviceConnectionCoordinator,
    private val identityProvider: DeviceIdentityProvider,
    private val preferencesRepository: AppPreferencesRepository,
    private val syncRegistry: SynchronizationCapabilitiesRegistry,
    private val syncEngine: SynchronizationEngine
) : ViewModel() {

    private val localNameRefresh = MutableStateFlow(0)
    private val statusNotice = MutableStateFlow<String?>(null)
    private val editingDevicePrefs = MutableStateFlow<Pair<String, SyncPreferencesEntity>?>(null)
    val selectedDevicePrefs: StateFlow<Pair<String, SyncPreferencesEntity>?> = editingDevicePrefs

    val uiState: StateFlow<SettingsUiState> = combine(
        coordinator.preferences,
        coordinator.allKnownDevices,
        coordinator.recentHistory,
        localNameRefresh,
        statusNotice
    ) { prefs, devices, history, _, notice ->
        val id = identityProvider.getOrCreateIdentity()
        SettingsUiState(
            localDeviceId = id.deviceId,
            localDeviceName = id.deviceName,
            localFingerprint = id.certFingerprint,
            preferences = prefs,
            knownDevices = devices,
            history = history,
            notificationListenerGranted = syncRegistry.isNotificationListenerEnabled(),
            statusNotice = notice
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun renameLocalDevice(newName: String) {
        viewModelScope.launch {
            runCatching {
                identityProvider.updateDeviceName(newName)
                preferencesRepository.setLocalDeviceName(newName)
                localNameRefresh.value++
            }.onFailure { statusNotice.value = it.message }
        }
    }

    fun renamePeerDevice(deviceId: String, newName: String) {
        viewModelScope.launch {
            runCatching { coordinator.renameTrustedDevice(deviceId, newName) }
                .onFailure { statusNotice.value = it.message }
        }
    }

    fun setDeviceAutoReconnect(deviceId: String, enabled: Boolean) {
        viewModelScope.launch {
            coordinator.setDeviceAutoReconnect(deviceId, enabled)
        }
    }

    fun revokeDevice(deviceId: String) {
        viewModelScope.launch {
            coordinator.revokeTrustedDevice(deviceId)
            statusNotice.value = "Device trust revoked and session closed."
        }
    }

    fun removeDevice(deviceId: String) {
        viewModelScope.launch {
            coordinator.removeDevice(deviceId)
        }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAutoReconnect(enabled) }
    }

    fun setForegroundService(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setForegroundServiceEnabled(enabled) }
    }

    fun setClipboardSync(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setClipboardSyncEnabled(enabled) }
    }

    fun setNotificationsSync(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationsSyncEnabled(enabled) }
    }

    fun setFileTransfer(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setFileTransferEnabled(enabled) }
    }

    fun setMediaIntegration(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setMediaIntegrationEnabled(enabled) }
    }

    fun setCameraStreaming(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setCameraStreamingEnabled(enabled) }
    }

    fun setScreenMirroring(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setScreenMirrorEnabled(enabled) }
    }

    fun setBrowserSharing(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setBrowserSharingEnabled(enabled) }
    }

    fun setSaveLinkHistory(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setSaveLinkHistory(enabled) }
    }

    fun setCallsSms(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setCallsSmsEnabled(enabled) }
    }

    fun setRemoteInput(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setRemoteInputEnabled(enabled) }
    }

    fun setNotificationShowBody(show: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationShowBody(show) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferencesRepository.setThemeMode(mode.wireName) }
    }

    fun openDevicePermissions(deviceId: String, deviceName: String) {
        viewModelScope.launch {
            val prefs = syncEngine.getDevicePreferences(deviceId)
            editingDevicePrefs.value = deviceName to prefs
        }
    }

    fun dismissDevicePermissions() {
        editingDevicePrefs.value = null
    }

    fun saveDevicePermissions(updated: SyncPreferencesEntity) {
        viewModelScope.launch {
            syncEngine.saveDevicePreferences(updated.copy(updatedAt = System.currentTimeMillis() / 1000L))
            editingDevicePrefs.value = null
            statusNotice.value = "Updated per-device permissions"
        }
    }

    fun setNotice(message: String) {
        statusNotice.value = message
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val editingDevicePrefs by viewModel.selectedDevicePrefs.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var renameTarget by remember { mutableStateOf<Pair<String?, String>?>(null) }
    var companionCount by remember { mutableIntStateOf(CompanionAssociationHelper.getAssociationsCount(context)) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setForegroundService(granted)
        if (!granted) {
            viewModel.setNotice("Notification permission required for visible foreground session indicator.")
        }
    }

    val companionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        companionCount = CompanionAssociationHelper.getAssociationsCount(context)
        viewModel.setNotice("Companion Device Manager associations updated ($companionCount).")
    }

    val safTestLauncher = rememberLauncherForActivityResult(
        FileTransferSafHelper.createDocumentPickerContract()
    ) { uri ->
        if (uri != null) {
            val file = FileTransferSafHelper.inspectSelectedFile(context, uri)
            viewModel.setNotice("File access verified for ${file?.displayName ?: uri}")
        }
    }

    renameTarget?.let { (deviceId, currentName) ->
        RenameDialog(
            initialName = currentName,
            title = if (deviceId == null) "Rename This Android Device" else "Rename Trusted Device",
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                if (deviceId == null) {
                    viewModel.renameLocalDevice(newName)
                } else {
                    viewModel.renamePeerDevice(deviceId, newName)
                }
                renameTarget = null
            }
        )
    }

    editingDevicePrefs?.let { (devName, devPrefs) ->
        DevicePermissionsDialog(
            deviceName = devName,
            initial = devPrefs,
            onDismiss = viewModel::dismissDevicePermissions,
            onSave = viewModel::saveDevicePermissions
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ConnectSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ConnectSpacing.lg)
    ) {
        item {
            Text(
                text = "Device & Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = ConnectColors.TextPrimary
            )
            Text(
                text = "Identity, trusted peers, and on-demand permissions",
                style = MaterialTheme.typography.bodyMedium,
                color = ConnectColors.TextSecondary
            )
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

        item {
            GlassCard(highlighted = true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(title = "This Device", modifier = Modifier.weight(1f))
                    IconButton(onClick = { renameTarget = null to state.localDeviceName }) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Rename device",
                            tint = ConnectColors.CyanAccent
                        )
                    }
                }
                KeyValueRow("Name", state.localDeviceName)
                KeyValueRow("Device ID", state.localDeviceId.take(18) + "...", monospaceValue = true)
                KeyValueRow("Fingerprint", PairingCrypto.formatFingerprintShort(state.localFingerprint), monospaceValue = true)
            }
        }

        item {
            SectionHeader(
                title = "Appearance",
                subtitle = "Light and dark themes with cyan accent"
            )
        }

        item {
            GlassCard {
                val activeMode = ThemeMode.fromWireName(state.preferences.themeMode)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = activeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            label = { Text(mode.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ConnectColors.CyanSoft,
                                selectedLabelColor = ConnectColors.CyanAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        item {
            SectionHeader(
                title = "Connection & Background",
                subtitle = "Compliant with Android background execution limits"
            )
        }

        item {
            GlassCard {
                PreferenceToggleRow(
                    title = "Automatic Reconnection",
                    subtitle = "Reconnect with exponential backoff to trusted peers",
                    checked = state.preferences.autoReconnect,
                    onCheckedChange = viewModel::setAutoReconnect
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Foreground Session Notification",
                    subtitle = "Shows ongoing encrypted status while connected",
                    checked = state.preferences.foregroundServiceEnabled,
                    onCheckedChange = { enabled ->
                        if (!enabled) {
                            viewModel.setForegroundService(false)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            viewModel.setForegroundService(true)
                        }
                    }
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                SecondaryGlassButton(
                    text = "Companion Device Manager ($companionCount associated)",
                    onClick = {
                        CompanionAssociationHelper.requestAssociation(
                            context = context,
                            onIntentReady = { sender ->
                                companionLauncher.launch(IntentSenderRequest.Builder(sender).build())
                            },
                            onError = { err -> viewModel.setNotice(err) }
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            SectionHeader(
                title = "Feature Permissions (On Demand)",
                subtitle = "Each permission is requested only when enabled"
            )
        }

        item {
            GlassCard {
                PreferenceToggleRow(
                    title = "Clipboard Sync",
                    subtitle = ClipboardAccessPolicy.restrictionSummary(),
                    checked = state.preferences.clipboardSyncEnabled,
                    onCheckedChange = viewModel::setClipboardSync
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Notification Sync",
                    subtitle = if (state.notificationListenerGranted) {
                        "Notification access granted"
                    } else {
                        "Requires Android Notification Access when enabled"
                    },
                    checked = state.preferences.notificationsSyncEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setNotificationsSync(enabled)
                        if (enabled && !state.notificationListenerGranted) {
                            context.startActivity(ConnectNotificationListenerService.createSettingsIntent())
                        }
                    }
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "File Transfers",
                    subtitle = "Uses Android's built-in file picker without broad storage access",
                    checked = state.preferences.fileTransferEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setFileTransfer(enabled)
                        if (enabled) {
                            safTestLauncher.launch(arrayOf("*/*"))
                        }
                    }
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Media Playback Sync",
                    subtitle = "Share playback status and controls with your computer",
                    checked = state.preferences.mediaIntegrationEnabled,
                    onCheckedChange = viewModel::setMediaIntegration
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Camera Streaming (Webcam)",
                    subtitle = "Requires camera permission and explicit session start",
                    checked = state.preferences.cameraStreamingEnabled,
                    onCheckedChange = viewModel::setCameraStreaming
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Screen Mirroring",
                    subtitle = "Prompts for your permission before each screen share",
                    checked = state.preferences.screenMirrorEnabled,
                    onCheckedChange = viewModel::setScreenMirroring
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Browser & URL Sharing",
                    subtitle = "Confirm received links before opening",
                    checked = state.preferences.browserSharingEnabled,
                    onCheckedChange = viewModel::setBrowserSharing
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Calls & SMS Notifications",
                    subtitle = "Forward call & SMS events only when permitted",
                    checked = state.preferences.callsSmsEnabled,
                    onCheckedChange = viewModel::setCallsSms
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Authorized Remote Input",
                    subtitle = "Time-boxed consent with Accessibility Service",
                    checked = state.preferences.remoteInputEnabled,
                    onCheckedChange = viewModel::setRemoteInput
                )
            }
        }

        item {
            SectionHeader(
                title = "Privacy, Security & About",
                subtitle = "Local-only cryptographic trust and zero silent access"
            )
        }

        item {
            GlassCard {
                PreferenceToggleRow(
                    title = "Include Notification Body",
                    subtitle = "Sensitive notifications are always redacted",
                    checked = state.preferences.notificationShowBody,
                    onCheckedChange = viewModel::setNotificationShowBody
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                PreferenceToggleRow(
                    title = "Persist Shared Link History",
                    subtitle = "Store shared URLs locally in Room",
                    checked = state.preferences.saveLinkHistory,
                    onCheckedChange = viewModel::setSaveLinkHistory
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                KeyValueRow("Device Identity", "Hardware-backed security")
                KeyValueRow("Connection Security", "Encrypted Local Wi-Fi (TLS 1.3)")
                KeyValueRow("Background Behavior", "Battery-aware reconnection")
                KeyValueRow("App Version", "0.6.0")
            }
        }

        item {
            SectionHeader(
                title = "Trusted & Known Devices (${state.knownDevices.size})",
                subtitle = "Revoking immediately terminates trust and disconnects"
            )
        }

        if (state.knownDevices.isEmpty()) {
            item {
                GlassCard {
                    Text(
                        text = "No paired devices yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.TextMuted
                    )
                }
            }
        } else {
            items(state.knownDevices, key = { it.deviceId }) { dev ->
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dev.deviceName,
                                style = MaterialTheme.typography.titleLarge,
                                color = ConnectColors.TextPrimary
                            )
                            Text(
                                text = if (dev.revoked) "REVOKED" else "TRUSTED • ${dev.deviceType.wireName.uppercase()}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (dev.revoked) ConnectColors.StatusError else ConnectColors.StatusConnected
                            )
                        }
                        Row {
                            IconButton(onClick = { renameTarget = dev.deviceId to dev.deviceName }) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = "Rename",
                                    tint = ConnectColors.CyanAccent
                                )
                            }
                            IconButton(onClick = { viewModel.removeDevice(dev.deviceId) }) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Remove",
                                    tint = ConnectColors.TextMuted
                                )
                            }
                        }
                    }
                    KeyValueRow("Fingerprint", PairingCrypto.formatFingerprintShort(dev.certFingerprint), monospaceValue = true)
                    KeyValueRow("Last Seen", formatEpochSecs(dev.lastSeenEpochSecs), monospaceValue = true)
                    if (!dev.revoked) {
                        Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                        PreferenceToggleRow(
                            title = "Auto-reconnect to this host",
                            subtitle = dev.lastIpAddress ?: "Discovered IP will be used",
                            checked = dev.autoReconnect,
                            onCheckedChange = { viewModel.setDeviceAutoReconnect(dev.deviceId, it) }
                        )
                        Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                        SecondaryGlassButton(
                            text = "Configure Device Permissions",
                            icon = Icons.Outlined.Tune,
                            onClick = { viewModel.openDevicePermissions(dev.deviceId, dev.deviceName) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                        SecondaryGlassButton(
                            text = "Revoke Device Trust",
                            onClick = { viewModel.revokeDevice(dev.deviceId) },
                            tint = ConnectColors.StatusError,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        if (state.history.isNotEmpty()) {
            item {
                SectionHeader(title = "Device History")
            }
            items(state.history.take(15), key = { it.id }) { entry ->
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${entry.eventType} • ${entry.deviceName}",
                            style = MaterialTheme.typography.labelLarge,
                            color = ConnectColors.TextPrimary
                        )
                        Text(
                            text = formatEpochSecs(entry.timestampEpochSecs),
                            style = MaterialTheme.typography.labelMedium,
                            color = ConnectColors.TextMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = entry.details,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun PreferenceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = ConnectColors.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = ConnectColors.TextSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ConnectColors.Background,
                checkedTrackColor = ConnectColors.CyanAccent
            )
        )
    }
}

@Composable
private fun RenameDialog(
    initialName: String,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConnectColors.SurfaceElevated,
        title = { Text(title, color = ConnectColors.TextPrimary) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text("Device Name") }
            )
        },
        confirmButton = {
            TextButton(onClick = { if (text.isNotBlank()) onConfirm(text.trim()) }) {
                Text("Save", color = ConnectColors.CyanAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ConnectColors.TextSecondary)
            }
        }
    )
}

private fun formatEpochSecs(epochSecs: Long): String {
    val sdf = SimpleDateFormat("MMM dd HH:mm", Locale.US)
    return sdf.format(Date(epochSecs * 1000L))
}

@Composable
private fun DevicePermissionsDialog(
    deviceName: String,
    initial: SyncPreferencesEntity,
    onDismiss: () -> Unit,
    onSave: (SyncPreferencesEntity) -> Unit
) {
    var clipboardEnabled by remember(initial) { mutableStateOf(initial.clipboardEnabled) }
    var fileTransferEnabled by remember(initial) { mutableStateOf(initial.fileTransferEnabled) }
    var autoAcceptFiles by remember(initial) { mutableStateOf(initial.autoAcceptFiles) }
    var notificationsEnabled by remember(initial) { mutableStateOf(initial.notificationsEnabled) }
    var showBody by remember(initial) { mutableStateOf(initial.notificationShowBody) }
    var syncDismiss by remember(initial) { mutableStateOf(initial.notificationSyncDismiss) }
    var deviceStatusEnabled by remember(initial) { mutableStateOf(initial.deviceStatusEnabled) }
    var blockedPackages by remember(initial) { mutableStateOf(initial.blockedPackagesCsv) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConnectColors.SurfaceElevated,
        title = { Text("Permissions: $deviceName", color = ConnectColors.TextPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
            ) {
                PreferenceToggleRow(
                    title = "Clipboard Sync",
                    subtitle = "Allow clipboard updates with this host",
                    checked = clipboardEnabled,
                    onCheckedChange = { clipboardEnabled = it }
                )
                PreferenceToggleRow(
                    title = "File Transfer",
                    subtitle = "Allow sending and receiving files",
                    checked = fileTransferEnabled,
                    onCheckedChange = { fileTransferEnabled = it }
                )
                PreferenceToggleRow(
                    title = "Auto-Accept Files",
                    subtitle = "Automatically receive incoming files",
                    checked = autoAcceptFiles,
                    onCheckedChange = { autoAcceptFiles = it }
                )
                PreferenceToggleRow(
                    title = "Notification Bridge",
                    subtitle = "Share notifications with this host",
                    checked = notificationsEnabled,
                    onCheckedChange = { notificationsEnabled = it }
                )
                PreferenceToggleRow(
                    title = "Notification Body",
                    subtitle = "Include message text (unless sensitive)",
                    checked = showBody,
                    onCheckedChange = { showBody = it }
                )
                PreferenceToggleRow(
                    title = "Dismissal Sync",
                    subtitle = "Sync notification dismissals",
                    checked = syncDismiss,
                    onCheckedChange = { syncDismiss = it }
                )
                PreferenceToggleRow(
                    title = "Battery & Device Status",
                    subtitle = "Share battery and network status",
                    checked = deviceStatusEnabled,
                    onCheckedChange = { deviceStatusEnabled = it }
                )
                OutlinedTextField(
                    value = blockedPackages,
                    onValueChange = { blockedPackages = it },
                    label = { Text("Blocked App Packages (comma-separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        initial.copy(
                            clipboardEnabled = clipboardEnabled,
                            fileTransferEnabled = fileTransferEnabled,
                            autoAcceptFiles = autoAcceptFiles,
                            notificationsEnabled = notificationsEnabled,
                            notificationShowBody = showBody,
                            notificationSyncDismiss = syncDismiss,
                            deviceStatusEnabled = deviceStatusEnabled,
                            blockedPackagesCsv = blockedPackages.trim()
                        )
                    )
                }
            ) {
                Text("Save", color = ConnectColors.CyanAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ConnectColors.TextSecondary)
            }
        }
    )
}
