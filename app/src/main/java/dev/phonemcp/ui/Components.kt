package dev.phonemcp.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.phonemcp.R

// ---------- Building blocks ----------

@Composable
fun Panel(modifier: Modifier = Modifier, accent: Boolean = false, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.fillMaxWidth().clip(shape)
            .background(Palette.Surface)
            .border(1.dp, if (accent) Palette.Orange.copy(alpha = 0.55f) else Palette.Line, shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint,
        modifier = modifier.padding(start = 6.dp, top = 10.dp, bottom = 2.dp))
}

@Composable
fun Ic(@DrawableRes id: Int, tint: Color = Palette.Text, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    Icon(painterResource(id), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

@Composable
fun IconBadge(@DrawableRes id: Int, tint: Color = Palette.Orange, bg: Color = Palette.OrangeSoft, size: Dp = 38.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(bg), contentAlignment = Alignment.Center) {
        Ic(id, tint, size = size * 0.52f)
    }
}

@Composable
fun StatusDot(color: Color, pulsing: Boolean = false, size: Dp = 8.dp) {
    val t = rememberInfiniteTransition(label = "dot")
    val a by t.animateFloat(1f, if (pulsing) 0.3f else 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    Box(Modifier.size(size).clip(CircleShape).background(color.copy(alpha = a)))
}

@Composable
fun PillButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null,
    primary: Boolean = false, danger: Boolean = false, enabled: Boolean = true,
) {
    val bg = when { !enabled -> Palette.SurfaceHigh; primary -> Palette.Orange; danger -> Palette.RedSoft; else -> Palette.SurfaceHigher }
    val fg = when { !enabled -> Palette.TextFaint; primary -> Color(0xFF1A0D05); danger -> Palette.Red; else -> Palette.Text }
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.96f else 1f, label = "press")
    Row(
        modifier.scale(s).height(46.dp).clip(RoundedCornerShape(23.dp)).background(bg)
            .clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { Ic(icon, fg, 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/** A row in a settings panel: icon, title, subtitle, and something on the right. */
@Composable
fun SettingRow(
    @DrawableRes icon: Int, title: String, subtitle: String? = null, onClick: (() -> Unit)? = null,
    enabled: Boolean = true, titleColor: Color = Palette.Text, trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(icon, tint = if (enabled) Palette.OrangeBright else Palette.TextFaint, bg = if (enabled) Palette.OrangeSoft else Palette.SurfaceHigh)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) titleColor else Palette.TextFaint)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted)
        }
        trailing()
    }
}

@Composable
fun McpSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Switch(
        checked = checked, onCheckedChange = onChange, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = Palette.Orange, checkedBorderColor = Palette.Orange,
            uncheckedThumbColor = Palette.TextMuted, uncheckedTrackColor = Palette.SurfaceHigher, uncheckedBorderColor = Palette.LineStrong,
        ),
    )
}

@Composable
fun McpSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int = 0,
              enabled: Boolean = true, onDone: () -> Unit = {}) {
    Slider(
        value = value, onValueChange = onChange, valueRange = range, steps = steps, enabled = enabled, onValueChangeFinished = onDone,
        colors = SliderDefaults.colors(
            thumbColor = Palette.OrangeBright, activeTrackColor = Palette.Orange, inactiveTrackColor = Palette.SurfaceHigher,
            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
        ),
    )
}

/** Pill-shaped segmented control with an icon per option. */
@Composable
fun <T> Segmented(options: List<Triple<String, Int, T>>, selected: T, enabled: Boolean, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.Bg)
            .border(1.dp, Palette.Line, RoundedCornerShape(18.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (label, icon, value) ->
            val on = value == selected
            val bg by animateColorAsState(if (on) Palette.SurfaceHigher else Color.Transparent, label = "seg")
            Row(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(14.dp)).background(bg)
                    .clickable(enabled = enabled) { onSelect(value) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
            ) {
                Ic(icon, if (on) Palette.Orange else Palette.TextMuted, 18.dp)
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) Palette.Text else Palette.TextMuted,
                    maxLines = 1)
            }
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Palette.Text) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp)).background(Palette.Surface).border(1.dp, Palette.Line, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.headlineSmall, color = valueColor, maxLines = 1)
    }
}

