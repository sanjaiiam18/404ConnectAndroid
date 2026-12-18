package com.os404.connect.core.common.sync

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class AndroidMediaSnapshot(
    val supported: Boolean = false,
    val playerName: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val playbackState: String = "stopped",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val canPlay: Boolean = false,
    val canPause: Boolean = false,
    val canNext: Boolean = false,
    val canPrevious: Boolean = false,
    val canAdjustVolume: Boolean = false,
    val volumePercent: Int? = null
)

data class MediaControlRequest(
    val action: String,
    val value: Int? = null
)

/**
 * In-process bridge between Android's MediaSessionManager observer (inside
 * NotificationListenerService) and SynchronizationEngine.
 */
object MediaSessionBridge {
    private val _snapshot = MutableStateFlow(AndroidMediaSnapshot())
    val snapshot: StateFlow<AndroidMediaSnapshot> = _snapshot.asStateFlow()

    private val _controlCommands = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val controlCommands: SharedFlow<String> = _controlCommands.asSharedFlow()

    private val _volumeCommands = MutableSharedFlow<MediaControlRequest>(extraBufferCapacity = 32)
    val volumeCommands: SharedFlow<MediaControlRequest> = _volumeCommands.asSharedFlow()

    fun updateSnapshot(newSnapshot: AndroidMediaSnapshot) {
        _snapshot.value = newSnapshot
    }

    fun dispatchControl(action: String, value: Int? = null) {
        _controlCommands.tryEmit(action)
        _volumeCommands.tryEmit(MediaControlRequest(action, value))
    }
}
