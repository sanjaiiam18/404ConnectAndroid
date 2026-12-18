package com.os404.connect.feature.pairing

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.os404.connect.core.common.components.GlassCard
import com.os404.connect.core.common.components.KeyValueRow
import com.os404.connect.core.common.components.PrimaryCyanButton
import com.os404.connect.core.common.components.SecondaryGlassButton
import com.os404.connect.core.common.components.StatusPill
import com.os404.connect.core.common.components.VerificationCodeBox
import com.os404.connect.core.common.model.ConnectionEvent
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.model.PendingPairingSession
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.protocol.ProtocolConstants
import com.os404.connect.core.security.PairingCrypto
import com.os404.connect.service.connection.DeviceConnectionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class PairingUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val pendingPairing: PendingPairingSession? = null,
    val isConnectingQr: Boolean = false,
    val errorMessage: String? = null
)

@HiltViewModel
class PairingViewModel @Inject constructor(
    private val coordinator: DeviceConnectionCoordinator
) : ViewModel() {

    private val isSubmittingQr = MutableStateFlow(false)
    private val errorFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<PairingUiState> = combine(
        coordinator.connectionState,
        coordinator.pendingPairing,
        isSubmittingQr,
        errorFlow
    ) { connState, pending, submitting, err ->
        PairingUiState(
            connectionState = connState,
            pendingPairing = pending,
            isConnectingQr = submitting,
            errorMessage = err
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PairingUiState())

    init {
        viewModelScope.launch {
            coordinator.events.collect { event ->
                when (event) {
                    is ConnectionEvent.PairingRejected -> {
                        errorFlow.value = "Pairing rejected by ${event.deviceId}: ${event.reason}"
                    }
                    is ConnectionEvent.Error -> {
                        errorFlow.value = event.message
                    }
                    else -> Unit
                }
            }
        }
    }

    fun submitQrUri(uri: String) {
        if (isSubmittingQr.value || coordinator.pendingPairing.value != null) return
        if (!uri.trim().startsWith(ProtocolConstants.PAIRING_QR_PREFIX)) {
            errorFlow.value = "QR code is not a valid 404 Connect pairing payload"
            return
        }
        viewModelScope.launch {
            isSubmittingQr.value = true
            errorFlow.value = null
            coordinator.pairWithQrUri(uri.trim())
                .onFailure { err ->
                    errorFlow.value = err.message ?: "Failed to initiate QR pairing"
                }
            isSubmittingQr.value = false
        }
    }

    fun approvePairing() {
        viewModelScope.launch {
            errorFlow.value = null
            coordinator.approvePairing()
                .onFailure { err ->
                    errorFlow.value = err.message ?: "Approval failed"
                }
        }
    }

    fun cancelOrRejectPairing() {
        viewModelScope.launch {
            errorFlow.value = null
            coordinator.rejectOrCancelPairing("cancelled on Android")
        }
    }

    fun clearError() {
        errorFlow.value = null
    }
}

@Composable
fun PairingScreen(
    onPairingComplete: () -> Unit,
    viewModel: PairingViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var showManualEntry by remember { mutableStateOf(false) }
    var manualUri by remember { mutableStateOf("") }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(state.connectionState) {
        if (state.connectionState == ConnectionState.CONNECTED) {
            onPairingComplete()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(ConnectSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ConnectSpacing.lg)
    ) {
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
                    text = "Pair Computer",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ConnectColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "QR code & 6-digit security verification",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusPill(state = state.connectionState)
        }

        state.errorMessage?.let { err ->
            GlassCard {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.StatusError
                )
            }
        }

        val pending = state.pendingPairing
        if (pending != null) {
            PairingApprovalCard(
                pending = pending,
                onApprove = viewModel::approvePairing,
                onCancel = viewModel::cancelOrRejectPairing
            )
        } else {
            GlassCard(highlighted = true) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.sm)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QrCodeScanner,
                        contentDescription = null,
                        tint = ConnectColors.CyanAccent
                    )
                    Text(
                        text = "Scan Pairing QR on 404OS",
                        style = MaterialTheme.typography.titleLarge,
                        color = ConnectColors.TextPrimary
                    )
                }
                Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                Text(
                    text = "Open 404 Connect on your 404OS computer to generate a short-lived QR code. Private keys never leave your device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.TextSecondary
                )
                Spacer(modifier = Modifier.height(ConnectSpacing.lg))

                if (state.isConnectingQr) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = ConnectColors.CyanAccent)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Verifying secure connection...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ConnectColors.TextSecondary
                            )
                        }
                    }
                } else if (hasCameraPermission) {
                    QrScannerViewport(
                        onQrDecoded = viewModel::submitQrUri,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(16.dp))
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ConnectColors.Surface, RoundedCornerShape(16.dp))
                            .padding(ConnectSpacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CameraAlt,
                            contentDescription = null,
                            tint = ConnectColors.CyanAccent,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "Camera permission is requested only when scanning a pairing QR code.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ConnectColors.TextSecondary
                        )
                        PrimaryCyanButton(
                            text = "Enable Camera for QR Scan",
                            onClick = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(ConnectSpacing.md))
                TextButton(
                    onClick = { showManualEntry = !showManualEntry },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(
                        text = if (showManualEntry) "Hide Manual URI" else "Enter Pairing URI Manually",
                        color = ConnectColors.CyanAccent
                    )
                }

                if (showManualEntry) {
                    OutlinedTextField(
                        value = manualUri,
                        onValueChange = { manualUri = it },
                        label = { Text("404connect://pair?data=...") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ConnectColors.CyanAccent,
                            unfocusedBorderColor = ConnectColors.BorderSubtle,
                            focusedTextColor = ConnectColors.TextPrimary,
                            unfocusedTextColor = ConnectColors.TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(ConnectSpacing.sm))
                    PrimaryCyanButton(
                        text = "Connect With URI",
                        onClick = { viewModel.submitQrUri(manualUri) },
                        enabled = manualUri.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun PairingApprovalCard(
    pending: PendingPairingSession,
    onApprove: () -> Unit,
    onCancel: () -> Unit
) {
    var nowSecs by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    LaunchedEffect(pending.expiresAtEpochSecs) {
        while (true) {
            nowSecs = System.currentTimeMillis() / 1000L
            delay(1_000L)
        }
    }
    val remaining = (pending.expiresAtEpochSecs - nowSecs).coerceAtLeast(0L)

    GlassCard(highlighted = true) {
        Text(
            text = "MUTUAL PAIRING APPROVAL",
            style = MaterialTheme.typography.labelMedium,
            color = ConnectColors.CyanAccent
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = pending.peerDeviceName,
            style = MaterialTheme.typography.headlineMedium,
            color = ConnectColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        KeyValueRow("Endpoint", "${pending.peerIpAddress}:${pending.peerTcpPort}", monospaceValue = true)
        KeyValueRow("Certificate", PairingCrypto.formatFingerprintShort(pending.peerFingerprint), monospaceValue = true)
        KeyValueRow("Session Expires", "${remaining}s", monospaceValue = true)
        Spacer(modifier = Modifier.height(ConnectSpacing.lg))

        VerificationCodeBox(code = pending.verificationCode)

        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        Text(
            text = "Confirm that this exact 6-digit code matches the code shown on ${pending.peerDeviceName}.",
            style = MaterialTheme.typography.bodyMedium,
            color = ConnectColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.lg))

        if (pending.awaitingRemoteApproval) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = ConnectColors.CyanAccent
                )
                Text(
                    text = "Approved on Android. Waiting for approval on ${pending.peerDeviceName}...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectColors.TextPrimary
                )
            }
            Spacer(modifier = Modifier.height(ConnectSpacing.md))
            SecondaryGlassButton(
                text = "Cancel Pairing",
                onClick = onCancel,
                tint = ConnectColors.StatusError,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
            ) {
                SecondaryGlassButton(
                    text = "Reject",
                    onClick = onCancel,
                    tint = ConnectColors.StatusError,
                    modifier = Modifier.weight(0.42f)
                )
                PrimaryCyanButton(
                    text = "Approve & Pair",
                    icon = Icons.Outlined.CheckCircle,
                    onClick = onApprove,
                    enabled = remaining > 0L,
                    modifier = Modifier.weight(0.58f)
                )
            }
        }
    }
}

