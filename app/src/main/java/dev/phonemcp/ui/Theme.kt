package dev.phonemcp.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A plain, light look: paper-white background, black text, hairline rules, the phone's own font.
 * Orange is reserved for one meaning, "Claude is in control", the same as the frame around the screen.
 */
object Palette {
    val Bg = Color(0xFFF7F6F3)
    val Surface = Color(0xFFFFFFFF)
    val Fill = Color(0xFFEDEBE6)
    val Line = Color(0xFFE2DFD9)
    val Ink = Color(0xFF161514)
    val Ink2 = Color(0xFF68645E)
    val Ink3 = Color(0xFF9B978F)
    val Orange = Color(0xFFE8590C)
    val Red = Color(0xFFC62828)
    val Green = Color(0xFF2E7D32)
    val Amber = Color(0xFFB26A00)
}

private val colors = lightColorScheme(
    primary = Palette.Ink,
    onPrimary = Color.White,
    secondary = Palette.Ink2,
    background = Palette.Bg,
    onBackground = Palette.Ink,
    surface = Palette.Bg,
    onSurface = Palette.Ink,
    surfaceVariant = Palette.Fill,
    onSurfaceVariant = Palette.Ink2,
    surfaceContainerLowest = Palette.Surface,
    surfaceContainerLow = Palette.Bg,
    surfaceContainer = Palette.Bg,
    surfaceContainerHigh = Palette.Fill,
    surfaceContainerHighest = Palette.Fill,
    outline = Palette.Ink3,
    outlineVariant = Palette.Line,
    error = Palette.Red,
)

private fun sans(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = (size * 1.4f).toInt()) =
    TextStyle(fontFamily = FontFamily.Default, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)

private val type = Typography(
    headlineLarge = sans(30, FontWeight.Medium, 36),
    headlineMedium = sans(26, FontWeight.Medium, 32),
    headlineSmall = sans(22, FontWeight.Medium, 28),
    titleLarge = sans(20, FontWeight.Medium, 26),
    titleMedium = sans(16, FontWeight.Medium, 22),
    titleSmall = sans(14, FontWeight.Medium, 20),
    bodyLarge = sans(16, line = 22),
    bodyMedium = sans(14, line = 20),
    bodySmall = sans(13, line = 18),
    labelLarge = sans(15, FontWeight.Medium, 20),
    labelMedium = sans(13, FontWeight.Medium, 18),
    labelSmall = sans(12, FontWeight.Medium, 16),
)

/** Monospace for URLs, timestamps and logs. */
val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp),
)

@Composable
fun PhoneMcpTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)
}
