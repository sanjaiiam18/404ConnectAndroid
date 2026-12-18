package com.os404.connect.feature.dashboard

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.sync.AndroidMediaSnapshot
import com.os404.connect.core.common.sync.MediaSessionBridge
import com.os404.connect.core.common.sync.PendingShareRelay
import com.os404.connect.core.common.sync.SharedIntakePayload
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.database.ClipboardDirection
import com.os404.connect.core.database.ClipboardEventEntity
import com.os404.connect.core.database.DeviceStatusEntity
import com.os404.connect.core.database.NotificationEntity
import com.os404.connect.core.database.SharedLinkEntity
import com.os404.connect.core.database.SyncEventEntity
import com.os404.connect.core.database.TransferEntity
import com.os404.connect.core.database.UserPreferences
import com.os404.connect.feature.clipboard.ClipboardAccessPolicy
import com.os404.connect.feature.filetransfer.FileTransferSafHelper
import com.os404.connect.feature.notifications.ConnectNotificationListenerService
import com.os404.connect.service.connection.DeviceConnectionCoordinator
import com.os404.connect.service.synchronization.SynchronizationCapabilitiesRegistry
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

data class SyncWorkspaceUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDevice: ConnectedDeviceInfo? = null,
    val preferences: UserPreferences = UserPreferences(),
    val latestClipboard: String? = null,
    val clipboardEvents: List<ClipboardEventEntity> = emptyList(),
    val transfers: List<TransferEntity> = emptyList(),
    val notifications: List<NotificationEntity> = emptyList(),
    val deviceStatuses: List<DeviceStatusEntity> = emptyList(),
    val syncEvents: List<SyncEventEntity> = emptyList(),
    val mediaSnapshot: AndroidMediaSnapshot = AndroidMediaSnapshot(),
    val offlineQueueCount: Int = 0,
    val pendingIncomingUrl: SharedLinkEntity? = null,
    val blockedPackagesCsv: String = "",
    val notificationAccessGranted: Boolean = false,
    val localDeviceName: String = "",
    val localDeviceId: String = "",
    val actionNotice: String? = null
)

