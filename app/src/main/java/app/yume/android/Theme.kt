package app.yume.android

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val LightFallback = lightColorScheme(primary = Color(0xFF7A4FD6))
private val DarkFallback = darkColorScheme(primary = Color(0xFFA87AFF))

private fun parseHex(hex: String): Color? = try {
    Color(android.graphics.Color.parseColor("#" + hex.trim().trimStart('#')))
} catch (e: IllegalArgumentException) {
    null
}

/** Подкрашивает схему выбранным акцентным цветом. */
private fun ColorScheme.withAccent(requested: Color, dark: Boolean): ColorScheme {
    fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
    }
    var accent = requested
    val ink = if (dark) Color.White else Color.Black
    for (step in 1..20) {
        if (minOf(contrast(accent, background), contrast(accent, surface)) >= 4.5f) break
        accent = lerp(requested, ink, step / 20f)
    }
    val container = if (dark) lerp(accent, Color.Black, 0.55f) else lerp(accent, Color.White, 0.78f)
    val onContainer = if (dark) lerp(accent, Color.White, 0.8f) else lerp(accent, Color.Black, 0.7f)
    return copy(
        primary = accent,
        onPrimary = if (contrast(accent, Color.Black) >= contrast(accent, Color.White)) Color.Black else Color.White,
        primaryContainer = container,
        onPrimaryContainer = onContainer,
        secondaryContainer = container,
        onSecondaryContainer = onContainer,
        surfaceTint = accent,
    )
}

/** Крупные скругления в духе One UI. */
val OneUiShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

private val Base = Typography()

/** Заголовки покрупнее и пожирнее, как в One UI. */
private val OneUiTypography = Typography(
    headlineLarge = Base.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
)

/** Material You: цвета из обоев на Android 12+, либо выбранный акцентный цвет. */
@Composable
fun YumeTheme(dark: Boolean, accent: String = "dynamic", content: @Composable () -> Unit) {
    val context = LocalContext.current
    val base = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkFallback
        else -> LightFallback
    }
    val custom = if (accent == "dynamic") null else parseHex(accent)
    val palette = base.copy(
        background = if (dark) Color(0xFF08090B) else Color(0xFFF2F3F6),
        surface = if (dark) Color(0xFF191A1E) else Color.White,
        surfaceContainer = if (dark) Color(0xFF1E2024) else Color.White,
        surfaceContainerHigh = if (dark) Color(0xFF282A30) else Color(0xFFE7E9EE),
        onBackground = if (dark) Color(0xFFF7F8FA) else Color(0xFF16181B),
        onSurface = if (dark) Color(0xFFF7F8FA) else Color(0xFF16181B),
        onSurfaceVariant = if (dark) Color(0xFFB7BAC4) else Color(0xFF585D68),
    )
    MaterialTheme(
        colorScheme = palette.withAccent(custom ?: base.primary, dark),
        shapes = OneUiShapes,
        typography = OneUiTypography,
        content = content,
    )
}
