package dev.phonemcp.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dark Material 3 Expressive: colours from the wallpaper (dynamic colour), bold type, big soft shapes
 * and springy motion. The names below are roles, kept from the earlier light look so every screen
 * picks up the new colours: Ink is the main text, Fill a raised surface, Orange the accent that means
 * "Claude is in control" (now the wallpaper's primary colour).
 */
object Palette {
    val Bg: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface
    val Surface: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer
    val Fill: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHighest
    val Line: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant
    val Ink: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface
    val Ink2: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val Ink3: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outline
    val Orange: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    val Red: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.error
    val Green = Color(0xFF8DD99A)
    val Amber = Color(0xFFFFC56B)
}

/** Used when the phone gives no wallpaper colours. */
private val fallback = darkColorScheme(
    primary = Color(0xFFD0BCFF), onPrimary = Color(0xFF381E72), primaryContainer = Color(0xFF4F378B), onPrimaryContainer = Color(0xFFEADDFF),
    secondaryContainer = Color(0xFF4A4458), onSecondaryContainer = Color(0xFFE8DEF8),
    tertiary = Color(0xFFEFB8C8), tertiaryContainer = Color(0xFF633B48), onTertiaryContainer = Color(0xFFFFD8E4),
    surface = Color(0xFF141218), onSurface = Color(0xFFE6E0E9), onSurfaceVariant = Color(0xFFCAC4D0),
    surfaceContainerLowest = Color(0xFF0F0D13), surfaceContainerLow = Color(0xFF1D1B20), surfaceContainer = Color(0xFF211F26),
    surfaceContainerHigh = Color(0xFF2B2930), surfaceContainerHighest = Color(0xFF36343B),
    outline = Color(0xFF938F99), outlineVariant = Color(0xFF49454F), error = Color(0xFFFFB4AB),
)

private fun sans(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = (size * 1.4f).toInt(), spacing: Float = 0f) =
    TextStyle(fontFamily = FontFamily.Default, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)

private val type = Typography(
    displaySmall = sans(36, FontWeight.ExtraBold, 42, -0.5f),
    headlineLarge = sans(34, FontWeight.ExtraBold, 40, -0.5f),
    headlineMedium = sans(28, FontWeight.ExtraBold, 34, -0.25f),
    headlineSmall = sans(24, FontWeight.Bold, 30),
    titleLarge = sans(21, FontWeight.Bold, 27),
    titleMedium = sans(16, FontWeight.SemiBold, 22),
    titleSmall = sans(14, FontWeight.Bold, 20, 0.2f),
    bodyLarge = sans(16, line = 22),
    bodyMedium = sans(14, line = 20),
    bodySmall = sans(13, line = 18),
    labelLarge = sans(15, FontWeight.Bold, 20),
    labelMedium = sans(13, FontWeight.SemiBold, 18),
    labelSmall = sans(12, FontWeight.SemiBold, 16),
)

/** Monospace for URLs, timestamps and logs. */
val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** The wallpaper's dark colours (Android 12+), or the fallback. */
@Composable
fun phoneMcpColors(): ColorScheme {
    val ctx = LocalContext.current
    return remember(ctx) { runCatching { dynamicDarkColorScheme(ctx) }.getOrDefault(fallback) }
}

@Composable
fun PhoneMcpTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = phoneMcpColors(), typography = type, shapes = shapes, content = content)
}
