package dev.phonemcp.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Horizontal page padding. */
val Gutter = 20.dp

@Composable
fun Ic(@DrawableRes id: Int, tint: Color = Palette.Ink, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    Icon(painterResource(id), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

@Composable
fun Rule(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = 1.dp, color = Palette.Line)

/** A section heading: plain words, a little smaller and greyer than the rows under it. */
@Composable
fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = Palette.Ink2,
        modifier = Modifier.padding(start = Gutter, end = Gutter, top = 28.dp, bottom = 4.dp))
}

/** A list row: title, optional detail, and something on the right (a value, a chevron, a switch). */
@Composable
fun ListRow(
    title: String, detail: String? = null, onClick: (() -> Unit)? = null, enabled: Boolean = true,
    titleColor: Color = Palette.Ink, trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .padding(horizontal = Gutter, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) titleColor else Palette.Ink3)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Palette.Ink2 else Palette.Ink3)
        }
        Spacer(Modifier.width(16.dp))
        trailing()
    }
}

@Composable
fun PlainSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Switch(
        checked = checked, onCheckedChange = onChange, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = Palette.Ink, checkedBorderColor = Palette.Ink,
            uncheckedThumbColor = Palette.Ink3, uncheckedTrackColor = Palette.Fill, uncheckedBorderColor = Palette.Ink3,
        ),
    )
}

@Composable
fun PlainSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int = 0,
                enabled: Boolean = true, onDone: () -> Unit = {}) {
    Slider(
        value = value, onValueChange = onChange, valueRange = range, steps = steps, enabled = enabled, onValueChangeFinished = onDone,
        modifier = Modifier.padding(horizontal = Gutter),
        colors = SliderDefaults.colors(
            thumbColor = Palette.Ink, activeTrackColor = Palette.Ink, inactiveTrackColor = Palette.Line,
            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
        ),
    )
}

@Composable
fun RadioRow(title: String, detail: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(start = 8.dp, end = Gutter, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected, onClick, enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = Palette.Ink, unselectedColor = Palette.Ink3,
                disabledSelectedColor = Palette.Ink2, disabledUnselectedColor = Palette.Line))
        Column(Modifier.weight(1f).padding(top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled || selected) Palette.Ink else Palette.Ink3)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        }
    }
}

/** A text-only action, for secondary things like Copy or Show. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, color: Color = Palette.Ink, enabled: Boolean = true) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) color else Palette.Ink3,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp))
}

/** The one strong button on a screen. */
@Composable
fun SolidButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Palette.Ink) {
    Box(
        modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).background(color).clickable(onClick = onClick).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = Color.White) }
}

@Composable
fun OutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Palette.Ink) {
    Box(
        modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Palette.Line, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = color) }
}

@Composable
fun Dot(color: Color, size: Dp = 8.dp) = Box(Modifier.size(size).clip(CircleShape).background(color))

/** A row of text actions, aligned with the page text. */
@Composable
fun ActionRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.padding(horizontal = Gutter - 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** A few choices as one bordered control; the chosen one is filled black. */
@Composable
fun Segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit, enabled: Boolean = true) {
    val shape = RoundedCornerShape(6.dp)
    Row(Modifier.clip(shape).border(1.dp, Palette.Line, shape)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.background(if (on) (if (enabled) Palette.Ink else Palette.Ink3) else Color.Transparent)
                    .clickable(enabled = enabled) { onPick(i) }.padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) Color.White else Palette.Ink2)
            }
        }
    }
}

/** A title and detail over a full-width control, for rows whose control is too wide to sit beside the text. */
@Composable
fun StackedRow(title: String, detail: String? = null, control: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        Spacer(Modifier.height(8.dp))
        control()
    }
}
