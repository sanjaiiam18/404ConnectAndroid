package com.os404.connect.continuity

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.os404.connect.core.common.sync.ActiveStreamState
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.protocol.MediaStreamCodec
import com.os404.connect.service.synchronization.SynchronizationEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real CameraX streamer sending JPEG frames over authenticated `404S` mTLS sockets.
 * Never activates silently without CAMERA permission and explicit start call.
 */
@Singleton
class CameraStreamController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val syncEngine: SynchronizationEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var activeSocket: Socket? = null
    @Volatile
    private var activeStreamId: String? = null
    private var provider: ProcessCameraProvider? = null
    private var controlJob: Job? = null

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    fun hasHardwareAvcEncoder(): Boolean {
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) } &&
                    (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q || info.isHardwareAccelerated)
            }
        }.getOrDefault(false)
    }

    fun startCameraStream(
        lifecycleOwner: LifecycleOwner,
        cameraFacing: String = "rear",
        width: Int = 1280,
        height: Int = 720,
        fps: Int = 24,
        quality: Int = 75,
        explicitStreamId: String? = null,
        previewSurfaceProvider: Preview.SurfaceProvider? = null
    ) {
        if (!hasCameraPermission()) {
            Phase5ContinuityBridge.updateCameraState(
                ActiveStreamState(kind = "camera", active = false, statusText = "Camera permission not granted")
            )
            return
        }
        stopCameraStream("restarting stream")

        controlJob = scope.launch {
            val opened = syncEngine.announceAndOpenMediaStream(
                kind = "camera",
                width = width,
                height = height,
                fps = fps,
                quality = quality,
                cameraFacing = cameraFacing,
                explicitStreamId = explicitStreamId
            )
            val (streamId, sock) = opened.getOrElse { err ->
                Phase5ContinuityBridge.updateCameraState(
                    ActiveStreamState(
                        kind = "camera",
                        active = false,
                        statusText = err.message ?: "Failed to open stream"
                    )
                )
                return@launch
            }
            activeStreamId = streamId
            activeSocket = sock
            Phase5ContinuityBridge.updateCameraState(
                ActiveStreamState(
                    streamId = streamId,
                    kind = "camera",
                    active = true,
                    width = width,
                    height = height,
                    fps = fps,
                    quality = quality,
                    cameraFacing = cameraFacing,
                    statusText = "Streaming $cameraFacing camera (${width}x$height @ ${fps}fps)"
                )
            )

            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                runCatching {
                    val camProvider = future.get()
                    provider = camProvider
                    camProvider.unbindAll()

                    val selector = if (cameraFacing == "front") {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    val minIntervalMs = (1000L / fps.coerceIn(1, 60)).coerceAtLeast(16L)
                    val lastFrameMs = AtomicLong(0L)
                    val seqCounter = AtomicLong(0L)

                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    analysis.setAnalyzer(analysisExecutor) { image ->
                        try {
                            val now = System.currentTimeMillis()
                            if (now - lastFrameMs.get() >= minIntervalMs && activeSocket != null) {
                                lastFrameMs.set(now)
                                val jpeg = yuvToJpeg(image, quality)
                                if (jpeg.isNotEmpty() && jpeg.size <= MediaStreamCodec.MAX_FRAME_BYTES) {
                                    val seq = seqCounter.incrementAndGet()
                                    val hdr = MediaStreamCodec.encodeFrameHeader(
                                        seq = seq,
                                        timestampMs = now,
                                        width = image.width,
                                        height = image.height,
                                        payloadLen = jpeg.size
                                    )
                                    val s = activeSocket
                                    if (s != null && !s.isClosed) {
                                        synchronized(s) {
                                            s.getOutputStream().write(hdr)
                                            s.getOutputStream().write(jpeg)
                                            s.getOutputStream().flush()
                                        }
                                        val cur = Phase5ContinuityBridge.cameraState.value
                                        Phase5ContinuityBridge.updateCameraState(
                                            cur.copy(framesSent = seq, active = true)
                                        )
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                            stopCameraStream("stream write closed")
                        } finally {
                            image.close()
                        }
                    }

                    if (previewSurfaceProvider != null) {
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewSurfaceProvider
                        }
                        camProvider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                    } else {
                        camProvider.bindToLifecycle(lifecycleOwner, selector, analysis)
                    }
                }.onFailure { err ->
                    stopCameraStream("Unable to start camera: ${err.message}")
                }
            }, ContextCompat.getMainExecutor(context))
        }
    }

    fun stopCameraStream(reason: String = "stopped by user") {
        val sid = activeStreamId
        activeStreamId = null
        val sock = activeSocket
        activeSocket = null
        runCatching { sock?.close() }
        ContextCompat.getMainExecutor(context).execute {
            runCatching { provider?.unbindAll() }
            provider = null
        }
        controlJob?.cancel()
        controlJob = null
        if (sid != null) {
            scope.launch { syncEngine.stopMediaStream(sid, "camera", reason) }
        }
        Phase5ContinuityBridge.updateCameraState(
            ActiveStreamState(kind = "camera", active = false, statusText = reason)
        )
    }

    private fun yuvToJpeg(image: ImageProxy, quality: Int): ByteArray {
        if (image.planes.size < 3) return ByteArray(0)
        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()
        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), quality.coerceIn(10, 100), out)
        return out.toByteArray()
    }
}
