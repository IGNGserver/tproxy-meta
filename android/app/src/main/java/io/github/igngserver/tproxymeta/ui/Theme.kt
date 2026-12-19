package io.github.igngserver.tproxymeta.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object AppColors {
    val AccentBlue = Color(0xFF0D84FF)
    val AccentBlueDark = Color(0xFF3B9BFF)
    val ActiveGreen = Color(0xFF10B981)
    val SleepAmber = Color(0xFFF59E0B)
    val ErrorRed = Color(0xFFEF4444)

    val LightBg = Color(0xFFF4F6FA)
    val LightCard = Color(0xFFFFFFFF)
    val LightCardMuted = Color(0xFFECEFF5)
    val LightDivider = Color(0xFFE8ECF2)
    val LightTextPrimary = Color(0xFF12161F)
    val LightTextSecondary = Color(0xFF6B7280)

    val DarkBg = Color(0xFF0C0E13)
    val DarkCard = Color(0xFF161A22)
    val DarkCardMuted = Color(0xFF212632)
    val DarkDivider = Color(0xFF252B38)
    val DarkTextPrimary = Color(0xFFF3F4F6)
    val DarkTextSecondary = Color(0xFF9CA3AF)
}

private val LightScheme = lightColorScheme(
    primary = AppColors.AccentBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F0FF),
    onPrimaryContainer = Color(0xFF004A99),
    secondary = AppColors.ActiveGreen,
    background = AppColors.LightBg,
    onBackground = AppColors.LightTextPrimary,
    surface = AppColors.LightCard,
    onSurface = AppColors.LightTextPrimary,
    surfaceVariant = AppColors.LightCardMuted,
    onSurfaceVariant = AppColors.LightTextSecondary,
    outlineVariant = AppColors.LightDivider,
    error = AppColors.ErrorRed
)

private val DarkScheme = darkColorScheme(
    primary = AppColors.AccentBlueDark,
    onPrimary = Color(0xFF001C3A),
    primaryContainer = Color(0xFF0D2E57),
    onPrimaryContainer = Color(0xFFD0E6FF),
    secondary = AppColors.ActiveGreen,
    background = AppColors.DarkBg,
    onBackground = AppColors.DarkTextPrimary,
    surface = AppColors.DarkCard,
    onSurface = AppColors.DarkTextPrimary,
    surfaceVariant = AppColors.DarkCardMuted,
    onSurfaceVariant = AppColors.DarkTextSecondary,
    outlineVariant = AppColors.DarkDivider,
    error = AppColors.ErrorRed
)

@Composable
fun TProxyMetaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        content = content
    )
}
