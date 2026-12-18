package com.os404.connect.continuity

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.os404.connect.core.common.components.GlassCard
import com.os404.connect.core.common.components.KeyValueRow
import com.os404.connect.core.common.components.PrimaryCyanButton
import com.os404.connect.core.common.components.SecondaryGlassButton
import com.os404.connect.core.common.components.SectionHeader
import com.os404.connect.core.common.sync.MediaSessionBridge
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.database.SharedLinkEntity
import com.os404.connect.core.database.UserPreferences
import com.os404.connect.service.synchronization.SynchronizationCapabilitiesRegistry
import com.os404.connect.service.synchronization.SynchronizationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ContinuityViewModel @Inject constructor(
    val syncEngine: SynchronizationEngine,
    val cameraController: CameraStreamController,
    private val prefsRepo: AppPreferencesRepository,
    val syncRegistry: SynchronizationCapabilitiesRegistry
) : ViewModel() {
    val preferences: StateFlow<UserPreferences> = prefsRepo.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserPreferences())

    val sharedLinks: StateFlow<List<SharedLinkEntity>> = syncEngine.sharedLinks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val statusBanner = androidx.compose.runtime.mutableStateOf<String?>(null)

    fun shareUrl(url: String, title: String) {
        viewModelScope.launch {
            syncEngine.shareUrl(url, title)
                .onSuccess { statusBanner.value = "Shared link to connected desktop" }
                .onFailure { statusBanner.value = it.message ?: "Failed to share URL" }
        }
    }

    fun approveRemoteInput(sessionId: String, ttlSecs: Long, granted: Boolean) {
        viewModelScope.launch {
            syncEngine.respondRemoteInputConsent(
                sessionId = sessionId,
                granted = granted,
                ttlSecs = ttlSecs,
                reason = if (granted) "User consented on Android" else "Declined on Android"
            )
        }
    }

    fun stopRemoteInput() {
        viewModelScope.launch {
            syncEngine.stopRemoteInputSession("Terminated by user on Android")
        }
    }

    fun setCallsSmsEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setCallsSmsEnabled(enabled) }
    }

    fun setRemoteInputEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setRemoteInputEnabled(enabled) }
    }

    fun setCameraEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setCameraStreamingEnabled(enabled) }
    }

    fun setCameraResolution(res: String) {
        viewModelScope.launch { prefsRepo.setCameraResolution(res) }
    }

    fun setCameraFps(fps: Int) {
        viewModelScope.launch { prefsRepo.setCameraFps(fps) }
    }

    fun setScreenEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setScreenMirrorEnabled(enabled) }
    }

    fun setScreenQuality(quality: String) {
        viewModelScope.launch { prefsRepo.setScreenMirrorQuality(quality) }
    }

    fun setSaveLinkHistory(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setSaveLinkHistory(enabled) }
    }

    fun clearLinkHistory() {
        viewModelScope.launch { syncEngine.clearSharedLinks() }
    }
}

