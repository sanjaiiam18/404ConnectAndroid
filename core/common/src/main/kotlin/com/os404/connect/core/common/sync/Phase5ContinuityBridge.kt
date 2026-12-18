package com.os404.connect.core.common.sync

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class PendingUrlShare(
    val eventId: String,
    val deviceId: String,
    val url: String,
    val title: String,
    val timestampMs: Long
)

data class PendingRemoteInputRequest(
    val sessionId: String,
    val deviceId: String,
    val ttlSecs: Long,
    val reason: String
)

data class ActiveRemoteInputState(
    val sessionId: String = "",
    val active: Boolean = false,
    val expiresAtUnix: Long = 0L,
    val reason: String = "inactive",
    val accessibilityEnabled: Boolean = false
)

data class RemoteInputCommandEvent(
    val sessionId: String,
    val kind: String,
    val xNorm: Float,
    val yNorm: Float,
    val dx: Float,
    val dy: Float,
    val text: String?,
    val keyCode: String?
)

data class ActiveStreamState(
    val streamId: String = "",
    val kind: String = "",
    val active: Boolean = false,
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 24,
    val quality: Int = 75,
    val cameraFacing: String = "rear",
    val framesSent: Long = 0L,
    val statusText: String = "Idle"
)

data class PendingDesktopStreamRequest(
    val streamId: String,
    val deviceId: String,
    val kind: String,
    val cameraFacing: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val quality: Int
)

/**
 * Shared in-process bridge for Phase 5 Continuity (URL confirmation, Remote Input consent/dispatch,
 * and Camera/Screen stream telemetry + Android Sharesheet intake).
 */
object Phase5ContinuityBridge {
    private val _pendingUrls = MutableStateFlow<List<PendingUrlShare>>(emptyList())
    val pendingUrls: StateFlow<List<PendingUrlShare>> = _pendingUrls.asStateFlow()

    private val _pendingRemoteInputReq = MutableStateFlow<PendingRemoteInputRequest?>(null)
    val pendingRemoteInputReq: StateFlow<PendingRemoteInputRequest?> = _pendingRemoteInputReq.asStateFlow()

    private val _remoteInputState = MutableStateFlow(ActiveRemoteInputState())
    val remoteInputState: StateFlow<ActiveRemoteInputState> = _remoteInputState.asStateFlow()

    private val _remoteInputCommands = MutableSharedFlow<RemoteInputCommandEvent>(extraBufferCapacity = 64)
    val remoteInputCommands: SharedFlow<RemoteInputCommandEvent> = _remoteInputCommands.asSharedFlow()

    private val _accessibilityEnabled = MutableStateFlow(false)
    val accessibilityEnabled: StateFlow<Boolean> = _accessibilityEnabled.asStateFlow()

    private val _cameraState = MutableStateFlow(ActiveStreamState(kind = "camera"))
    val cameraState: StateFlow<ActiveStreamState> = _cameraState.asStateFlow()

    private val _screenState = MutableStateFlow(ActiveStreamState(kind = "screen"))
    val screenState: StateFlow<ActiveStreamState> = _screenState.asStateFlow()

    private val _pendingStreamRequest = MutableStateFlow<PendingDesktopStreamRequest?>(null)
    val pendingStreamRequest: StateFlow<PendingDesktopStreamRequest?> = _pendingStreamRequest.asStateFlow()

    private val _sharedFromOsTexts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val sharedFromOsTexts: SharedFlow<String> = _sharedFromOsTexts.asSharedFlow()

    private val _sharedFromOsUris = MutableSharedFlow<List<String>>(extraBufferCapacity = 16)
    val sharedFromOsUris: SharedFlow<List<String>> = _sharedFromOsUris.asSharedFlow()

    fun addPendingUrl(item: PendingUrlShare) {
        _pendingUrls.value = (listOf(item) + _pendingUrls.value).distinctBy { it.eventId }.take(20)
    }

    fun dismissUrl(eventId: String) {
        _pendingUrls.value = _pendingUrls.value.filterNot { it.eventId == eventId }
    }

    fun setPendingRemoteInputRequest(req: PendingRemoteInputRequest?) {
        _pendingRemoteInputReq.value = req
    }

    fun updateRemoteInputState(state: ActiveRemoteInputState) {
        _remoteInputState.value = state.copy(accessibilityEnabled = _accessibilityEnabled.value)
    }

    fun setAccessibilityEnabled(enabled: Boolean) {
        _accessibilityEnabled.value = enabled
        _remoteInputState.value = _remoteInputState.value.copy(accessibilityEnabled = enabled)
    }

    fun dispatchRemoteInputCommand(ev: RemoteInputCommandEvent) {
        _remoteInputCommands.tryEmit(ev)
    }

    fun updateCameraState(state: ActiveStreamState) {
        _cameraState.value = state
    }

    fun updateScreenState(state: ActiveStreamState) {
        _screenState.value = state
    }

    fun setPendingStreamRequest(req: PendingDesktopStreamRequest?) {
        _pendingStreamRequest.value = req
    }

    fun enqueueSharedTextFromAndroid(text: String) {
        _sharedFromOsTexts.tryEmit(text)
    }

    fun enqueueSharedUrisFromAndroid(uris: List<String>) {
        if (uris.isNotEmpty()) _sharedFromOsUris.tryEmit(uris)
    }
}
