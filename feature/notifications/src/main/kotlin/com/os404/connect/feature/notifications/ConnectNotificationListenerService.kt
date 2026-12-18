package com.os404.connect.feature.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import com.os404.connect.core.common.sync.AndroidMediaSnapshot
import com.os404.connect.core.common.sync.AndroidNotificationSignal
import com.os404.connect.core.common.sync.MediaSessionBridge
import com.os404.connect.core.common.sync.NotificationEventBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * NotificationListenerService bound only after the user explicitly grants Notification Access.
 * Captures permitted notification metadata, filters ongoing/system noise, and supports
 * bidirectional dismissal synchronization via [NotificationEventBridge].
 */
class ConnectNotificationListenerService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dismissCollectorJob: Job? = null
    private var mediaControlJob: Job? = null
    private val idToSystemKey = ConcurrentHashMap<String, String>()
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishActiveMediaSnapshot()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishActiveMediaSnapshot()
        override fun onSessionDestroyed() = refreshActiveMediaControllers()
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindPrimaryController(controllers)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        dismissCollectorJob?.cancel()
        dismissCollectorJob = scope.launch {
            NotificationEventBridge.dismissCommands.collect { notificationId ->
                val sysKey = idToSystemKey[notificationId] ?: return@collect
                runCatching { cancelNotification(sysKey) }
            }
        }
        mediaControlJob?.cancel()
        mediaControlJob = scope.launch {
            MediaSessionBridge.volumeCommands.collect { req ->
                executeMediaControl(req.action, req.value)
            }
        }
        runCatching {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            mediaSessionManager = mgr
            val cn = ComponentName(this, ConnectNotificationListenerService::class.java)
            mgr?.addOnActiveSessionsChangedListener(activeSessionsListener, cn, mainHandler)
            refreshActiveMediaControllers()
        }
    }

    override fun onListenerDisconnected() {
        dismissCollectorJob?.cancel()
        dismissCollectorJob = null
        mediaControlJob?.cancel()
        mediaControlJob = null
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
            activeController?.unregisterCallback(controllerCallback)
        }
        activeController = null
        MediaSessionBridge.updateSnapshot(AndroidMediaSnapshot(supported = false))
        super.onListenerDisconnected()
    }

    private fun refreshActiveMediaControllers() {
        runCatching {
            val cn = ComponentName(this, ConnectNotificationListenerService::class.java)
            bindPrimaryController(mediaSessionManager?.getActiveSessions(cn))
        }
    }

    private fun bindPrimaryController(controllers: List<MediaController>?) {
        activeController?.unregisterCallback(controllerCallback)
        val primary = controllers?.firstOrNull { c ->
            val actions = c.playbackState?.actions ?: 0L
            (actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS)) != 0L
        } ?: controllers?.firstOrNull()
        activeController = primary
        primary?.registerCallback(controllerCallback, mainHandler)
        publishActiveMediaSnapshot()
    }

    private fun publishActiveMediaSnapshot() {
        val c = activeController
        if (c == null) {
            MediaSessionBridge.updateSnapshot(AndroidMediaSnapshot(supported = false))
            return
        }
        val state = c.playbackState
        val meta = c.metadata
        val actions = state?.actions ?: 0L
        val playbackStr = when (state?.state) {
            PlaybackState.STATE_PLAYING -> "playing"
            PlaybackState.STATE_PAUSED -> "paused"
            else -> "stopped"
        }
        val canPlay = (actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
        val canPause = (actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
        val canNext = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L
        val canPrev = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
        val anySupported = canPlay || canPause || canNext || canPrev

        val audioMgr = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val curVol = audioMgr?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        val maxVol = audioMgr?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
        val volPct = if (curVol >= 0) ((curVol * 100) / maxVol).coerceIn(0, 100) else null

        MediaSessionBridge.updateSnapshot(
            AndroidMediaSnapshot(
                supported = anySupported,
                playerName = resolveAppLabel(c.packageName),
                title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE),
                artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST),
                album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM),
                playbackState = playbackStr,
                positionMs = (state?.position ?: 0L).coerceAtLeast(0L),
                durationMs = (meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L),
                canPlay = canPlay,
                canPause = canPause,
                canNext = canNext,
                canPrevious = canPrev,
                canAdjustVolume = audioMgr != null,
                volumePercent = volPct
            )
        )
    }

    private fun executeMediaControl(action: String, value: Int? = null) {
        if (action.startsWith("volume_")) {
            val audioMgr = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            when (action) {
                "volume_up" -> audioMgr.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                "volume_down" -> audioMgr.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                "volume_set" -> if (value != null) {
                    val maxVol = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val target = ((value.coerceIn(0, 100) * maxVol) / 100).coerceIn(0, maxVol)
                    audioMgr.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                }
            }
            publishActiveMediaSnapshot()
            return
        }
        val c = activeController ?: return
        val actions = c.playbackState?.actions ?: 0L
        val tc = c.transportControls
        mainHandler.post {
            when (action) {
                "play" -> if ((actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L) tc.play()
                "pause" -> if ((actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L) tc.pause()
                "play_pause" -> {
                    if (c.playbackState?.state == PlaybackState.STATE_PLAYING) {
                        if ((actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L) tc.pause()
                    } else {
                        if ((actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L) tc.play()
                    }
                }
                "next" -> if ((actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L) tc.skipToNext()
                "previous" -> if ((actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L) tc.skipToPrevious()
                "stop" -> if ((actions and PlaybackState.ACTION_STOP) != 0L) tc.stop() else if ((actions and PlaybackState.ACTION_PAUSE) != 0L) tc.pause()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return

        val notification = sbn.notification ?: return
        // Skip ongoing background service notifications and group summaries to prevent noise.
        val flags = notification.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_GROUP_SUMMARY) != 0
        ) {
            return
        }

        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim()

        if (title.isEmpty() && text.isNullOrEmpty()) return

        val notifId = stableNotificationId(sbn.key)
        idToSystemKey[notifId] = sbn.key

        val appName = resolveAppLabel(sbn.packageName)
        val isSensitive = notification.visibility == Notification.VISIBILITY_SECRET ||
            notification.visibility == Notification.VISIBILITY_PRIVATE ||
            notification.category == Notification.CATEGORY_CALL ||
            notification.category == Notification.CATEGORY_SYSTEM

        val iconB64 = extractSmallIconBase64(notification, sbn.packageName)

        NotificationEventBridge.emitPosted(
            AndroidNotificationSignal.Posted(
                notificationId = notifId,
                systemKey = sbn.key,
                appName = appName,
                packageName = sbn.packageName,
                title = title.ifEmpty { appName },
                body = text,
                postedAtEpochSecs = sbn.postTime / 1000L,
                dismissible = sbn.isClearable,
                isSensitive = isSensitive,
                iconBase64 = iconB64,
                category = notification.category
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val notifId = stableNotificationId(sbn.key)
        idToSystemKey.remove(notifId)
        NotificationEventBridge.emitRemoved(
            AndroidNotificationSignal.Removed(
                notificationId = notifId,
                systemKey = sbn.key,
                packageName = sbn.packageName
            )
        )
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(pkg, 0)
            }
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    private fun extractSmallIconBase64(notification: Notification, pkg: String): String? {
        return runCatching {
            val drawable: Drawable = notification.smallIcon?.loadDrawable(this)
                ?: packageManager.getApplicationIcon(pkg)
            val size = 48
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            bmp.recycle()
            val bytes = out.toByteArray()
            if (bytes.size > 16 * 1024) return null
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }.getOrNull()
    }

    companion object {
        fun createSettingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

        fun stableNotificationId(sbnKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(sbnKey.encodeToByteArray())
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}
