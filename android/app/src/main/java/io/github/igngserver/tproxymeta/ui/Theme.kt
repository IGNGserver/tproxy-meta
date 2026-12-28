package io.github.igngserver.tproxymeta.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class Appearance(
    val mode: String = "system",
    val dynamic: Boolean = false,
    val chart: Boolean = true,
    val shortcuts: List<String> = listOf("speed", "add", "apps")
)

object Motion {
    const val fast = 140
    const val normal = 210
    const val expand = 280
}

val pagePadding = 20.dp

object AppColors {
    private val isDark @Composable get() = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val ActiveGreen @Composable get() = if (isDark) Color(0xFF65D8A5) else Color(0xFF096044)
    val SleepAmber @Composable get() = if (isDark) Color(0xFFFFCA77) else Color(0xFF804800)
    val ErrorRed @Composable get() = MaterialTheme.colorScheme.error
}

private val light = lightColorScheme(
    primary = Color(0xFF4657CE), onPrimary = Color.White,
    primaryContainer = Color(0xFFE6E9FF), onPrimaryContainer = Color(0xFF243582),
    secondary = Color(0xFF495898), secondaryContainer = Color(0xFFDFE4FF),
    onSecondaryContainer = Color(0xFF253576),
    background = Color(0xFFF5F6FA), onBackground = Color(0xFF191B24),
    surface = Color.White, onSurface = Color(0xFF191B24), surfaceContainer = Color(0xFFF0F1F8),
    surfaceVariant = Color(0xFFE9ECF5), onSurfaceVariant = Color(0xFF53596B),
    outlineVariant = Color(0xFFDDE0EA), error = Color(0xFFB32C41)
)
private val dark = darkColorScheme(
    primary = Color(0xFFBCC4FF), onPrimary = Color(0xFF14257A),
    primaryContainer = Color(0xFF303B76), onPrimaryContainer = Color(0xFFE1E5FF),
    secondary = Color(0xFFC1CAFF), secondaryContainer = Color(0xFF38436C),
    onSecondaryContainer = Color(0xFFE2E6FF),
    background = Color(0xFF101116), onBackground = Color(0xFFF0F1F7),
    surface = Color(0xFF1A1C24), onSurface = Color(0xFFF0F1F7), surfaceContainer = Color(0xFF20222C),
    surfaceVariant = Color(0xFF2A2D3B), onSurfaceVariant = Color(0xFFBCC1D1),
    outlineVariant = Color(0xFF373B48), error = Color(0xFFFF8993)
)

private val type = Typography(
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 23.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
)
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun TProxyMetaTheme(appearance: Appearance = Appearance(), content: @Composable () -> Unit) {
    val night = when (appearance.mode) {
        "light" -> false
        "dark", "oled" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val palette = if (appearance.dynamic && Build.VERSION.SDK_INT >= 31) {
        if (night) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (night) dark else light
    MaterialTheme(
        colorScheme = if (appearance.mode == "oled") palette.copy(background = Color.Black) else palette,
        typography = type, shapes = shapes, content = content
    )
}
