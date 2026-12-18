package com.os404.connect.core.common.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemeMode(val wireName: String, val label: String) {
    SYSTEM("system", "System"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    companion object {
        fun fromWireName(name: String?): ThemeMode =
            entries.firstOrNull { it.wireName.equals(name, ignoreCase = true) } ?: SYSTEM
    }
}

@Immutable
data class ConnectPalette(
    val background: Color,
    val backgroundBottom: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceGlass: Color,
    val surfaceHighlight: Color,
    val cyanAccent: Color,
    val cyanMuted: Color,
    val cyanSoft: Color,
    val borderSubtle: Color,
    val borderCyan: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val statusConnected: Color,
    val statusWarning: Color,
    val statusError: Color,
    val statusNeutral: Color,
    val onCyan: Color
)

val DarkConnectPalette = ConnectPalette(
    background = Color(0xFF070B12),
    backgroundBottom = Color(0xFF0B1320),
    surface = Color(0xFF0E1725),
    surfaceElevated = Color(0xFF142033),
    surfaceGlass = Color(0xE00E1725),
    surfaceHighlight = Color(0xFF1A2940),
    cyanAccent = Color(0xFF22D3EE),
    cyanMuted = Color(0xFF38BDF8),
    cyanSoft = Color(0x2222D3EE),
    borderSubtle = Color(0xFF1E2C42),
    borderCyan = Color(0x6622D3EE),
    textPrimary = Color(0xFFF1F5F9),
    textSecondary = Color(0xFF94A3B8),
    textMuted = Color(0xFF64748B),
    statusConnected = Color(0xFF10B981),
    statusWarning = Color(0xFFF59E0B),
    statusError = Color(0xFFEF4444),
    statusNeutral = Color(0xFF64748B),
    onCyan = Color(0xFF042029)
)

val LightConnectPalette = ConnectPalette(
    background = Color(0xFFF1F5F9),
    backgroundBottom = Color(0xFFE5EEF8),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFFFFFFF),
    surfaceGlass = Color(0xF5FFFFFF),
    surfaceHighlight = Color(0xFFE0F2FE),
    cyanAccent = Color(0xFF0284C7),
    cyanMuted = Color(0xFF0369A1),
    cyanSoft = Color(0x1E0284C7),
    borderSubtle = Color(0xFFDCE4F0),
    borderCyan = Color(0x550284C7),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textMuted = Color(0xFF64748B),
    statusConnected = Color(0xFF059669),
    statusWarning = Color(0xFFD97706),
    statusError = Color(0xFFDC2626),
    statusNeutral = Color(0xFF64748B),
    onCyan = Color(0xFFFFFFFF)
)

val LocalConnectPalette = staticCompositionLocalOf { DarkConnectPalette }

object ConnectColors {
    val Background: Color @Composable get() = LocalConnectPalette.current.background
    val BackgroundBottom: Color @Composable get() = LocalConnectPalette.current.backgroundBottom
    val Surface: Color @Composable get() = LocalConnectPalette.current.surface
    val SurfaceElevated: Color @Composable get() = LocalConnectPalette.current.surfaceElevated
    val SurfaceGlass: Color @Composable get() = LocalConnectPalette.current.surfaceGlass
    val SurfaceHighlight: Color @Composable get() = LocalConnectPalette.current.surfaceHighlight

    val CyanAccent: Color @Composable get() = LocalConnectPalette.current.cyanAccent
    val CyanMuted: Color @Composable get() = LocalConnectPalette.current.cyanMuted
    val CyanSoft: Color @Composable get() = LocalConnectPalette.current.cyanSoft
    val BorderSubtle: Color @Composable get() = LocalConnectPalette.current.borderSubtle
    val BorderCyan: Color @Composable get() = LocalConnectPalette.current.borderCyan

    val TextPrimary: Color @Composable get() = LocalConnectPalette.current.textPrimary
    val TextSecondary: Color @Composable get() = LocalConnectPalette.current.textSecondary
    val TextMuted: Color @Composable get() = LocalConnectPalette.current.textMuted

    val StatusConnected: Color @Composable get() = LocalConnectPalette.current.statusConnected
    val StatusWarning: Color @Composable get() = LocalConnectPalette.current.statusWarning
    val StatusError: Color @Composable get() = LocalConnectPalette.current.statusError
    val StatusNeutral: Color @Composable get() = LocalConnectPalette.current.statusNeutral
    val OnCyan: Color @Composable get() = LocalConnectPalette.current.onCyan
}

object ConnectSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
}

private fun paletteToDarkColorScheme(p: ConnectPalette) = darkColorScheme(
    primary = p.cyanAccent,
    onPrimary = p.onCyan,
    primaryContainer = Color(0xFF003642),
    onPrimaryContainer = Color(0xFF9BF0FF),
    secondary = p.cyanMuted,
    onSecondary = Color(0xFF001E2E),
    background = p.background,
    onBackground = p.textPrimary,
    surface = p.surface,
    onSurface = p.textPrimary,
    surfaceVariant = p.surfaceElevated,
    onSurfaceVariant = p.textSecondary,
    outline = p.borderSubtle,
    error = p.statusError,
    onError = Color.White
)

private fun paletteToLightColorScheme(p: ConnectPalette) = lightColorScheme(
    primary = p.cyanAccent,
    onPrimary = p.onCyan,
    primaryContainer = Color(0xFFCFF4FC),
    onPrimaryContainer = Color(0xFF003644),
    secondary = p.cyanMuted,
    onSecondary = Color.White,
    background = p.background,
    onBackground = p.textPrimary,
    surface = p.surface,
    onSurface = p.textPrimary,
    surfaceVariant = p.surfaceElevated,
    onSurfaceVariant = p.textSecondary,
    outline = p.borderSubtle,
    error = p.statusError,
    onError = Color.White
)

val ConnectTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.25).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.25.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    )
)

@Composable
fun ConnectTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val palette = if (useDark) DarkConnectPalette else LightConnectPalette
    val colorScheme = if (useDark) paletteToDarkColorScheme(palette) else paletteToLightColorScheme(palette)

    CompositionLocalProvider(LocalConnectPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ConnectTypography,
            content = content
        )
    }
}