@Composable
private fun QrScannerViewport(
    onQrDecoded: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val decodedOnce = remember { AtomicBoolean(false) }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    val cameraProvider = cameraProviderFuture.get()
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { imageAnalysis ->
                            imageAnalysis.setAnalyzer(
                                executor,
                                ZxingQrAnalyzer { raw ->
                                    if (raw.startsWith(ProtocolConstants.PAIRING_QR_PREFIX) &&
                                        decodedOnce.compareAndSet(false, true)
                                    ) {
                                        ContextCompat.getMainExecutor(ctx).execute {
                                            onQrDecoded(raw)
                                        }
                                    }
                                }
                            )
                        }
                    runCatching {
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis
                        )
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(210.dp)
                .border(2.dp, ConnectColors.CyanAccent, RoundedCornerShape(18.dp))
        )
    }
}

private class ZxingQrAnalyzer(
    private val onQrDetected: (String) -> Unit
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
    }

    override fun analyze(image: ImageProxy) {
        try {
            if (image.format != ImageFormat.YUV_420_888 &&
                image.format != ImageFormat.YUV_422_888 &&
                image.format != ImageFormat.YUV_444_888
            ) {
                return
            }
            val plane = image.planes[0]
            val buffer = plane.buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)

            val source = PlanarYUVLuminanceSource(
                bytes,
                plane.rowStride,
                image.height,
                0,
                0,
                image.width,
                image.height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = reader.decodeWithState(bitmap)
            onQrDetected(result.text)
        } catch (_: Exception) {
            // Frame did not contain a readable QR code.
        } finally {
            reader.reset()
            image.close()
        }
    }
}