@HiltViewModel
class SyncWorkspaceViewModel @Inject constructor(
    private val coordinator: DeviceConnectionCoordinator,
    private val syncEngine: SynchronizationEngine,
    private val preferencesRepository: AppPreferencesRepository,
    private val syncRegistry: SynchronizationCapabilitiesRegistry
) : ViewModel() {

    private val actionNotice = MutableStateFlow<String?>(null)
    private val blockedPackagesState = MutableStateFlow("")

    private val baseFlow = combine(
        coordinator.connectionState,
        coordinator.connectedDevice,
        coordinator.preferences,
        syncEngine.latestSyncedClipboard,
        actionNotice
    ) { connState, connDev, prefs, latestClip, notice ->
        BaseSlice(connState, connDev, prefs, latestClip, notice)
    }

    private val dataFlow = combine(
        syncEngine.clipboardEvents,
        syncEngine.transfers,
        syncEngine.notifications,
        syncEngine.deviceStatuses,
        syncEngine.syncEvents
    ) { clips, txs, notifs, statuses, events ->
        DataSlice(clips, txs, notifs, statuses, events)
    }

    private val extraFlow = combine(
        MediaSessionBridge.snapshot,
        syncEngine.offlineQueueCount,
        syncEngine.pendingIncomingUrl,
        blockedPackagesState
    ) { media, queueCount, incomingUrl, blocked ->
        ExtraSlice(media, queueCount, incomingUrl, blocked)
    }

    val uiState: StateFlow<SyncWorkspaceUiState> = combine(baseFlow, dataFlow, extraFlow) { b, d, x ->
        val local = coordinator.getLocalIdentity()
        SyncWorkspaceUiState(
            connectionState = b.connState,
            connectedDevice = b.connDev,
            preferences = b.prefs,
            latestClipboard = b.latestClip,
            clipboardEvents = d.clips,
            transfers = d.txs,
            notifications = d.notifs,
            deviceStatuses = d.statuses,
            syncEvents = d.events,
            mediaSnapshot = x.media,
            offlineQueueCount = x.queueCount,
            pendingIncomingUrl = x.incomingUrl,
            blockedPackagesCsv = x.blocked,
            notificationAccessGranted = syncRegistry.isNotificationListenerEnabled(),
            localDeviceName = local.deviceName,
            localDeviceId = local.deviceId,
            actionNotice = b.notice
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncWorkspaceUiState())

    init {
        viewModelScope.launch {
            coordinator.connectedDevice.collect { dev ->
                if (dev != null) {
                    blockedPackagesState.value = syncEngine.getDevicePreferences(dev.deviceId).blockedPackagesCsv
                }
            }
        }
    }

    fun syncForegroundClipboard() {
        viewModelScope.launch {
            syncEngine.syncCurrentClipboardFromForeground()
                .onSuccess { id ->
                    actionNotice.value = if (id == null) "Clipboard is empty" else "Clipboard synced ($id)"
                }
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun sendCustomClipboard(text: String) {
        viewModelScope.launch {
            syncEngine.pushClipboardText(text, origin = "user")
                .onSuccess { id -> actionNotice.value = "Sent clipboard ($id)" }
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun requestRemoteClipboard() {
        viewModelScope.launch {
            syncEngine.requestRemoteClipboard()
                .onSuccess { actionNotice.value = "Requested clipboard from 404OS" }
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun sendFiles(uris: List<Uri>) {
        viewModelScope.launch {
            syncEngine.sendFiles(uris.map { it.toString() })
                .onSuccess { ids -> actionNotice.value = "Queued ${ids.size} file transfer(s)" }
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun pauseTransfer(id: String) {
        viewModelScope.launch { syncEngine.pauseTransfer(id) }
    }

    fun resumeTransfer(id: String) {
        viewModelScope.launch {
            syncEngine.resumeTransfer(id)
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun cancelTransfer(id: String) {
        viewModelScope.launch { syncEngine.cancelTransfer(id) }
    }

    fun retryTransfer(id: String) {
        viewModelScope.launch {
            syncEngine.retryTransfer(id)
                .onSuccess { actionNotice.value = "Transfer retried" }
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun acceptIncomingTransfer(id: String) {
        viewModelScope.launch {
            syncEngine.acceptIncomingTransfer(id)
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun rejectIncomingTransfer(id: String) {
        viewModelScope.launch { syncEngine.rejectIncomingTransfer(id) }
    }

    fun setClipboardDirection(dir: ClipboardDirection) {
        viewModelScope.launch { preferencesRepository.setClipboardDirection(dir.wireName) }
    }

    fun clearClipboardHistory() {
        viewModelScope.launch {
            syncEngine.clearClipboardHistory()
            actionNotice.value = "Clipboard history cleared"
        }
    }

    fun setAutoAcceptFiles(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAutoAcceptFiles(enabled) }
    }

    fun setDownloadDirectoryUri(uri: String?) {
        viewModelScope.launch {
            preferencesRepository.setDownloadDirectoryUri(uri)
            actionNotice.value = if (uri == null) "Using default Downloads folder" else "Download folder updated"
        }
    }

    fun setNotificationQuietMode(quiet: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationQuietMode(quiet) }
    }

    fun saveBlockedPackages(csv: String) {
        viewModelScope.launch {
            val dev = coordinator.connectedDevice.value
            if (dev == null) {
                actionNotice.value = "Connect to a 404OS host to save per-host notification filters"
                return@launch
            }
            val current = syncEngine.getDevicePreferences(dev.deviceId)
            syncEngine.saveDevicePreferences(
                current.copy(
                    blockedPackagesCsv = csv.trim(),
                    updatedAt = System.currentTimeMillis() / 1000L
                )
            )
            blockedPackagesState.value = csv.trim()
            actionNotice.value = "Saved per-app notification filter for ${dev.deviceName}"
        }
    }

    fun setMediaIntegrationEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setMediaIntegrationEnabled(enabled) }
    }

    fun dispatchLocalMediaControl(action: String) {
        MediaSessionBridge.dispatchControl(action)
    }

    fun handleSharedIntake(payload: SharedIntakePayload) {
        viewModelScope.launch {
            when (payload) {
                is SharedIntakePayload.Files -> {
                    syncEngine.sendFiles(payload.uris)
                        .onSuccess { ids -> actionNotice.value = "Queued ${ids.size} shared file(s) for 404OS" }
                        .onFailure { actionNotice.value = it.message }
                }
                is SharedIntakePayload.TextOrUrl -> {
                    if (payload.isUrl) {
                        syncEngine.shareUrlToPeer(payload.text, payload.subject)
                            .onSuccess { actionNotice.value = "Shared URL to 404OS" }
                            .onFailure { actionNotice.value = it.message }
                    } else {
                        syncEngine.pushClipboardText(payload.text, origin = "sharesheet")
                            .onSuccess { actionNotice.value = "Shared text to 404OS clipboard" }
                            .onFailure { actionNotice.value = it.message }
                    }
                }
            }
        }
    }

    fun confirmOpenIncomingUrl(linkId: String) {
        viewModelScope.launch { syncEngine.markSharedLinkOpened(linkId) }
    }

    fun dismissIncomingUrlPrompt() {
        syncEngine.dismissIncomingUrlPrompt()
    }

    fun dismissNotification(deviceId: String, notificationId: String) {
        viewModelScope.launch { syncEngine.dismissNotification(deviceId, notificationId) }
    }

    fun refreshDeviceStatus() {
        viewModelScope.launch {
            syncEngine.pushLocalDeviceStatus()
            syncEngine.requestPeerDeviceStatus()
                .onSuccess { actionNotice.value = "Status refresh requested" }
                .onFailure { actionNotice.value = it.message }
        }
    }

    fun setClipboardEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setClipboardSyncEnabled(enabled) }
    }

    fun setFileTransferEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setFileTransferEnabled(enabled) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationsSyncEnabled(enabled) }
    }

    fun setNotificationShowBody(show: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationShowBody(show) }
    }

    fun setNotificationSyncDismiss(syncDismiss: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationSyncDismiss(syncDismiss) }
    }

    fun setDeviceStatusEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setDeviceStatusSyncEnabled(enabled) }
    }

    private data class BaseSlice(
        val connState: ConnectionState,
        val connDev: ConnectedDeviceInfo?,
        val prefs: UserPreferences,
        val latestClip: String?,
        val notice: String?
    )

    private data class DataSlice(
        val clips: List<ClipboardEventEntity>,
        val txs: List<TransferEntity>,
        val notifs: List<NotificationEntity>,
        val statuses: List<DeviceStatusEntity>,
        val events: List<SyncEventEntity>
    )

    private data class ExtraSlice(
        val media: AndroidMediaSnapshot,
        val queueCount: Int,
        val incomingUrl: SharedLinkEntity?,
        val blocked: String
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncWorkspaceScreen(
    viewModel: SyncWorkspaceViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var clipboardDraft by remember { mutableStateOf("") }
    var blockedAppsDraft by remember(state.blockedPackagesCsv) { mutableStateOf(state.blockedPackagesCsv) }
    val pendingShare by PendingShareRelay.pending.collectAsStateWithLifecycle()

    LaunchedEffect(pendingShare) {
        val intake = PendingShareRelay.consume() ?: return@LaunchedEffect
        selectedTab = when (intake) {
            is SharedIntakePayload.Files -> 2
            is SharedIntakePayload.TextOrUrl -> 1
        }
        viewModel.handleSharedIntake(intake)
    }

    state.pendingIncomingUrl?.let { link ->
        AlertDialog(
            onDismissRequest = viewModel::dismissIncomingUrlPrompt,
            containerColor = ConnectColors.SurfaceElevated,
            title = { Text("Open URL from 404OS?", color = ConnectColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Your paired computer shared a link. Review carefully before opening:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectColors.TextSecondary
                    )
                    Text(
                        text = link.url,
                        style = MaterialTheme.typography.labelMedium,
                        color = ConnectColors.CyanAccent
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.confirmOpenIncomingUrl(link.linkId)
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
                        }
                    }
                ) {
                    Text("Open Link", color = ConnectColors.CyanAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissIncomingUrlPrompt) {
                    Text("Dismiss", color = ConnectColors.TextSecondary)
                }
            }
        )
    }

    val multiFileLauncher = rememberLauncherForActivityResult(
        FileTransferSafHelper.createMultipleDocumentsPickerContract()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.sendFiles(uris)
        }
    }

    val downloadDirLauncher = rememberLauncherForActivityResult(
        FileTransferSafHelper.createDirectoryPickerContract()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.setDownloadDirectoryUri(uri.toString())
        }
    }

    val tabs = listOf("Overview", "Clipboard", "Transfers", "Notifications", "Media", "Device", "History")

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ConnectSpacing.lg, vertical = ConnectSpacing.md),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Sync Hub",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ConnectColors.TextPrimary
                )
                Text(
                    text = state.connectedDevice?.deviceName ?: "No active 404OS session",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.TextSecondary
                )
            }
            StatusPill(state = state.connectionState)
        }

        ScrollableTabRow(
            selectedTabIndex = selectedTab,
            containerColor = ConnectColors.Surface,
            contentColor = ConnectColors.CyanAccent,
            edgePadding = ConnectSpacing.md
        ) {
            tabs.forEachIndexed { idx, label ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = {
                        Text(
                            text = label,
                            color = if (selectedTab == idx) ConnectColors.CyanAccent else ConnectColors.TextSecondary
                        )
                    }
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(ConnectSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
        ) {
            state.actionNotice?.let { notice ->
                item {
                    GlassCard(highlighted = true) {
                        Text(text = notice, style = MaterialTheme.typography.bodyMedium, color = ConnectColors.CyanAccent)
                    }
                }
            }

            when (selectedTab) {
                0 -> {
                    item {
                        GlassCard(highlighted = true) {
                            SectionHeader(
                                title = "Synchronization Overview",
                                subtitle = "Real-time encrypted sync with your computer"
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            KeyValueRow("Clipboard Sync", if (state.preferences.clipboardSyncEnabled) "Enabled" else "Disabled")
                            KeyValueRow("File Transfers", "${state.transfers.size} recorded")
                            KeyValueRow("Notifications", if (state.notificationAccessGranted) "Listener Active" else "Needs Permission")
                            KeyValueRow("Media Session", if (state.mediaSnapshot.supported) (state.mediaSnapshot.title ?: "Active") else "Idle")
                            KeyValueRow("Offline Queue", "${state.offlineQueueCount} pending")
                            KeyValueRow("Sync Events", "${state.syncEvents.size} processed")
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
                            ) {
                                PrimaryCyanButton(
                                    text = "Sync Clipboard",
                                    icon = Icons.Outlined.ContentCopy,
                                    onClick = viewModel::syncForegroundClipboard,
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryGlassButton(
                                    text = "Send Files",
                                    icon = Icons.Outlined.FolderOpen,
                                    onClick = { multiFileLauncher.launch(arrayOf("*/*")) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                1 -> {
                    item {
                        GlassCard(highlighted = true) {
                            SectionHeader(
                                title = "Universal Clipboard",
                                subtitle = ClipboardAccessPolicy.restrictionSummary()
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            SyncSwitchRow(
                                title = "Enable Clipboard Sync",
                                subtitle = "Max ${state.preferences.clipboardMaxBytes / 1024} KiB • Sensitive entries excluded",
                                checked = state.preferences.clipboardSyncEnabled,
                                onCheckedChange = viewModel::setClipboardEnabled
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            val activeDir = ClipboardDirection.fromWireName(state.preferences.clipboardDirection)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(ConnectSpacing.xs)
                            ) {
                                ClipboardDirection.entries.forEach { dir ->
                                    FilterChip(
                                        selected = activeDir == dir,
                                        onClick = { viewModel.setClipboardDirection(dir) },
                                        label = { Text(dir.label, maxLines = 1) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = ConnectColors.CyanSoft,
                                            selectedLabelColor = ConnectColors.CyanAccent
                                        )
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            OutlinedTextField(
                                value = clipboardDraft,
                                onValueChange = { clipboardDraft = it },
                                label = { Text("Send text to 404OS clipboard") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
                            ) {
                                PrimaryCyanButton(
                                    text = "Send Text",
                                    icon = Icons.AutoMirrored.Outlined.Send,
                                    onClick = {
                                        if (clipboardDraft.isNotBlank()) {
                                            viewModel.sendCustomClipboard(clipboardDraft)
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryGlassButton(
                                    text = "Sync Current",
                                    icon = Icons.Outlined.ContentCopy,
                                    onClick = viewModel::syncForegroundClipboard,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
                            ) {
                                SecondaryGlassButton(
                                    text = "Pull Latest",
                                    icon = Icons.Outlined.Sync,
                                    onClick = viewModel::requestRemoteClipboard,
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryGlassButton(
                                    text = "Clear Log",
                                    icon = Icons.Outlined.DeleteOutline,
                                    onClick = viewModel::clearClipboardHistory,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            state.latestClipboard?.let { preview ->
                                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                                KeyValueRow("Latest Synced", preview.take(80))
                            }
                        }
                    }
                    items(state.clipboardEvents, key = { it.eventId }) { evt ->
                        GlassCard {
                            KeyValueRow("Direction", evt.direction.uppercase())
                            KeyValueRow("Origin", evt.sourceOrigin)
                            KeyValueRow("Size", "${evt.byteLen} B")
                            KeyValueRow("SHA-256", evt.contentHash.take(16) + "...", monospaceValue = true)
                        }
                    }
                }

                2 -> {
                    item {
                        GlassCard(highlighted = true) {
                            SectionHeader(
                                title = "Wireless File Transfer",
                                subtitle = "Encrypted transfers with SHA-256 verification"
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            SyncSwitchRow(
                                title = "Enable File Transfers",
                                subtitle = "Pick files securely with Android's file picker",
                                checked = state.preferences.fileTransferEnabled,
                                onCheckedChange = viewModel::setFileTransferEnabled
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            SyncSwitchRow(
                                title = "Auto-Accept Incoming Files",
                                subtitle = "Prompt for confirmation when disabled",
                                checked = state.preferences.autoAcceptFiles,
                                onCheckedChange = viewModel::setAutoAcceptFiles
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            KeyValueRow(
                                "Download Folder",
                                state.preferences.downloadDirectoryUri?.let { Uri.parse(it).lastPathSegment ?: "Custom Folder" }
                                    ?: "App Downloads"
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
                            ) {
                                PrimaryCyanButton(
                                    text = "Select Files",
                                    icon = Icons.Outlined.FolderOpen,
                                    onClick = { multiFileLauncher.launch(arrayOf("*/*")) },
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryGlassButton(
                                    text = "Download Folder",
                                    icon = Icons.Outlined.FolderOpen,
                                    onClick = { downloadDirLauncher.launch(null) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                    items(state.transfers, key = { it.transferId }) { tx ->
                        GlassCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tx.fileName, style = MaterialTheme.typography.titleMedium, color = ConnectColors.TextPrimary)
                                    Text(
                                        text = "${tx.direction.uppercase()} • ${tx.state.uppercase()} • ${tx.bytesTransferred}/${tx.fileSize} B",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ConnectColors.TextSecondary
                                    )
                                }
                                if (tx.verified) {
                                    Icon(Icons.Outlined.CheckCircle, contentDescription = "Verified", tint = ConnectColors.StatusConnected)
                                }
                            }
                            if (tx.fileSize > 0) {
                                Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                                LinearProgressIndicator(
                                    progress = { (tx.bytesTransferred.toFloat() / tx.fileSize.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = ConnectColors.CyanAccent
                                )
                            }
                            if (tx.state == "active" || tx.state == "pending" || tx.state == "paused") {
                                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                    if (tx.state == "paused" && tx.direction == "outbound") {
                                        IconButton(onClick = { viewModel.resumeTransfer(tx.transferId) }) {
                                            Icon(Icons.Outlined.PlayArrow, contentDescription = "Resume", tint = ConnectColors.CyanAccent)
                                        }
                                    } else if (tx.state == "active") {
                                        IconButton(onClick = { viewModel.pauseTransfer(tx.transferId) }) {
                                            Icon(Icons.Outlined.Pause, contentDescription = "Pause", tint = ConnectColors.CyanAccent)
                                        }
                                    }
                                    IconButton(onClick = { viewModel.cancelTransfer(tx.transferId) }) {
                                        Icon(Icons.Outlined.Cancel, contentDescription = "Cancel", tint = ConnectColors.StatusError)
                                    }
                                }
                            } else if (tx.state == "awaiting_approval" && tx.direction == "inbound") {
                                Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                                Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm), modifier = Modifier.fillMaxWidth()) {
                                    SecondaryGlassButton(
                                        text = "Reject",
                                        onClick = { viewModel.rejectIncomingTransfer(tx.transferId) },
                                        tint = ConnectColors.StatusError,
                                        modifier = Modifier.weight(1f)
                                    )
                                    PrimaryCyanButton(
                                        text = "Accept",
                                        onClick = { viewModel.acceptIncomingTransfer(tx.transferId) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else if ((tx.state == "failed" || tx.state == "cancelled") && tx.direction == "outbound") {
                                Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                                SecondaryGlassButton(
                                    text = "Retry Transfer",
                                    icon = Icons.Outlined.Refresh,
                                    onClick = { viewModel.retryTransfer(tx.transferId) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            tx.error?.let { err ->
                                Text(err, style = MaterialTheme.typography.bodyMedium, color = ConnectColors.StatusError)
                            }
                        }
                    }
                }

                3 -> {
                    item {
                        GlassCard(highlighted = true) {
                            SectionHeader(
                                title = "Notification Synchronization",
                                subtitle = if (state.notificationAccessGranted) {
                                    "Notification Listener permission granted"
                                } else {
                                    "Grant Notification Access to mirror Android alerts to 404OS"
                                }
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            SyncSwitchRow(
                                title = "Forward Notifications",
                                subtitle = "Respects per-app filters & privacy settings",
                                checked = state.preferences.notificationsSyncEnabled,
                                onCheckedChange = viewModel::setNotificationsEnabled
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            SyncSwitchRow(
                                title = "Include Notification Body",
                                subtitle = "Hide sensitive or private message text when disabled",
                                checked = state.preferences.notificationShowBody,
                                onCheckedChange = viewModel::setNotificationShowBody
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            SyncSwitchRow(
                                title = "Sync Dismissals",
                                subtitle = "Dismissing on 404OS clears notification on Android",
                                checked = state.preferences.notificationSyncDismiss,
                                onCheckedChange = viewModel::setNotificationSyncDismiss
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            SyncSwitchRow(
                                title = "Quiet / Privacy Pause",
                                subtitle = "Temporarily pause all notification forwarding",
                                checked = state.preferences.notificationQuietMode,
                                onCheckedChange = viewModel::setNotificationQuietMode
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            OutlinedTextField(
                                value = blockedAppsDraft,
                                onValueChange = { blockedAppsDraft = it },
                                label = { Text("Blocked App Packages (comma-separated)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            SecondaryGlassButton(
                                text = "Save App Filter",
                                onClick = { viewModel.saveBlockedPackages(blockedAppsDraft) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (!state.notificationAccessGranted) {
                                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                                PrimaryCyanButton(
                                    text = "Open Notification Access Settings",
                                    icon = Icons.Outlined.Notifications,
                                    onClick = { context.startActivity(ConnectNotificationListenerService.createSettingsIntent()) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    items(state.notifications, key = { "${it.deviceId}:${it.notificationId}" }) { n ->
                        GlassCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${n.appName} • ${n.title}", style = MaterialTheme.typography.titleMedium, color = ConnectColors.TextPrimary)
                                    Text(
                                        text = if (n.privacyRedacted) "[Hidden by privacy]" else (n.bodyPreview ?: ""),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ConnectColors.TextSecondary
                                    )
                                }
                                if (!n.dismissed) {
                                    IconButton(onClick = { viewModel.dismissNotification(n.deviceId, n.notificationId) }) {
                                        Icon(Icons.Outlined.Cancel, contentDescription = "Dismiss", tint = ConnectColors.TextMuted)
                                    }
                                }
                            }
                        }
                    }
                }

                4 -> {
                    item {
                        GlassCard(highlighted = true) {
                            SectionHeader(
                                title = "Media Continuity",
                                subtitle = "Sync phone playback controls with your computer"
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            SyncSwitchRow(
                                title = "Share Active Media Session",
                                subtitle = "Requires Notification Access to observe active players",
                                checked = state.preferences.mediaIntegrationEnabled,
                                onCheckedChange = viewModel::setMediaIntegrationEnabled
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            val media = state.mediaSnapshot
                            if (!media.supported) {
                                Text(
                                    text = if (state.notificationAccessGranted) {
                                        "No controllable Android media session active."
                                    } else {
                                        "Grant Notification Access to observe Android media sessions."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ConnectColors.TextSecondary
                                )
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = ConnectColors.CyanAccent)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = media.title ?: "Unknown Track",
                                            style = MaterialTheme.typography.titleLarge,
                                            color = ConnectColors.TextPrimary
                                        )
                                        Text(
                                            text = listOfNotNull(media.artist, media.album, media.playerName)
                                                .filter { it.isNotBlank() }
                                                .joinToString(" • "),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ConnectColors.TextSecondary
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                                KeyValueRow("Playback State", media.playbackState.uppercase())
                                if (media.durationMs > 0L) {
                                    Spacer(modifier = Modifier.height(ConnectSpacing.xs))
                                    LinearProgressIndicator(
                                        progress = { (media.positionMs.toFloat() / media.durationMs.toFloat()).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = ConnectColors.CyanAccent
                                    )
                                }
                                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    IconButton(
                                        onClick = { viewModel.dispatchLocalMediaControl("previous") },
                                        enabled = media.canPrevious
                                    ) {
                                        Icon(Icons.Outlined.SkipPrevious, contentDescription = "Previous")
                                    }
                                    IconButton(
                                        onClick = { viewModel.dispatchLocalMediaControl("play_pause") },
                                        enabled = media.canPlay || media.canPause
                                    ) {
                                        Icon(
                                            imageVector = if (media.playbackState == "playing") Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                            contentDescription = "Play or Pause",
                                            tint = ConnectColors.CyanAccent
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.dispatchLocalMediaControl("stop") },
                                        enabled = media.canPlay || media.canPause
                                    ) {
                                        Icon(Icons.Outlined.Stop, contentDescription = "Stop")
                                    }
                                    IconButton(
                                        onClick = { viewModel.dispatchLocalMediaControl("next") },
                                        enabled = media.canNext
                                    ) {
                                        Icon(Icons.Outlined.SkipNext, contentDescription = "Next")
                                    }
                                }
                            }
                        }
                    }
                }

                5 -> {
                    item {
                        GlassCard(highlighted = true) {
                            SectionHeader(
                                title = "Device Information & Status",
                                subtitle = "Local & connected 404OS telemetry"
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            SyncSwitchRow(
                                title = "Share Battery & Device Status",
                                subtitle = "Reports battery, charging, model, and Wi-Fi state",
                                checked = state.preferences.deviceStatusSyncEnabled,
                                onCheckedChange = viewModel::setDeviceStatusEnabled
                            )
                            Spacer(modifier = Modifier.height(ConnectSpacing.md))
                            KeyValueRow("Local Device", state.localDeviceName)
                            KeyValueRow("Local ID", state.localDeviceId.take(18) + "...", monospaceValue = true)
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            SecondaryGlassButton(
                                text = "Refresh Status Now",
                                icon = Icons.Outlined.Refresh,
                                onClick = viewModel::refreshDeviceStatus,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    items(state.deviceStatuses, key = { it.deviceId }) { st ->
                        GlassCard {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.Devices, contentDescription = null, tint = ConnectColors.CyanAccent, modifier = Modifier.size(20.dp))
                                Text(st.deviceModel ?: st.deviceId.take(16), style = MaterialTheme.typography.titleMedium, color = ConnectColors.TextPrimary)
                            }
                            Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                            KeyValueRow("State", st.connectionState)
                            KeyValueRow("Battery", st.batteryPercent?.let { "$it%${if (st.charging == true) " (Charging)" else ""}" } ?: "N/A")
                            KeyValueRow("Wi-Fi", if (st.wifiConnected == true) "Connected (${st.signalStrengthDbm ?: 0} dBm)" else "N/A")
                            KeyValueRow("Last Sync", formatUnix(st.lastSyncUnix), monospaceValue = true)
                        }
                    }
                }

                6 -> {
                    item {
                        SectionHeader(
                            title = "Synchronization History",
                            subtitle = "Deduplicated event log (${state.syncEvents.size})"
                        )
                    }
                    items(state.syncEvents, key = { it.eventId }) { evt ->
                        GlassCard {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(evt.eventType, style = MaterialTheme.typography.titleMedium, color = ConnectColors.CyanAccent)
                                Text(evt.status.uppercase(), style = MaterialTheme.typography.labelMedium, color = ConnectColors.TextSecondary)
                            }
                            KeyValueRow("Direction", evt.direction)
                            if (evt.summary.isNotBlank()) KeyValueRow("Details", evt.summary)
                            KeyValueRow("Time", formatUnix(evt.timestampUnix), monospaceValue = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncSwitchRow(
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
            Text(title, style = MaterialTheme.typography.titleMedium, color = ConnectColors.TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = ConnectColors.TextSecondary)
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

private fun formatUnix(secs: Long): String {
    val sdf = SimpleDateFormat("MMM dd HH:mm:ss", Locale.US)
    return sdf.format(Date(secs * 1000L))
}
