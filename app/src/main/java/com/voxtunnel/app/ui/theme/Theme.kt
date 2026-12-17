package com.voxtunnel.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.voxtunnel.app.data.model.AppThemeMode

private val DarkScheme = darkColorScheme(
    primary = NvGreenBright,
    onPrimary = Color(0xFF0A1400),
    primaryContainer = NvGreenDim,
    onPrimaryContainer = NvGreenBright,
    secondary = TunnelCyan,
    onSecondary = Color(0xFF002026),
    secondaryContainer = TunnelCyanDim,
    onSecondaryContainer = TunnelCyan,
    tertiary = OfflineAmber,
    onTertiary = Color(0xFF261900),
    tertiaryContainer = OfflineAmberDim,
    onTertiaryContainer = OfflineAmber,
    error = DangerRed,
    onError = Color.White,
    errorContainer = DangerRedDim,
    onErrorContainer = Color(0xFFFCA5A5),
    background = DarkBg,
    onBackground = DarkText,
    surface = DarkSurface,
    onSurface = DarkText,
    surfaceVariant = DarkSurfaceHigh,
    onSurfaceVariant = DarkTextMuted,
    outline = DarkBorder,
    outlineVariant = Color(0xFF1B2233)
)

private val AmoledScheme = DarkScheme.copy(
    background = AmoledBg,
    surface = AmoledSurface,
    surfaceVariant = AmoledSurfaceHigh,
    outline = Color(0xFF1C2333)
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF4F7D00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F5BD),
    onPrimaryContainer = Color(0xFF192B00),
    secondary = Color(0xFF0891B2),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF083344),
    tertiary = Color(0xFFB45309),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF451A03),
    error = Color(0xFFDC2626),
    onError = Color.White,
    background = LightBg,
    onBackground = LightText,
    surface = LightSurface,
    onSurface = LightText,
    surfaceVariant = LightSurfaceHigh,
    onSurfaceVariant = LightTextMuted,
    outline = LightBorder,
    outlineVariant = Color(0xFFE2E8F0)
)

@Composable
fun VoxTunnelTheme(
    mode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val scheme = when (mode) {
        AppThemeMode.DARK -> DarkScheme
        AppThemeMode.AMOLED -> AmoledScheme
        AppThemeMode.LIGHT -> LightScheme
        AppThemeMode.SYSTEM -> if (isSystemInDarkTheme()) DarkScheme else LightScheme
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = VoxTypography,
        content = content
    )
}
