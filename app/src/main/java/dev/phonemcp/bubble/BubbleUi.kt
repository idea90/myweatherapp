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
import androidx.compose.ui.graphics.Brush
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
import dev.phonemcp.ui.StatusDot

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

private val Ink = Color(0xFF1A0D05)

@Composable
private fun Collapsed(s: Bubble.State, paused: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(6.dp)) {
        Box(
            Modifier.size(58.dp).shadow(10.dp, CircleShape, ambientColor = Palette.Orange, spotColor = Palette.Orange).clip(CircleShape)
                .background(Brush.linearGradient(listOf(Palette.OrangeBright, Palette.OrangeDeep)))
                .dragHandle(onTap = { Bubble.setExpanded(true) }),
            contentAlignment = Alignment.Center,
        ) {
            Ic(R.drawable.ic_chat_bubble, Ink, 26.dp)
            // Status: green = Claude can act, amber = paused.
            Box(Modifier.align(Alignment.BottomEnd).offset((-5).dp, (-5).dp).size(14.dp).clip(CircleShape).background(Ink).padding(2.5.dp)) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(if (paused) Palette.Amber else Palette.Green))
            }
            if (s.unread) {
                Box(Modifier.align(Alignment.TopEnd).offset((-5).dp, 5.dp).size(14.dp).clip(CircleShape).background(Ink).padding(2.5.dp)) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(Color.White))
                }
            }
        }
        s.peek?.let { text ->
            Text(
                text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Palette.Text,
                modifier = Modifier.padding(start = 8.dp).widthIn(max = 220.dp).clip(RoundedCornerShape(16.dp))
                    .background(Palette.SurfaceHigh).border(1.dp, Palette.LineStrong, RoundedCornerShape(16.dp))
                    .clickable { Bubble.setExpanded(true) }.padding(horizontal = 12.dp, vertical = 9.dp),
            )
        }
    }
}

@Composable
private fun RoundIcon(icon: Int, tint: Color, bg: Color = Palette.SurfaceHigher, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Ic(icon, tint, 18.dp)
    }
}

@Composable
private fun Panel(s: Bubble.State, paused: Boolean) {
    var draft by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.messages.size) { if (s.messages.isNotEmpty()) list.animateScrollToItem(s.messages.size - 1) }
    val shape = RoundedCornerShape(26.dp)

    Column(
        Modifier.padding(6.dp).width(316.dp).shadow(14.dp, shape).clip(shape).background(Palette.Surface)
            .border(1.dp, Palette.LineStrong, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header: drag the title area to move the panel.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.weight(1f).dragHandle().padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (paused) Palette.Amber else Palette.Green, pulsing = !paused)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text("Claude", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                    Text(if (paused) "Paused" else "In control of your phone", style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted, maxLines = 1)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RoundIcon(if (paused) R.drawable.ic_play_arrow else R.drawable.ic_pause, Palette.Amber) { Bubble.actionsOrNull?.togglePause() }
                RoundIcon(R.drawable.ic_stop, Palette.Red, Palette.RedSoft) { Bubble.actionsOrNull?.stop() }
                RoundIcon(R.drawable.ic_close, Palette.TextMuted) { Bubble.setExpanded(false) }
            }
        }
        if (s.claudeWaiting) {
            Text("Claude is waiting for your reply", style = MaterialTheme.typography.labelMedium, color = Palette.Orange,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Palette.OrangeSoft).padding(horizontal = 10.dp, vertical = 6.dp))
        }
        if (s.messages.isEmpty()) {
            Text("This isn't a separate chat: Claude reads what you send here only while it's working on something " +
                "you asked in a Claude conversation (it arrives with Claude's next step on the phone). Use it to answer " +
                "Claude's questions or change its plan mid-task.",
                style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted, modifier = Modifier.padding(horizontal = 4.dp))
        } else {
            LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(s.messages) { m -> MessageRow(m) }
            }
        }
        if (s.notReadByClaude > 0 && !s.claudeWaiting) {
            Text("Not read by Claude yet. It sees this the next time it uses your phone during a task.",
                style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint, modifier = Modifier.padding(horizontal = 4.dp))
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Palette.Bg)
                .border(1.dp, Palette.Line, RoundedCornerShape(22.dp)).padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                if (draft.isEmpty()) Text("Message Claude", style = MaterialTheme.typography.bodyMedium, color = Palette.TextFaint)
                BasicTextField(
                    draft, { draft = it }, maxLines = 4,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Palette.Text),
                    cursorBrush = SolidColor(Palette.Orange),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { Bubble.inputFocused = it.isFocused },
                )
            }
            val can = draft.isNotBlank()
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(if (can) Palette.Orange else Palette.SurfaceHigher)
                    .clickable(enabled = can) { Bubble.userSend(draft); draft = "" },
                contentAlignment = Alignment.Center,
            ) { Ic(R.drawable.ic_arrow_upward, if (can) Ink else Palette.TextFaint, 18.dp) }
        }
    }
}

@Composable
private fun MessageRow(m: Bubble.Msg) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start) {
        val shape = if (m.fromUser) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
        Text(
            m.text, style = MaterialTheme.typography.bodyMedium, color = if (m.fromUser) Ink else Palette.Text,
            modifier = Modifier.widthIn(max = 240.dp).clip(shape)
                .background(if (m.fromUser) Palette.Orange else Palette.SurfaceHigher)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}
