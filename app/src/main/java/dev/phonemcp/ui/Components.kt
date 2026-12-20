package dev.phonemcp.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Horizontal page padding. */
val Gutter = 20.dp

/** Outer margin of the list cards. */
private val CardMargin = 14.dp

/** The springy shape change of Material 3 Expressive: corners tighten while pressed and bounce back. */
@Composable
fun pressShape(source: MutableInteractionSource, rest: Dp, pressed: Dp = 12.dp): Shape {
    val down by source.collectIsPressedAsState()
    val r by animateDpAsState(if (down) pressed else rest, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow), label = "shape")
    return RoundedCornerShape(r)
}

@Composable
fun Ic(@DrawableRes id: Int, tint: Color = Palette.Ink, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    Icon(painterResource(id), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

/** Space between groups. Rows are separate cards now, so there is no drawn line. */
@Composable
fun Rule(modifier: Modifier = Modifier) = Spacer(modifier.fillMaxWidth().height(4.dp))

/** A section heading in the accent colour. */
@Composable
fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Gutter + 4.dp, end = Gutter, top = 24.dp, bottom = 8.dp))
}

/** One rounded card in a list. */
@Composable
private fun Card(onClick: (() -> Unit)?, enabled: Boolean, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shape = if (onClick != null) pressShape(source, 24.dp, 14.dp) else RoundedCornerShape(24.dp)
    Row(
        Modifier.padding(horizontal = CardMargin, vertical = 2.dp).fillMaxWidth().heightIn(min = 64.dp).clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(source, null, enabled = enabled, onClick = onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** A list row: title, optional detail, and something on the right (a value, a chevron, a switch). */
@Composable
fun ListRow(
    title: String, detail: String? = null, onClick: (() -> Unit)? = null, enabled: Boolean = true,
    titleColor: Color = Palette.Ink, trailing: @Composable RowScope.() -> Unit = {},
) {
    Card(onClick, enabled) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) titleColor else Palette.Ink3)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Palette.Ink2 else Palette.Ink3)
        }
        Spacer(Modifier.width(16.dp))
        trailing()
    }
}

@Composable
fun PlainSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
}

@Composable
fun PlainSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int = 0,
                enabled: Boolean = true, onDone: () -> Unit = {}) {
    Slider(
        value = value, onValueChange = onChange, valueRange = range, steps = steps, enabled = enabled, onValueChangeFinished = onDone,
        modifier = Modifier.padding(horizontal = Gutter),
    )
}

@Composable
fun RadioRow(title: String, detail: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shape = pressShape(source, 24.dp, 14.dp)
    Row(
        Modifier.padding(horizontal = CardMargin, vertical = 2.dp).fillMaxWidth().clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .clickable(source, null, enabled = enabled, onClick = onClick).padding(start = 6.dp, end = 18.dp, top = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected, onClick, enabled = enabled)
        Column(Modifier.weight(1f).padding(top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled || selected) Palette.Ink else Palette.Ink3)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        }
    }
}

/** A text-only action, for secondary things like Copy or Show. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, color: Color = Palette.Orange, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) color else Palette.Ink3,
        modifier = Modifier.clip(pressShape(source, 20.dp, 8.dp)).clickable(source, null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp))
}

/** The one strong button on a screen: a pill that squeezes when pressed. */
@Composable
fun SolidButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Palette.Orange) {
    val source = remember { MutableInteractionSource() }
    val content = contentColorFor(color).takeIf { it != Color.Unspecified } ?: MaterialTheme.colorScheme.onPrimary
    Box(
        modifier.height(56.dp).clip(pressShape(source, 28.dp)).background(color).clickable(source, null, onClick = onClick).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = content) }
}

@Composable
fun OutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Palette.Ink) {
    val source = remember { MutableInteractionSource() }
    val shape = pressShape(source, 28.dp)
    Box(
        modifier.height(56.dp).clip(shape).border(1.5.dp, MaterialTheme.colorScheme.outline, shape)
            .clickable(source, null, onClick = onClick).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = color) }
}

@Composable
fun Dot(color: Color, size: Dp = 8.dp) = Box(Modifier.size(size).clip(CircleShape).background(color))

/** A row of text actions, aligned with the page text. */
@Composable
fun ActionRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.padding(horizontal = Gutter - 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), content = content)

/** A connected button group: the chosen one is a filled pill, its neighbours keep tighter inner corners. */
@Composable
fun Segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit, enabled: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            val outer = 20.dp; val inner = 6.dp
            val r by animateDpAsState(if (on) outer else inner, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow), label = "seg")
            val shape = when {
                on -> RoundedCornerShape(r)
                i == 0 -> RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = r, bottomEnd = r)
                i == options.lastIndex -> RoundedCornerShape(topStart = r, bottomStart = r, topEnd = outer, bottomEnd = outer)
                else -> RoundedCornerShape(r)
            }
            Box(
                Modifier.height(40.dp).clip(shape)
                    .background(if (on) (if (enabled) cs.primary else cs.outline) else cs.surfaceContainerHighest)
                    .clickable(enabled = enabled) { onPick(i) }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) cs.onPrimary else cs.onSurface)
            }
        }
    }
}

/** A title and detail over a full-width control, for rows whose control is too wide to sit beside the text. */
@Composable
fun StackedRow(title: String, detail: String? = null, control: @Composable () -> Unit) {
    Column(
        Modifier.padding(horizontal = CardMargin, vertical = 2.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        Spacer(Modifier.height(8.dp))
        control()
    }
}
