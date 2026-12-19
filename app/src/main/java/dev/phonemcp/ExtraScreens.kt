package dev.phonemcp

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phonemcp.activity.ActivityEntry
import dev.phonemcp.activity.ActivityLog
import dev.phonemcp.macro.Macro
import dev.phonemcp.macro.MacroStore
import dev.phonemcp.ui.ActionRow
import dev.phonemcp.ui.Gutter
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.ListRow
import dev.phonemcp.ui.MonoStyle
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PlainSwitch
import dev.phonemcp.ui.Rule
import dev.phonemcp.ui.TextAction
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
private fun ScreenTitle(title: String, onBack: () -> Unit) {
    Row(Modifier.padding(start = 8.dp, end = Gutter, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
            Ic(R.drawable.ic_arrow_back, Palette.Ink, 24.dp)
        }
        Spacer(Modifier.width(4.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, color = Palette.Ink)
    }
}

/** The saved activity log: every call Claude made, with a small picture of the screen after each action. */
@Composable
fun ActivityLogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val store = remember { ActivityLog.init(ctx) }
    val version by ActivityLog.version.collectAsState()
    var cleared by remember { mutableStateOf(0) }
    val entries = remember(version, cleared) { store.list() }
    var thumbs by remember { mutableStateOf(prefs.thumbnails) }
    var open by remember { mutableStateOf<Long?>(null) }
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }

    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        item {
            ScreenTitle("Activity log", onBack)
            Text("Kept on this phone for 7 days (the newest 500 calls). What Claude typed isn't saved.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2,
                modifier = Modifier.padding(start = Gutter, end = Gutter, top = 8.dp, bottom = 8.dp))
            ListRow("Pictures of the screen", "A small one after each action") {
                PlainSwitch(thumbs, { on -> thumbs = on; prefs.thumbnails = on; ActivityLog.thumbnailsEnabled = on })
            }
            ActionRow { TextAction("Clear the log", color = Palette.Red, onClick = { ActivityLog.clear(); cleared++ }) }
            Rule(Modifier.padding(top = 8.dp))
            if (entries.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2,
                modifier = Modifier.padding(Gutter))
        }
        items(entries, key = { it.id }) { e ->
            ActivityRow(e, fmt, store.thumbnail(e.id), expanded = open == e.id, onClick = { open = if (open == e.id) null else e.id })
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ActivityRow(e: ActivityEntry, fmt: SimpleDateFormat, thumb: File?, expanded: Boolean, onClick: () -> Unit) {
    val bmp = remember(thumb?.path, thumb?.lastModified()) { thumb?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() } }
    Column(Modifier.fillMaxWidth().clickable(enabled = bmp != null, onClick = onClick).padding(horizontal = Gutter, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(fmt.format(Date(e.at)), style = MonoStyle, color = Palette.Ink3)
                Text(e.tool + if (e.ok) "" else " (refused or failed)", style = MonoStyle, color = if (e.ok) Palette.Ink else Palette.Red)
                if (e.summary.isNotBlank()) Text(e.summary.replace('\n', ' '), style = MaterialTheme.typography.bodySmall,
                    color = Palette.Ink2, maxLines = if (expanded) 6 else 2, overflow = TextOverflow.Ellipsis)
            }
            if (bmp != null && !expanded) {
                Spacer(Modifier.width(12.dp))
                Image(bmp, contentDescription = "Screen after this action", contentScale = ContentScale.Fit,
                    modifier = Modifier.width(48.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, Palette.Line, RoundedCornerShape(4.dp)))
            }
        }
        if (bmp != null && expanded) {
            Spacer(Modifier.height(8.dp))
            Image(bmp, contentDescription = "Screen after this action", contentScale = ContentScale.Fit,
                modifier = Modifier.width(200.dp).clip(RoundedCornerShape(6.dp)).border(1.dp, Palette.Line, RoundedCornerShape(6.dp)))
        }
    }
}

/** Macros Claude recorded: see their steps, delete them. */
@Composable
fun MacrosScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { MacroStore(File(ctx.filesDir, "macros")) }
    var version by remember { mutableStateOf(0) }
    val macros = remember(version) { store.list() }
    var open by remember { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        item {
            ScreenTitle("Macros", onBack)
            Text("Claude records these with its macro tool and replays them with run_macro. Each step still goes through your app access and approval settings.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2,
                modifier = Modifier.padding(start = Gutter, end = Gutter, top = 8.dp, bottom = 8.dp))
            if (macros.isEmpty()) Text("None yet. Ask Claude to record one, for example \"record a macro called coffee that opens my coffee app's order screen\".",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2, modifier = Modifier.padding(Gutter))
        }
        items(macros, key = { it.name }) { m -> MacroRow(m, open == m.name, { open = if (open == m.name) null else m.name },
            onDelete = { store.delete(m.name); version++ }) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun MacroRow(m: Macro, expanded: Boolean, onClick: () -> Unit, onDelete: () -> Unit) {
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Gutter, vertical = 10.dp)) {
        Text(m.name, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
        Text("${m.steps.size} steps, saved ${fmt.format(Date(m.createdAt))}", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Palette.Fill).padding(12.dp)) {
                Text(m.steps.mapIndexed { i, s -> "${i + 1}. ${s.describe()}" }.joinToString("\n"), style = MonoStyle, color = Palette.Ink2)
            }
            Row(Modifier.padding(top = 4.dp)) { TextAction("Delete", color = Palette.Red, onClick = onDelete) }
        }
    }
}
