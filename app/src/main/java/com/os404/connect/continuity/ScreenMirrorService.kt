package com.os404.connect.continuity

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.os404.connect.core.common.sync.ActiveStreamState
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.protocol.MediaStreamCodec
import com.os404.connect.service.synchronization.SynchronizationEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * Foreground service hosting MediaProjection VirtualDisplay screen capture after explicit user consent.
 * Streams JPEG frames over authenticated `404S` mTLS channel and tears down cleanly if revoked.
 */
@AndroidEntryPoint
class ScreenMirrorService : Service() {

    @Inject
    lateinit var syncEngine: SynchronizationEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null

    @Volatile
    private var activeSocket: Socket? = null
    @Volatile
    private var activeStreamId: String? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCaptureAndService("Screen sharing stopped by Android")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCaptureAndService("stopped by user")
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val dataIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra<Intent>(EXTRA_DATA_INTENT)
        }
        if (intent == null || resultCode != Activity.RESULT_OK || dataIntent == null) {
            stopCaptureAndService("Screen sharing permission was not granted")
            return START_NOT_STICKY
        }

        val width = intent.getIntExtra(EXTRA_WIDTH, 720)
        val height = intent.getIntExtra(EXTRA_HEIGHT, 1280)
        val fps = intent.getIntExtra(EXTRA_FPS, 15)
        val quality = intent.getIntExtra(EXTRA_QUALITY, 70)
        val explicitId = intent.getStringExtra(EXTRA_STREAM_ID)

        ensureChannelAndStartForeground()

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, dataIntent)
        mediaProjection = projection
        val ht = HandlerThread("404ScreenMirror").apply { start() }
        captureThread = ht
        val handler = Handler(ht.looper)
        projection?.registerCallback(projectionCallback, handler)

        scope.launch {
            val opened = syncEngine.announceAndOpenMediaStream(
                kind = "screen",
                width = width,
                height = height,
                fps = fps,
                quality = quality,
                explicitStreamId = explicitId
            )
            val (streamId, sock) = opened.getOrElse { err ->
                stopCaptureAndService(err.message ?: "Failed to connect screen stream")
                return@launch
            }
            activeStreamId = streamId
            activeSocket = sock
            Phase5ContinuityBridge.updateScreenState(
                ActiveStreamState(
                    streamId = streamId,
                    kind = "screen",
                    active = true,
                    width = width,
                    height = height,
                    fps = fps,
                    quality = quality,
                    statusText = "Mirroring screen (${width}x$height @ ${fps}fps)"
                )
            )

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            val minIntervalMs = (1000L / fps.coerceIn(1, 30)).coerceAtLeast(33L)
            val lastMs = AtomicLong(0L)
            val seq = AtomicLong(0L)

            reader.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastMs.get() >= minIntervalMs && activeSocket != null) {
                        lastMs.set(now)
                        val plane = img.planes[0]
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        val rowPadding = rowStride - pixelStride * width
                        val bmp = Bitmap.createBitmap(
                            width + rowPadding / pixelStride,
                            height,
                            Bitmap.Config.ARGB_8888
                        )
                        bmp.copyPixelsFromBuffer(plane.buffer)
                        val cropped = if (rowPadding > 0) Bitmap.createBitmap(bmp, 0, 0, width, height) else bmp
                        val out = ByteArrayOutputStream()
                        cropped.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 95), out)
                        if (cropped !== bmp) cropped.recycle()
                        bmp.recycle()
                        val bytes = out.toByteArray()
                        if (bytes.isNotEmpty() && bytes.size <= MediaStreamCodec.MAX_FRAME_BYTES) {
                            val nextSeq = seq.incrementAndGet()
                            val hdr = MediaStreamCodec.encodeFrameHeader(nextSeq, now, width, height, bytes.size)
                            val s = activeSocket
                            if (s != null && !s.isClosed) {
                                synchronized(s) {
                                    s.getOutputStream().write(hdr)
                                    s.getOutputStream().write(bytes)
                                    s.getOutputStream().flush()
                                }
                                Phase5ContinuityBridge.updateScreenState(
                                    Phase5ContinuityBridge.screenState.value.copy(framesSent = nextSeq)
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                    stopCaptureAndService("screen stream disconnected")
                } finally {
                    img.close()
                }
            }, handler)

            val density = resources.displayMetrics.densityDpi
            virtualDisplay = projection?.createVirtualDisplay(
                "404ConnectMirror",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
        }

        return START_NOT_STICKY
    }

    private fun ensureChannelAndStartForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "404 Connect Screen Mirror", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("404 Connect Screen Mirroring Active")
            .setContentText("Your screen is being shared securely with your computer.")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun stopCaptureAndService(reason: String) {
        val sid = activeStreamId
        activeStreamId = null
        val sock = activeSocket
        activeSocket = null
        runCatching { sock?.close() }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        if (sid != null) {
            scope.launch { syncEngine.stopMediaStream(sid, "screen", reason) }
        }
        Phase5ContinuityBridge.updateScreenState(
            ActiveStreamState(kind = "screen", active = false, statusText = reason)
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.os404.connect.action.START_SCREEN_MIRROR"
        const val ACTION_STOP = "com.os404.connect.action.STOP_SCREEN_MIRROR"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA_INTENT = "data_intent"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_FPS = "fps"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_STREAM_ID = "stream_id"
        private const val CHANNEL_ID = "404connect_screen_mirror"
        private const val NOTIF_ID = 4042
    }
}
