package dev.phonemcp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.phonemcp.R

/**
 * Phone MCP's own look: warm charcoal with an orange accent (the same orange as the border shown
 * while Claude acts). Dark only, on purpose: it's a control panel, and the glow reads best on dark.
 */
object Palette {
    val Bg = Color(0xFF0B0B0D)
    val Surface = Color(0xFF151518)
    val SurfaceHigh = Color(0xFF1E1E23)
    val SurfaceHigher = Color(0xFF28282E)
    val Line = Color(0x14FFFFFF)
    val LineStrong = Color(0x26FFFFFF)
    val Text = Color(0xFFF5F1EA)
    val TextMuted = Color(0xFF9C978F)
    val TextFaint = Color(0xFF6B6761)
    val Orange = Color(0xFFFF7A2F)
    val OrangeBright = Color(0xFFFFA25C)
    val OrangeDeep = Color(0xFFE8551A)
    val OrangeSoft = Color(0x24FF7A2F)
    val Green = Color(0xFF3DDC97)
    val Amber = Color(0xFFFFC24B)
    val Red = Color(0xFFFF5A5F)
    val RedSoft = Color(0x24FF5A5F)
}

val Grotesk = FontFamily(
    Font(R.font.space_grotesk_medium, FontWeight.Medium),
    Font(R.font.space_grotesk_bold, FontWeight.Bold),
)
val InterFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)
val Mono = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
)

private val colors = darkColorScheme(
    primary = Palette.Orange,
    onPrimary = Color(0xFF1A0D05),
    primaryContainer = Palette.OrangeSoft,
    onPrimaryContainer = Palette.OrangeBright,
    secondary = Palette.OrangeBright,
    onSecondary = Color(0xFF1A0D05),
    secondaryContainer = Palette.SurfaceHigher,
    onSecondaryContainer = Palette.Text,
    tertiary = Palette.Green,
    background = Palette.Bg,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.SurfaceHigh,
    onSurfaceVariant = Palette.TextMuted,
    surfaceContainerLowest = Palette.Bg,
    surfaceContainerLow = Palette.Surface,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Palette.SurfaceHigher,
    outline = Palette.LineStrong,
    outlineVariant = Palette.Line,
    error = Palette.Red,
    onError = Color.White,
    errorContainer = Palette.RedSoft,
    onErrorContainer = Palette.Red,
)

private fun inter(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = (size * 1.45f).toInt(), spacing: Float = 0f) =
    TextStyle(fontFamily = InterFamily, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)

private fun grotesk(size: Int, weight: FontWeight = FontWeight.Bold, line: Int = (size * 1.2f).toInt(), spacing: Float = -0.5f) =
    TextStyle(fontFamily = Grotesk, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)

private val type = Typography(
    displayLarge = grotesk(48, spacing = -1.5f),
    displayMedium = grotesk(40, spacing = -1.2f),
    displaySmall = grotesk(32, spacing = -1f),
    headlineLarge = grotesk(28),
    headlineMedium = grotesk(24),
    headlineSmall = grotesk(20, spacing = -0.3f),
    titleLarge = grotesk(20, FontWeight.Medium, spacing = -0.3f),
    titleMedium = inter(16, FontWeight.SemiBold, 22),
    titleSmall = inter(14, FontWeight.SemiBold, 20),
    bodyLarge = inter(16),
    bodyMedium = inter(14),
    bodySmall = inter(12, line = 17),
    labelLarge = inter(14, FontWeight.SemiBold, 20, 0.1f),
    labelMedium = inter(12, FontWeight.Medium, 16, 0.3f),
    labelSmall = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.8.sp),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun PhoneMcpTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)
}
