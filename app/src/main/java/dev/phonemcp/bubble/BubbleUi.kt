package dev.phonemcp.bubble

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.phonemcp.AppState

@Composable
internal fun BubbleUi() {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) {
        val s by Bubble.state.collectAsState()
        val app by AppState.ui.collectAsState()
        if (s.expanded) Panel(s, app.paused) else Collapsed(s, app.paused)
    }
}

/** Drag to move the bubble; a plain tap runs [onTap]. */
@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.dragHandle(onTap: (() -> Unit)? = null) = pointerInteropFilter { Bubble.onDragTouch(it, onTap) }

@Composable
private fun Collapsed(s: Bubble.State, paused: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
        Box(
            Modifier.size(56.dp).shadow(6.dp, CircleShape).clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .dragHandle(onTap = { Bubble.setExpanded(true) }),
            contentAlignment = Alignment.Center,
        ) {
            Text("💬", fontSize = 24.sp)
            // Status: green = Claude can act, amber = paused.
            Box(Modifier.align(Alignment.BottomEnd).offset((-6).dp, (-6).dp).size(12.dp).clip(CircleShape)
                .background(if (paused) Color(0xFFFFB300) else Color(0xFF2E7D32)))
            if (s.unread) {
                Box(Modifier.align(Alignment.TopEnd).offset((-6).dp, 6.dp).size(12.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error))
            }
        }
        s.peek?.let { text ->
            Surface(
                shape = RoundedCornerShape(12.dp), tonalElevation = 4.dp, shadowElevation = 4.dp,
                modifier = Modifier.padding(start = 8.dp).widthIn(max = 220.dp).clickable { Bubble.setExpanded(true) },
            ) {
                Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp))
            }
        }
    }
}

@Composable
private fun Panel(s: Bubble.State, paused: Boolean) {
    var draft by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.messages.size) { if (s.messages.isNotEmpty()) list.animateScrollToItem(s.messages.size - 1) }

    Card(
        modifier = Modifier.width(310.dp).padding(4.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Header: drag the title to move the panel.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(if (paused) "Paused" else "Claude can control the phone",
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f).dragHandle())
                TextButton(onClick = { Bubble.actionsOrNull?.togglePause() }) { Text(if (paused) "Resume" else "Pause") }
                TextButton(onClick = { Bubble.actionsOrNull?.stop() }) { Text("Stop", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { Bubble.setExpanded(false) }) { Text("—") }
            }
            if (s.claudeWaiting) {
                Text("Claude is waiting for your reply", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (s.messages.isEmpty()) {
                Text("This isn't a separate chat: Claude reads what you send here only while it's working on something " +
                    "you asked in a Claude conversation (it arrives with Claude's next step on the phone). Use it to answer " +
                    "Claude's questions or change its plan mid-task.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(s.messages) { m -> MessageRow(m) }
                }
            }
            if (s.notReadByClaude > 0 && !s.claudeWaiting) {
                Text("Not read by Claude yet. It sees this the next time it uses your phone during a task.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it }, maxLines = 4,
                    placeholder = { Text("Message Claude") },
                    modifier = Modifier.weight(1f).onFocusChanged { Bubble.inputFocused = it.isFocused },
                )
                Button(enabled = draft.isNotBlank(), onClick = { Bubble.userSend(draft); draft = "" }) { Text("Send") }
            }
        }
    }
}

@Composable
private fun MessageRow(m: Bubble.Msg) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (m.fromUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.widthIn(max = 240.dp),
        ) {
            Text(m.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                color = if (m.fromUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
