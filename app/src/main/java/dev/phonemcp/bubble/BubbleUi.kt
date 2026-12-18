package dev.phonemcp.bubble

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phonemcp.AppState
import dev.phonemcp.R
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.Rule
import dev.phonemcp.ui.Dot

@Composable
internal fun BubbleUi() {
    PhoneMcpTheme {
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
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(6.dp)) {
        Box(
            Modifier.size(52.dp).shadow(6.dp, CircleShape).clip(CircleShape).background(Palette.Ink)
                .dragHandle(onTap = { Bubble.setExpanded(true) }),
            contentAlignment = Alignment.Center,
        ) {
            Ic(R.drawable.ic_chat_bubble, Color.White, 22.dp)
            // Status: green = Claude can act, amber = paused. White = a message you haven't read.
            Box(Modifier.align(Alignment.BottomEnd).padding(9.dp)) { Dot(if (paused) Palette.Amber else Palette.Green, 8.dp) }
            if (s.unread) Box(Modifier.align(Alignment.TopEnd).padding(9.dp)) { Dot(Color.White, 8.dp) }
        }
        s.peek?.let { text ->
            Text(
                text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink,
                modifier = Modifier.padding(start = 8.dp).widthIn(max = 220.dp).shadow(4.dp, RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp)).background(Palette.Surface)
                    .clickable { Bubble.setExpanded(true) }.padding(horizontal = 12.dp, vertical = 9.dp),
            )
        }
    }
}

@Composable
private fun HeaderAction(text: String, color: Color, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = color,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp))
}

@Composable
private fun Panel(s: Bubble.State, paused: Boolean) {
    var draft by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.messages.size) { if (s.messages.isNotEmpty()) list.animateScrollToItem(s.messages.size - 1) }
    val shape = RoundedCornerShape(14.dp)

    Column(
        Modifier.padding(6.dp).width(316.dp).shadow(10.dp, shape).clip(shape).background(Palette.Surface)
            .border(1.dp, Palette.Line, shape),
    ) {
        // Header: drag the title to move the panel.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp)) {
            Column(Modifier.weight(1f).dragHandle().padding(vertical = 8.dp)) {
                Text("Claude", style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                Text(if (paused) "Paused" else "Can use your phone", style = MaterialTheme.typography.bodySmall,
                    color = if (paused) Palette.Amber else Palette.Ink2, maxLines = 1)
            }
            HeaderAction(if (paused) "Resume" else "Pause", Palette.Ink) { Bubble.actionsOrNull?.togglePause() }
            HeaderAction("Stop", Palette.Red) { Bubble.actionsOrNull?.stop() }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { Bubble.setExpanded(false) }, contentAlignment = Alignment.Center) {
                Ic(R.drawable.ic_close, Palette.Ink2, 20.dp)
            }
        }
        Rule()
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s.claudeWaiting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(Palette.Orange)
                    Spacer(Modifier.width(8.dp))
                    Text("Claude is waiting for your reply", style = MaterialTheme.typography.bodySmall, color = Palette.Orange)
                }
            }
            if (s.messages.isEmpty()) {
                Text("This isn't a separate chat: Claude reads what you send here only while it's working on something " +
                    "you asked in a Claude conversation (it arrives with Claude's next step on the phone). Use it to answer " +
                    "Claude's questions or change its plan mid-task.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.Ink2)
            } else {
                LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(s.messages) { m -> MessageRow(m) }
                }
            }
            if (s.notReadByClaude > 0 && !s.claudeWaiting) {
                Text("Not read by Claude yet. It sees this the next time it uses your phone during a task.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.Ink3)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Palette.Fill)
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    if (draft.isEmpty()) Text("Message Claude", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink3)
                    BasicTextField(
                        draft, { draft = it }, maxLines = 4,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Palette.Ink),
                        cursorBrush = SolidColor(Palette.Ink),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { Bubble.inputFocused = it.isFocused },
                    )
                }
                Spacer(Modifier.width(8.dp))
                val can = draft.isNotBlank()
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(if (can) Palette.Ink else Palette.Fill)
                        .clickable(enabled = can) { Bubble.userSend(draft); draft = "" },
                    contentAlignment = Alignment.Center,
                ) { Ic(R.drawable.ic_arrow_upward, if (can) Color.White else Palette.Ink3, 20.dp) }
            }
        }
    }
}

@Composable
private fun MessageRow(m: Bubble.Msg) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start) {
        Text(
            m.text, style = MaterialTheme.typography.bodyMedium, color = if (m.fromUser) Color.White else Palette.Ink,
            modifier = Modifier.widthIn(max = 240.dp).clip(RoundedCornerShape(12.dp))
                .background(if (m.fromUser) Palette.Ink else Palette.Fill)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}