// ---------- The power orb ----------

enum class OrbState { OFF, STARTING, LIVE, PAUSED, ERROR }

/**
 * The big start/stop control. Off: a quiet ring. Starting: a spinning arc. Live: a slowly turning
 * orange ring with a breathing glow. Paused: a still amber ring. Error: red.
 */
@Composable
fun PowerOrb(state: OrbState, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 236.dp) {
    val t = rememberInfiniteTransition(label = "orb")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(if (state == OrbState.STARTING) 1100 else 7000, easing = LinearEasing)), label = "spin")
    val breathe by t.animateFloat(0.85f, 1f, infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    val ringColor = when (state) {
        OrbState.PAUSED -> Palette.Amber
        OrbState.ERROR -> Palette.Red
        else -> Palette.Orange
    }
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.95f else 1f, label = "press")

    Box(
        modifier.size(size).scale(press).clip(CircleShape)
            .clickable(interactionSource = src, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size)) {
            val stroke = 9.dp.toPx()
            val ringR = this.size.minDimension / 2 - 26.dp.toPx()
            // Glow behind the ring.
            if (state == OrbState.LIVE || state == OrbState.PAUSED || state == OrbState.ERROR) {
                val g = if (state == OrbState.LIVE) breathe else 0.7f
                drawCircle(
                    Brush.radialGradient(
                        0f to ringColor.copy(alpha = 0.32f * g), 0.62f to ringColor.copy(alpha = 0.14f * g), 1f to Color.Transparent,
                        center = center, radius = this.size.minDimension / 2,
                    ),
                    radius = this.size.minDimension / 2,
                )
            }
            // Track.
            drawCircle(Palette.SurfaceHigher, radius = ringR, style = Stroke(stroke))
            when (state) {
                OrbState.LIVE -> rotate(spin) {
                    drawCircle(
                        Brush.sweepGradient(listOf(Palette.OrangeDeep, Palette.Orange, Palette.OrangeBright, Color(0xFFFFD6A8), Palette.OrangeBright, Palette.Orange, Palette.OrangeDeep), center),
                        radius = ringR, style = Stroke(stroke),
                    )
                }
                OrbState.STARTING -> rotate(spin) {
                    drawArc(
                        Brush.sweepGradient(listOf(Color.Transparent, Palette.Orange, Palette.OrangeBright), center),
                        startAngle = 0f, sweepAngle = 300f, useCenter = false,
                        topLeft = Offset(center.x - ringR, center.y - ringR), size = androidx.compose.ui.geometry.Size(ringR * 2, ringR * 2),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                OrbState.PAUSED, OrbState.ERROR -> drawCircle(ringColor, radius = ringR, style = Stroke(stroke))
                OrbState.OFF -> Unit
            }
            // Inner disc.
            val discR = ringR - stroke / 2 - 12.dp.toPx()
            drawCircle(Brush.radialGradient(listOf(Palette.SurfaceHigh, Palette.Surface), center = Offset(center.x, center.y - discR * 0.4f), radius = discR * 1.4f), radius = discR)
            drawCircle(Palette.Line, radius = discR, style = Stroke(1.dp.toPx()))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val (icon, title, hint) = when (state) {
                OrbState.OFF -> Triple(R.drawable.ic_power_settings_new, "Start", "Tap to go live")
                OrbState.STARTING -> Triple(R.drawable.ic_bolt, "Connecting", "Tap to cancel")
                OrbState.LIVE -> Triple(R.drawable.ic_stop, "Live", "Tap to stop")
                OrbState.PAUSED -> Triple(R.drawable.ic_pause, "Paused", "Tap to stop")
                OrbState.ERROR -> Triple(R.drawable.ic_error, "Error", "Tap to retry")
            }
            Ic(icon, if (state == OrbState.OFF) Palette.TextMuted else ringColor, 26.dp)
            Spacer(Modifier.height(6.dp))
            Text(title, style = MaterialTheme.typography.headlineLarge, color = Palette.Text)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted, textAlign = TextAlign.Center)
        }
    }
}
