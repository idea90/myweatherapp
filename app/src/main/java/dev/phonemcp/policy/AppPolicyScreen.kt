package dev.phonemcp.policy

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phonemcp.R
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.McpSwitch
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.Panel
import dev.phonemcp.ui.SectionLabel
import dev.phonemcp.ui.SettingRow

private fun AppMode.color() = when (this) {
    AppMode.ALLOW -> Palette.Green
    AppMode.ASK -> Palette.Amber
    AppMode.BLOCK -> Palette.Red
}

/** Three-way Allow / Ask / Block switch, coloured by meaning. */
@Composable
private fun ModeSwitch(current: AppMode, onPick: (AppMode) -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(Palette.Bg).border(1.dp, Palette.Line, RoundedCornerShape(14.dp)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (m in AppMode.entries) {
            val on = m == current
            val bg by animateColorAsState(if (on) m.color().copy(alpha = 0.18f) else Color.Transparent, label = "mode")
            Box(
                Modifier.clip(RoundedCornerShape(11.dp)).background(bg).clickable { onPick(m) }.padding(horizontal = 11.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(m.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium,
                    color = if (on) m.color() else Palette.TextFaint)
            }
        }
    }
}

@Composable
fun AppPolicyScreen(
    policy: AppPolicy,
    apps: List<Pair<String, String>>,
    alwaysBlocked: (String) -> Boolean,
    onBack: () -> Unit,
) {
    val modes = remember(policy) { mutableStateMapOf<String, AppMode>().apply { putAll(policy.overrides()) } }
    var defaultMode by remember(policy) { mutableStateOf(policy.defaultMode) }
    var typing by remember(policy) { mutableStateOf(policy.askBeforeTyping) }
    var closing by remember(policy) { mutableStateOf(policy.askBeforeClosingApps) }
    var notifs by remember(policy) { mutableStateOf(policy.askBeforeOpeningNotifications) }
    var query by remember { mutableStateOf("") }

    val filtered = remember(apps, query) {
        val q = query.trim()
        if (q.isEmpty()) apps
        else apps.filter { it.first.contains(q, ignoreCase = true) || it.second.contains(q, ignoreCase = true) }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Palette.Surface).clickable(onClick = onBack),
                    contentAlignment = Alignment.Center) { Ic(R.drawable.ic_arrow_back, Palette.Text) }
                Spacer(Modifier.width(14.dp))
                Text("App access", style = MaterialTheme.typography.headlineMedium, color = Palette.Text)
            }
        }
        item {
            Text("Ask means the phone asks you the first time Claude uses that app after each Start. " +
                "Banking, password, authenticator and root apps, and Phone MCP itself, are always blocked.",
                style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted, modifier = Modifier.padding(horizontal = 4.dp))
        }
        item {
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Other apps", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                        Text("Apps you haven't set below", style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted)
                    }
                    ModeSwitch(defaultMode) { defaultMode = it; policy.defaultMode = it }
                }
            }
        }
        item { SectionLabel("Ask me before Claude") }
        item {
            Panel {
                SettingRow(R.drawable.ic_keyboard, "Types text") { McpSwitch(typing, { typing = it; policy.askBeforeTyping = it }) }
                SettingRow(R.drawable.ic_close, "Closes an app") { McpSwitch(closing, { closing = it; policy.askBeforeClosingApps = it }) }
                SettingRow(R.drawable.ic_notifications, "Opens a notification") {
                    McpSwitch(notifs, { notifs = it; policy.askBeforeOpeningNotifications = it })
                }
            }
        }
        item { SectionLabel("Apps") }
        item {
            Row(
                Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(25.dp)).background(Palette.Surface)
                    .border(1.dp, Palette.Line, RoundedCornerShape(25.dp)).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ic(R.drawable.ic_search, Palette.TextMuted)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search apps", style = MaterialTheme.typography.bodyLarge, color = Palette.TextFaint)
                    BasicTextField(query, { query = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Text),
                        cursorBrush = SolidColor(Palette.Orange), modifier = Modifier.fillMaxWidth())
                }
                if (query.isNotEmpty()) Box(Modifier.size(32.dp).clip(CircleShape).clickable { query = "" }, contentAlignment = Alignment.Center) {
                    Ic(R.drawable.ic_close, Palette.TextMuted, 18.dp)
                }
            }
        }
        items(filtered, key = { it.second }) { (label, pkg) ->
            val blocked = alwaysBlocked(pkg)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.Surface)
                    .border(1.dp, Palette.Line, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Palette.SurfaceHigher), contentAlignment = Alignment.Center) {
                    Text(label.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = Palette.OrangeBright)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(label, style = MaterialTheme.typography.titleSmall, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(pkg, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (blocked) {
                    Row(
                        Modifier.clip(RoundedCornerShape(12.dp)).background(Palette.RedSoft).padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Ic(R.drawable.ic_shield_lock, Palette.Red, 14.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("Always blocked", style = MaterialTheme.typography.labelMedium, color = Palette.Red)
                    }
                } else {
                    ModeSwitch(modes[pkg] ?: defaultMode) { modes[pkg] = it; policy.setMode(pkg, it) }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
