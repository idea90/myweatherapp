package dev.phonemcp.policy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import dev.phonemcp.ui.Gutter
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.ListRow
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PlainSwitch
import dev.phonemcp.ui.Rule
import dev.phonemcp.ui.SectionHeader

/** Allow / Ask / Block as one bordered control; the chosen one is filled black. */
@Composable
private fun ModeSwitch(current: AppMode, onPick: (AppMode) -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Row(Modifier.clip(shape).border(1.dp, Palette.Line, shape)) {
        for (m in AppMode.entries) {
            val on = m == current
            Box(
                Modifier.background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent).clickable { onPick(m) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(m.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else Palette.Ink2)
            }
        }
    }
}

@Composable
private fun AccessRow(title: String, detail: String, value: Access, onPick: (Access) -> Unit) {
    dev.phonemcp.ui.StackedRow(title, detail) {
        dev.phonemcp.ui.Segmented(listOf("Off", "Ask", "Allow"), value.ordinal, { onPick(Access.entries[it]) })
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
    var notifActions by remember(policy) { mutableStateOf(policy.askBeforeNotificationActions) }
    var clipboard by remember(policy) { mutableStateOf(policy.clipboardRead) }
    var files by remember(policy) { mutableStateOf(policy.files) }
    var shell by remember(policy) { mutableStateOf(policy.shell) }
    var logcat by remember(policy) { mutableStateOf(policy.logcat) }
    var settingsAccess by remember(policy) { mutableStateOf(policy.settingsChange) }
    var query by remember { mutableStateOf("") }

    val filtered = remember(apps, query) {
        val q = query.trim()
        if (q.isEmpty()) apps
        else apps.filter { it.first.contains(q, ignoreCase = true) || it.second.contains(q, ignoreCase = true) }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(start = 8.dp, end = Gutter, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                    Ic(R.drawable.ic_arrow_back, Palette.Ink, 24.dp)
                }
                Spacer(Modifier.width(4.dp))
                Text("App access", style = MaterialTheme.typography.headlineMedium, color = Palette.Ink)
            }
            Text("Ask means the phone asks you the first time Claude uses that app after each start. " +
                "Banking, password, authenticator and root apps, Settings and Phone MCP itself are always blocked.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2,
                modifier = Modifier.padding(start = Gutter, end = Gutter, top = 8.dp, bottom = 8.dp))
            ListRow("Apps not set below") { ModeSwitch(defaultMode) { defaultMode = it; policy.defaultMode = it } }
            Rule(Modifier.padding(top = 8.dp))
            SectionHeader("Ask me before Claude")
            ListRow("Types text") { PlainSwitch(typing, { typing = it; policy.askBeforeTyping = it }) }
            ListRow("Closes an app") { PlainSwitch(closing, { closing = it; policy.askBeforeClosingApps = it }) }
            ListRow("Opens a notification") { PlainSwitch(notifs, { notifs = it; policy.askBeforeOpeningNotifications = it }) }
            ListRow("Presses a notification button or replies to a message") {
                PlainSwitch(notifActions, { notifActions = it; policy.askBeforeNotificationActions = it })
            }
            Rule(Modifier.padding(top = 8.dp))
            SectionHeader("Extra powers")
            Text("Off: Claude can't. Ask: the phone asks you first (once until Phone MCP stops, or for every shell command). Allow: no question.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2,
                modifier = Modifier.padding(start = Gutter, end = Gutter, bottom = 4.dp))
            AccessRow("Read the clipboard", "Text marked sensitive (passwords) is never read", clipboard) { clipboard = it; policy.clipboardRead = it }
            AccessRow("Files", "List, read and share files in shared storage, not apps' private data", files) { files = it; policy.files = it }
            AccessRow("Change settings", "Wi-Fi, Bluetooth, brightness, volume, Do Not Disturb", settingsAccess) { settingsAccess = it; policy.settingsChange = it }
            AccessRow("System log", "Recent logcat lines, which can include details from any app", logcat) { logcat = it; policy.logcat = it }
            AccessRow("Shell commands", "With root a command can change anything, so Ask shows every command", shell) { shell = it; policy.shell = it }
            Rule(Modifier.padding(top = 8.dp))
            SectionHeader("Apps")
            Row(
                Modifier.padding(horizontal = Gutter, vertical = 8.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp))
                    .background(Palette.Fill).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ic(R.drawable.ic_search, Palette.Ink2, 20.dp)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search", style = MaterialTheme.typography.bodyLarge, color = Palette.Ink3)
                    BasicTextField(query, { query = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Ink),
                        cursorBrush = SolidColor(Palette.Ink), modifier = Modifier.fillMaxWidth())
                }
                if (query.isNotEmpty()) Box(Modifier.size(32.dp).clip(CircleShape).clickable { query = "" }, contentAlignment = Alignment.Center) {
                    Ic(R.drawable.ic_close, Palette.Ink2, 18.dp)
                }
            }
        }
        items(filtered, key = { it.second }) { (label, pkg) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Gutter, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(pkg, style = MaterialTheme.typography.bodySmall, color = Palette.Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (alwaysBlocked(pkg)) Text("Always blocked", style = MaterialTheme.typography.labelMedium, color = Palette.Red)
                else ModeSwitch(modes[pkg] ?: defaultMode) { modes[pkg] = it; policy.setMode(pkg, it) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
