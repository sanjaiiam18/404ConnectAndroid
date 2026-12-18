package com.os404.connect.feature.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.os404.connect.core.common.components.GlassCard
import com.os404.connect.core.common.components.PrimaryCyanButton
import com.os404.connect.core.common.components.SecondaryGlassButton
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectSpacing
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.security.DeviceIdentityProvider
import com.os404.connect.core.security.PairingCrypto
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val identityProvider: DeviceIdentityProvider,
    private val preferencesRepository: AppPreferencesRepository
) : ViewModel() {

    val initialIdentity = identityProvider.getOrCreateIdentity()

    fun completeOnboarding(deviceName: String, onFinished: () -> Unit) {
        viewModelScope.launch {
            val clean = deviceName.trim().ifEmpty { initialIdentity.deviceName }
            identityProvider.updateDeviceName(clean)
            preferencesRepository.setLocalDeviceName(clean)
            preferencesRepository.setOnboardingCompleted(true)
            onFinished()
        }
    }
}

@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel()
) {
    val pagerState = rememberPagerState(pageCount = { 4 })
    val scope = rememberCoroutineScope()
    var deviceName by remember { mutableStateOf(viewModel.initialIdentity.deviceName) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(ConnectColors.Background, ConnectColors.BackgroundBottom)
                )
            )
            .padding(ConnectSpacing.xl)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "404 CONNECT",
                    style = MaterialTheme.typography.labelMedium,
                    color = ConnectColors.CyanAccent
                )
                Text(
                    text = "STEP ${pagerState.currentPage + 1} / 4",
                    style = MaterialTheme.typography.labelMedium,
                    color = ConnectColors.TextMuted
                )
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { page ->
                when (page) {
                    0 -> OnboardingHeroPage(
                        icon = Icons.Outlined.Devices,
                        title = "Bridge Android & 404OS",
                        subtitle = "Direct encrypted peer-to-peer connectivity with your 404OS computer over your local network.",
                        highlights = listOf(
                            "Hardware-backed device identity and private keys",
                            "End-to-end encrypted local network connection",
                            "Live battery telemetry, discovery, and device control"
                        )
                    )
                    1 -> OnboardingHeroPage(
                        icon = Icons.Outlined.QrCodeScanner,
                        title = "Zero Implicit Trust",
                        subtitle = "Discovery never trusts a device automatically. Pairing requires a cryptographic handshake.",
                        highlights = listOf(
                            "Scan the short-lived pairing QR on your 404OS machine",
                            "Verify the 6-digit authentication code on both screens",
                            "Revoke paired devices at any time with immediate disconnect"
                        )
                    )
                    2 -> OnboardingHeroPage(
                        icon = Icons.Outlined.Shield,
                        title = "Permissions On Demand",
                        subtitle = "404 Connect never requests all permissions upfront. You grant access only when enabling a feature.",
                        highlights = listOf(
                            "Camera is requested only when opening the QR scanner",
                            "Nearby Wi-Fi access is requested only for LAN discovery",
                            "Notification & File access stay disabled until you opt in"
                        )
                    )
                    3 -> OnboardingNamePage(
                        deviceName = deviceName,
                        onNameChange = { deviceName = it },
                        fingerprint = PairingCrypto.formatFingerprintShort(
                            viewModel.initialIdentity.certFingerprint
                        )
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(ConnectSpacing.lg)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    repeat(4) { idx ->
                        val active = idx == pagerState.currentPage
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .height(6.dp)
                                .width(if (active) 24.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) ConnectColors.CyanAccent else ConnectColors.SurfaceHighlight
                                )
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ConnectSpacing.md)
                ) {
                    if (pagerState.currentPage > 0) {
                        SecondaryGlassButton(
                            text = "Back",
                            onClick = {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                }
                            },
                            modifier = Modifier.weight(0.38f)
                        )
                    }
                    PrimaryCyanButton(
                        text = if (pagerState.currentPage == 3) "Complete Setup" else "Continue",
                        onClick = {
                            if (pagerState.currentPage < 3) {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                }
                            } else {
                                viewModel.completeOnboarding(deviceName, onFinished)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingHeroPage(
    icon: ImageVector,
    title: String,
    subtitle: String,
    highlights: List<String>
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = ConnectSpacing.xl),
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(ConnectColors.CyanSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ConnectColors.CyanAccent,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(modifier = Modifier.height(ConnectSpacing.xl))
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            color = ConnectColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyLarge,
            color = ConnectColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.xl))
        GlassCard(highlighted = true) {
            Column(verticalArrangement = Arrangement.spacedBy(ConnectSpacing.md)) {
                highlights.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = ConnectColors.CyanAccent,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(16.dp)
                        )
                        Text(
                            text = item,
                            style = MaterialTheme.typography.bodyMedium,
                            color = ConnectColors.TextPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingNamePage(
    deviceName: String,
    onNameChange: (String) -> Unit,
    fingerprint: String
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = ConnectSpacing.xl),
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(ConnectColors.CyanSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = ConnectColors.CyanAccent,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(modifier = Modifier.height(ConnectSpacing.xl))
        Text(
            text = "Name This Device",
            style = MaterialTheme.typography.displaySmall,
            color = ConnectColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.md))
        Text(
            text = "This name will appear on your 404OS desktop during discovery and pairing.",
            style = MaterialTheme.typography.bodyLarge,
            color = ConnectColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.xl))
        OutlinedTextField(
            value = deviceName,
            onValueChange = onNameChange,
            singleLine = true,
            label = { Text("Android Device Name") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ConnectColors.CyanAccent,
                unfocusedBorderColor = ConnectColors.BorderSubtle,
                focusedLabelColor = ConnectColors.CyanAccent,
                focusedTextColor = ConnectColors.TextPrimary,
                unfocusedTextColor = ConnectColors.TextPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(ConnectSpacing.lg))
        GlassCard {
            Text(
                text = "DEVICE SECURITY FINGERPRINT",
                style = MaterialTheme.typography.labelMedium,
                color = ConnectColors.CyanAccent
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = fingerprint,
                style = MaterialTheme.typography.labelMedium,
                color = ConnectColors.TextSecondary
            )
        }
    }
}
