package dev.phonemcp.policy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
private fun ModeChips(current: AppMode, modes: List<AppMode>, onPick: (AppMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in modes) {
            FilterChip(
                selected = current == m,
                onClick = { onPick(m) },
                label = { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) },
            )
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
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
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("\u2190 Back") }
                Text("App access", style = MaterialTheme.typography.titleLarge)
            }
        }
        item {
            Text(
                "Ask: the phone asks you the first time Claude uses the app after each Start.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Apps not in the list", style = MaterialTheme.typography.titleMedium)
                    ModeChips(defaultMode, AppMode.values().toList()) {
                        defaultMode = it
                        policy.defaultMode = it
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToggleRow("Ask before typing text", typing) { typing = it; policy.askBeforeTyping = it }
                    ToggleRow("Ask before closing apps", closing) { closing = it; policy.askBeforeClosingApps = it }
                    ToggleRow("Ask before opening notifications", notifs) {
                        notifs = it; policy.askBeforeOpeningNotifications = it
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search apps") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        items(filtered, key = { it.second }) { (label, pkg) ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                Text(pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (alwaysBlocked(pkg)) {
                    Text("Always blocked", color = MaterialTheme.colorScheme.error)
                } else {
                    ModeChips(modes[pkg] ?: defaultMode, AppMode.values().toList()) {
                        modes[pkg] = it
                        policy.setMode(pkg, it)
                    }
                }
            }
        }
    }
}