@Composable
fun ContinuityScreen(
    onBack: () -> Unit,
    viewModel: ContinuityViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val media by MediaSessionBridge.snapshot.collectAsStateWithLifecycle()
    val camState by Phase5ContinuityBridge.cameraState.collectAsStateWithLifecycle()
    val screenState by Phase5ContinuityBridge.screenState.collectAsStateWithLifecycle()
    val pendingUrls by Phase5ContinuityBridge.pendingUrls.collectAsStateWithLifecycle()
    val pendingInputReq by Phase5ContinuityBridge.pendingRemoteInputReq.collectAsStateWithLifecycle()
    val remoteInputState by Phase5ContinuityBridge.remoteInputState.collectAsStateWithLifecycle()
    val pendingStreamReq by Phase5ContinuityBridge.pendingStreamRequest.collectAsStateWithLifecycle()
    val sharedLinks by viewModel.sharedLinks.collectAsStateWithLifecycle()
    val banner by viewModel.statusBanner

    var facing by remember { mutableStateOf("rear") }
    var urlInput by remember { mutableStateOf("") }
    var urlTitle by remember { mutableStateOf("") }
    var previewSurfaceProvider by remember { mutableStateOf<androidx.camera.core.Preview.SurfaceProvider?>(null) }
    var nowUnix by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    var permRefreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(remoteInputState.active) {
        while (remoteInputState.active) {
            nowUnix = System.currentTimeMillis() / 1000L
            delay(1_000L)
        }
    }

    val telephonyPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permRefreshTick++
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val w = if (prefs.cameraPreferredResolution == "1080p") 1920 else 1280
            val h = if (prefs.cameraPreferredResolution == "1080p") 1080 else 720
            viewModel.cameraController.startCameraStream(
                lifecycleOwner = lifecycleOwner,
                cameraFacing = facing,
                width = w,
                height = h,
                fps = prefs.cameraPreferredFps
            )
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val (w, h, fps, q) = when (prefs.screenMirrorQuality) {
                "eco" -> listOf(540, 960, 12, 60)
                "sharp" -> listOf(1080, 1920, 24, 82)
                else -> listOf(720, 1280, 15, 70)
            }
            val intent = Intent(context, ScreenMirrorService::class.java).apply {
                action = ScreenMirrorService.ACTION_START
                putExtra(ScreenMirrorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenMirrorService.EXTRA_DATA_INTENT, result.data)
                putExtra(ScreenMirrorService.EXTRA_WIDTH, pendingStreamReq?.width ?: w)
                putExtra(ScreenMirrorService.EXTRA_HEIGHT, pendingStreamReq?.height ?: h)
                putExtra(ScreenMirrorService.EXTRA_FPS, pendingStreamReq?.fps ?: fps)
                putExtra(ScreenMirrorService.EXTRA_QUALITY, pendingStreamReq?.quality ?: q)
                putExtra(ScreenMirrorService.EXTRA_STREAM_ID, pendingStreamReq?.streamId)
            }
            ContextCompat.startForegroundService(context, intent)
            Phase5ContinuityBridge.setPendingStreamRequest(null)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ConnectSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ConnectSpacing.lg)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = ConnectColors.TextPrimary)
                }
                Column {
                    Text(
                        text = "Continuity & Streaming",
                        style = MaterialTheme.typography.headlineSmall,
                        color = ConnectColors.TextPrimary
                    )
                    Text(
                        text = "Webcam • Screen Mirror • Media • URLs • Calls/SMS • Remote Input",
                        style = MaterialTheme.typography.bodySmall,
                        color = ConnectColors.TextSecondary
                    )
                }
            }
        }

        banner?.let { msg ->
            item {
                GlassCard {
                    Text(text = msg, color = ConnectColors.CyanAccent, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        pendingStreamReq?.let { req ->
            item {
                GlassCard {
                    SectionHeader(title = "Desktop Requested ${req.kind.uppercase()} Stream")
                    Spacer(Modifier.height(8.dpFix))
                    Text(
                        text = "Your paired Linux device requested ${req.kind} streaming (${req.width}x${req.height} @ ${req.fps}fps).",
                        color = ConnectColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(10.dpFix))
                    Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                        PrimaryCyanButton(text = "Allow", onClick = {
                            if (req.kind == "camera") {
                                if (viewModel.cameraController.hasCameraPermission()) {
                                    viewModel.cameraController.startCameraStream(
                                        lifecycleOwner, req.cameraFacing, req.width, req.height, req.fps, req.quality, req.streamId
                                    )
                                    Phase5ContinuityBridge.setPendingStreamRequest(null)
                                } else {
                                    cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                }
                            } else {
                                val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                projectionLauncher.launch(mgr.createScreenCaptureIntent())
                            }
                        })
                        SecondaryGlassButton(text = "Decline", onClick = {
                            Phase5ContinuityBridge.setPendingStreamRequest(null)
                        })
                    }
                }
            }
        }

        pendingInputReq?.let { req ->
            item {
                GlassCard {
                    SectionHeader(title = "Remote Input Consent Required")
                    Text(
                        text = "Reason: ${req.reason} (${req.ttlSecs}s session)",
                        color = ConnectColors.TextPrimary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(10.dpFix))
                    Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                        PrimaryCyanButton(text = "Approve (${req.ttlSecs}s)", onClick = {
                            viewModel.approveRemoteInput(req.sessionId, req.ttlSecs, true)
                        })
                        SecondaryGlassButton(text = "Decline", onClick = {
                            viewModel.approveRemoteInput(req.sessionId, 0L, false)
                        })
                    }
                }
            }
        }

        item {
            GlassCard {
                SectionHeader(title = "Phone as Webcam")
                ToggleLine("Allow camera streaming", prefs.cameraStreamingEnabled, viewModel::setCameraEnabled)
                KeyValueRow("Status", camState.statusText)
                KeyValueRow("Frames Sent", camState.framesSent.toString())
                KeyValueRow("Hardware Acceleration", if (viewModel.cameraController.hasHardwareAvcEncoder()) "Available" else "Standard")
                Spacer(Modifier.height(6.dpFix))
                Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm), modifier = Modifier.fillMaxWidth()) {
                    listOf("480p", "720p", "1080p").forEach { res ->
                        FilterChip(
                            selected = prefs.cameraPreferredResolution == res,
                            onClick = { viewModel.setCameraResolution(res) },
                            label = { Text(res) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ConnectColors.CyanSoft,
                                selectedLabelColor = ConnectColors.CyanAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm), modifier = Modifier.fillMaxWidth()) {
                    listOf(15, 24, 30).forEach { fpsOpt ->
                        FilterChip(
                            selected = prefs.cameraPreferredFps == fpsOpt,
                            onClick = { viewModel.setCameraFps(fpsOpt) },
                            label = { Text("${fpsOpt}fps") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ConnectColors.CyanSoft,
                                selectedLabelColor = ConnectColors.CyanAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (viewModel.cameraController.hasCameraPermission() && camState.active) {
                    Spacer(Modifier.height(8.dpFix))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dpFix))
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                PreviewView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    previewSurfaceProvider = surfaceProvider
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(Modifier.height(8.dpFix))
                Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                    SecondaryGlassButton(text = "Facing: $facing", onClick = {
                        facing = if (facing == "rear") "front" else "rear"
                    })
                    if (!camState.active) {
                        PrimaryCyanButton(text = "Start Webcam", onClick = {
                            if (viewModel.cameraController.hasCameraPermission()) {
                                val (w, h) = when (prefs.cameraPreferredResolution) {
                                    "1080p" -> 1920 to 1080
                                    "480p" -> 854 to 480
                                    else -> 1280 to 720
                                }
                                viewModel.cameraController.startCameraStream(
                                    lifecycleOwner = lifecycleOwner,
                                    cameraFacing = facing,
                                    width = w,
                                    height = h,
                                    fps = prefs.cameraPreferredFps,
                                    previewSurfaceProvider = previewSurfaceProvider
                                )
                            } else {
                                cameraPermLauncher.launch(Manifest.permission.CAMERA)
                            }
                        })
                    } else {
                        SecondaryGlassButton(text = "Stop Webcam", onClick = {
                            viewModel.cameraController.stopCameraStream("Stopped by user")
                        })
                    }
                }
            }
        }

        item {
            GlassCard {
                SectionHeader(title = "Screen Mirroring")
                ToggleLine("Allow screen mirroring", prefs.screenMirrorEnabled, viewModel::setScreenEnabled)
                KeyValueRow("Status", screenState.statusText)
                KeyValueRow("Frames Sent", screenState.framesSent.toString())
                Spacer(Modifier.height(6.dpFix))
                Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm), modifier = Modifier.fillMaxWidth()) {
                    listOf("eco" to "Eco 540p", "balanced" to "Balanced", "sharp" to "Sharp 1080p").forEach { (key, label) ->
                        FilterChip(
                            selected = prefs.screenMirrorQuality == key,
                            onClick = { viewModel.setScreenQuality(key) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ConnectColors.CyanSoft,
                                selectedLabelColor = ConnectColors.CyanAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(Modifier.height(8.dpFix))
                if (!screenState.active) {
                    PrimaryCyanButton(text = "Start Screen Mirror", onClick = {
                        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        projectionLauncher.launch(mgr.createScreenCaptureIntent())
                    })
                } else {
                    SecondaryGlassButton(text = "Stop Mirroring", onClick = {
                        context.startService(
                            Intent(context, ScreenMirrorService::class.java).apply {
                                action = ScreenMirrorService.ACTION_STOP
                            }
                        )
                    })
                }
            }
        }

        item {
            GlassCard {
                SectionHeader(title = "Media Continuity & Volume")
                KeyValueRow("Session", if (media.supported) (media.title ?: media.playerName ?: "Active") else "None")
                KeyValueRow("Playback", media.playbackState)
                KeyValueRow("Volume", media.volumePercent?.let { "$it%" } ?: "Unavailable")
                if (media.supported) {
                    Spacer(Modifier.height(8.dpFix))
                    Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                        if (media.canPrevious) SecondaryGlassButton("Prev", onClick = { MediaSessionBridge.dispatchControl("previous") })
                        if (media.canPause || media.canPlay) {
                            PrimaryCyanButton(
                                text = if (media.playbackState == "playing") "Pause" else "Play",
                                onClick = {
                                    MediaSessionBridge.dispatchControl(if (media.playbackState == "playing") "pause" else "play")
                                }
                            )
                        }
                        if (media.canNext) SecondaryGlassButton("Next", onClick = { MediaSessionBridge.dispatchControl("next") })
                    }
                    if (media.canAdjustVolume) {
                        Spacer(Modifier.height(8.dpFix))
                        Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                            SecondaryGlassButton("Vol -", onClick = { MediaSessionBridge.dispatchControl("volume_down") })
                            SecondaryGlassButton("Vol +", onClick = { MediaSessionBridge.dispatchControl("volume_up") })
                        }
                    }
                }
            }
        }

        item {
            GlassCard {
                SectionHeader(title = "Browser URL Continuity")
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("https:// URL to send to Linux") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dpFix))
                OutlinedTextField(
                    value = urlTitle,
                    onValueChange = { urlTitle = it },
                    label = { Text("Optional title") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dpFix))
                PrimaryCyanButton(text = "Send URL to Desktop", onClick = {
                    viewModel.shareUrl(urlInput, urlTitle)
                    urlInput = ""
                    urlTitle = ""
                })
                Spacer(Modifier.height(8.dpFix))
                ToggleLine("Save shared link history", prefs.saveLinkHistory, viewModel::setSaveLinkHistory)
                if (sharedLinks.isNotEmpty()) {
                    Spacer(Modifier.height(6.dpFix))
                    sharedLinks.take(5).forEach { entry ->
                        KeyValueRow(entry.direction.uppercase(), entry.url)
                    }
                    SecondaryGlassButton(
                        text = "Clear Link History",
                        onClick = viewModel::clearLinkHistory,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                pendingUrls.forEach { item ->
                    Spacer(Modifier.height(10.dpFix))
                    Text("Received link: ${item.url}", color = ConnectColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                        PrimaryCyanButton(text = "Open in Browser", onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                            Phase5ContinuityBridge.dismissUrl(item.eventId)
                        })
                        SecondaryGlassButton(text = "Dismiss", onClick = {
                            Phase5ContinuityBridge.dismissUrl(item.eventId)
                        })
                    }
                }
            }
        }

        item {
            val notifGranted = viewModel.syncRegistry.isNotificationListenerEnabled()
            val eligibility = remember(permRefreshTick, notifGranted) {
                CallsSmsStatusHelper.inspect(context, notifGranted)
            }
            val remainingSecs = if (remoteInputState.active) {
                (remoteInputState.expiresAtUnix - nowUnix).coerceAtLeast(0L)
            } else {
                0L
            }
            GlassCard {
                SectionHeader(title = "Calls, SMS & Authorized Remote Input")
                ToggleLine("Forward call & SMS notification events", prefs.callsSmsEnabled, viewModel::setCallsSmsEnabled)
                KeyValueRow("Phone State Perm", if (eligibility.phoneStatePermissionGranted) "Granted" else "Optional / Not Granted")
                KeyValueRow("Receive SMS Perm", if (eligibility.smsReceivePermissionGranted) "Granted" else "Optional / Not Granted")
                KeyValueRow(
                    "Default Dialer/SMS Role",
                    if (eligibility.dialerRoleHeld || eligibility.smsRoleHeld) "Held" else "Not Default (Notification-only)"
                )
                Spacer(Modifier.height(6.dpFix))
                SecondaryGlassButton(
                    text = "Grant Call/SMS Permissions",
                    onClick = {
                        telephonyPermLauncher.launch(
                            arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.RECEIVE_SMS)
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dpFix))
                ToggleLine("Allow explicit remote input requests", prefs.remoteInputEnabled, viewModel::setRemoteInputEnabled)
                KeyValueRow("Accessibility Access", if (remoteInputState.accessibilityEnabled) "Enabled" else "Off (Optional)")
                KeyValueRow(
                    "Remote Session",
                    if (remoteInputState.active) "ACTIVE (${remainingSecs}s left)" else remoteInputState.reason
                )
                Spacer(Modifier.height(6.dpFix))
                Text(
                    text = "To allow touch gestures and navigation from your computer, turn on 404 Connect in Android Accessibility Settings and approve each session.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ConnectColors.TextMuted
                )
                Spacer(Modifier.height(8.dpFix))
                Row(horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)) {
                    SecondaryGlassButton("Accessibility Settings", onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    })
                    if (remoteInputState.active) {
                        PrimaryCyanButton("Stop Remote Input", onClick = viewModel::stopRemoteInput)
                    }
                }
            }
        }
    }
}

private val Int.dpFix: androidx.compose.ui.unit.Dp
    get() = androidx.compose.ui.unit.Dp(this.toFloat())

@Composable
private fun ToggleLine(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = ConnectColors.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onChanged,
            colors = SwitchDefaults.colors(checkedThumbColor = ConnectColors.Background, checkedTrackColor = ConnectColors.CyanAccent)
        )
    }
}
