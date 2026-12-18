package dev.phonemcp

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.phonemcp.border.ControlBorder
import dev.phonemcp.device.PhoneDevice
import dev.phonemcp.mcp.AppGuard
import dev.phonemcp.mcp.ToolCallRecord
import dev.phonemcp.notify.Notifications
import dev.phonemcp.policy.AppPolicy
import dev.phonemcp.policy.AppPolicyScreen
import dev.phonemcp.tunnel.FunnelTunnel
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.McpSlider
import dev.phonemcp.ui.McpSwitch
import dev.phonemcp.ui.OrbState
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.Panel
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.PillButton
import dev.phonemcp.ui.PowerOrb
import dev.phonemcp.ui.SectionLabel
import dev.phonemcp.ui.Segmented
import dev.phonemcp.ui.SettingRow
import dev.phonemcp.ui.StatTile
import dev.phonemcp.ui.StatusDot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            PhoneMcpTheme {
                var showPolicy by remember { mutableStateOf(false) }
                Box(Modifier.fillMaxSize().background(Palette.Bg)) {
                    if (showPolicy) {
                        BackHandler { showPolicy = false }
                        AppAccessScreen(onBack = { showPolicy = false })
                    } else {
                        HomeScreen(onOpenAppAccess = { showPolicy = true })
                    }
                }
            }
        }
    }
}

@Composable
private fun AppAccessScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val policy = remember { AppPolicy(ctx) }
    val guard = remember { AppGuard.default(ctx.packageName) }
    val apps = remember { PhoneDevice(ctx).launchableApps().map { it.label to it.pkg } }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        AppPolicyScreen(policy, apps, alwaysBlocked = { guard.reasonBlocked(it) != null }, onBack = onBack)
    }
}

private fun copy(ctx: android.content.Context, label: String, text: String) =
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))

/** Shows the host and hides the secret path, so the URL isn't readable over your shoulder or in a screen recording. */
private fun maskUrl(url: String): String {
    val start = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
    val slash = url.indexOf('/', start)
    return if (slash < 0) url else url.substring(0, slash) + "/" + "•".repeat(10)
}

@Composable
private fun HomeScreen(onOpenAppAccess: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val state by AppState.ui.collectAsState()
    var mode by remember { mutableStateOf(prefs.mode) }
    var idle by remember { mutableIntStateOf(prefs.idleMinutes) }
    var scale by remember { mutableFloatStateOf(prefs.screenshotScale) }
    val running = state.phase == Phase.RUNNING || state.phase == Phase.STARTING
    val live = state.phase == Phase.RUNNING && !state.paused

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }

    // Warm glow behind the orb, stronger while Claude can act.
    val glow by animateFloatAsState(if (live) 1f else if (running) 0.5f else 0.18f, tween(900), label = "glow")

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxWidth().height(520.dp)) {
            drawRect(
                Brush.radialGradient(
                    0f to Palette.Orange.copy(alpha = 0.20f * glow), 0.55f to Palette.OrangeDeep.copy(alpha = 0.06f * glow), 1f to Color.Transparent,
                    center = Offset(size.width / 2, size.height * 0.42f), radius = size.width * 0.95f,
                ),
            )
        }
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TopBar(state)
            Hero(state, idle, running)

            state.action?.let { a ->
                Panel(accent = true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Ic(R.drawable.ic_open_in_new, Palette.Orange, 20.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(a.title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    }
                    Text(a.text, style = MaterialTheme.typography.bodyMedium, color = Palette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton(a.button, primary = true, icon = R.drawable.ic_open_in_new, onClick = {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.url))) }
                        })
                        PillButton("Copy link", icon = R.drawable.ic_content_copy, onClick = { copy(ctx, a.title, a.url) })
                    }
                }
            }

            state.url?.let { url -> ConnectorPanel(url, state.paused) }

            if (state.phase == Phase.RUNNING) StatsRow(state.activity)

            SectionLabel("Connection")
            Panel {
                Segmented(
                    listOf(
                        Triple("Cloudflare", R.drawable.ic_cloud, ConnectionMode.QUICK_TUNNEL),
                        Triple("Tailscale", R.drawable.ic_hub, ConnectionMode.TAILSCALE_FUNNEL),
                        Triple("Local", R.drawable.ic_lan, ConnectionMode.LOCAL_ONLY),
                    ),
                    selected = mode, enabled = !running,
                ) { mode = it; prefs.mode = it }
                Text(
                    when (mode) {
                        ConnectionMode.QUICK_TUNNEL -> "A public https URL Claude can reach, no account needed. It changes each time you press Start; Pause keeps it."
                        ConnectionMode.TAILSCALE_FUNNEL -> "A fixed https://<name>.<tailnet>.ts.net URL, so you add it in Claude once. " +
                            "Needs a free Tailscale account with HTTPS and Funnel on. Encryption ends on this phone."
                        ConnectionMode.LOCAL_ONLY -> "Testing only (adb forward). Claude connects from Anthropic's servers, so it can't reach this."
                    },
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted,
                )
                if (mode == ConnectionMode.TAILSCALE_FUNNEL) {
                    var host by remember { mutableStateOf(prefs.tsHostname) }
                    OutlinedTextField(
                        value = host, enabled = !running, singleLine = true,
                        onValueChange = { host = it; prefs.tsHostname = FunnelTunnel.cleanHostname(it) },
                        label = { Text("Device name (first part of the URL)") },
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val scope = rememberCoroutineScope()
                    var loggedOut by remember { mutableStateOf(false) }
                    SettingRow(R.drawable.ic_key, if (loggedOut) "Logged out of Tailscale" else "Log out of Tailscale",
                        "Forget this phone's Tailscale login", enabled = !running && !loggedOut,
                        onClick = { scope.launch { FunnelTunnel.logout(ctx); loggedOut = true } })
                }
            }

            SectionLabel("What Claude may do")
            Panel {
                SettingRow(R.drawable.ic_shield_lock, "App access and approvals", "Allow, ask first or block, per app",
                    onClick = onOpenAppAccess) { Ic(R.drawable.ic_chevron_right, Palette.TextFaint) }

                var border by remember { mutableStateOf(prefs.borderEnabled) }
                SettingRow(R.drawable.ic_visibility, "Orange border while Claude acts",
                    "A glowing frame around the screen whenever Claude uses it") {
                    McpSwitch(border, { on -> border = on; prefs.borderEnabled = on; ControlBorder.enabled = on })
                }

                var bubble by remember { mutableStateOf(prefs.bubbleEnabled) }
                SettingRow(R.drawable.ic_chat_bubble, "Chat bubble", "Talk to Claude mid-task, Pause or Stop from anywhere") {
                    McpSwitch(bubble, { on ->
                        bubble = on; prefs.bubbleEnabled = on
                        if (running) McpService.send(ctx, McpService.ACTION_SHOW_BUBBLE)
                    })
                }

                var notif by remember { mutableStateOf(prefs.notificationsAllowed) }
                val scope = rememberCoroutineScope()
                SettingRow(R.drawable.ic_notifications, "Read notifications", "List, open and clear them, except from blocked apps") {
                    McpSwitch(notif, { on ->
                        notif = on; prefs.notificationsAllowed = on; AppState.notificationsAllowed = on
                        if (running) scope.launch { if (on) Notifications.ensureAccess(ctx) else Notifications.revokeAccess() }
                    })
                }
            }

            SectionLabel("Session")
            Panel {
                SettingRow(R.drawable.ic_schedule, "Auto-pause", if (idle == 0) "Never" else "After $idle min without requests (the URL stays)",
                    enabled = !running)
                McpSlider(idle.toFloat(), { idle = it.toInt() }, 0f..60f, steps = 11, enabled = !running, onDone = { prefs.idleMinutes = idle })
                SettingRow(R.drawable.ic_photo_camera, "Screenshot size", "${(scale * 100).toInt()}% (smaller saves Claude's context)",
                    enabled = !running)
                McpSlider(scale, { scale = it }, 0.25f..1f, enabled = !running,
                    onDone = { prefs.screenshotScale = scale; AppState.screenshotScale = scale })
                var regenerated by remember { mutableStateOf(false) }
                SettingRow(R.drawable.ic_refresh, if (regenerated) "New secret made" else "Regenerate secret",
                    "Old connector URLs stop working", enabled = !running, titleColor = Palette.Red,
                    onClick = { prefs.regenerateSecret(); regenerated = true })
            }

            SectionLabel("Activity")
            ActivityPanel(state.activity)

            LogPanel(state.tunnelLog)

            Text("Phone MCP ${BuildConfig.VERSION_NAME} · root backend",
                style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Palette.Orange, unfocusedBorderColor = Palette.LineStrong, disabledBorderColor = Palette.Line,
    focusedLabelColor = Palette.Orange, unfocusedLabelColor = Palette.TextMuted, cursorColor = Palette.Orange,
    focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text, disabledTextColor = Palette.TextFaint,
)

@Composable
private fun TopBar(state: UiState) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp))
            .background(Brush.linearGradient(listOf(Palette.OrangeBright, Palette.OrangeDeep))),
            contentAlignment = Alignment.Center) {
            Ic(R.drawable.ic_touch_app, Color(0xFF1A0D05), 20.dp)
        }
        Spacer(Modifier.width(12.dp))
        Text("Phone MCP", style = MaterialTheme.typography.headlineSmall, color = Palette.Text, modifier = Modifier.weight(1f))
        val (label, color) = when (state.root) {
            true -> "ROOT OK" to Palette.Green
            false -> "NO ROOT" to Palette.Red
            null -> "v${BuildConfig.VERSION_NAME}" to Palette.TextMuted
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Palette.Surface).border(1.dp, Palette.Line, RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(color, size = 6.dp)
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}

@Composable
private fun Hero(state: UiState, idle: Int, running: Boolean) {
    val ctx = LocalContext.current
    val orb = when (state.phase) {
        Phase.STOPPED -> OrbState.OFF
        Phase.STARTING -> OrbState.STARTING
        Phase.RUNNING -> if (state.paused) OrbState.PAUSED else OrbState.LIVE
        Phase.ERROR -> OrbState.ERROR
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PowerOrb(orb, onClick = { McpService.send(ctx, if (running) McpService.ACTION_STOP else McpService.ACTION_START) })
        Spacer(Modifier.height(10.dp))
        val headline = when (orb) {
            OrbState.OFF -> "Claude can't reach your phone"
            OrbState.STARTING -> "Getting ready…"
            OrbState.LIVE -> "Claude can use your phone"
            OrbState.PAUSED -> "Paused: Claude can't act"
            OrbState.ERROR -> "Something went wrong"
        }
        Text(headline, style = MaterialTheme.typography.titleLarge, color = Palette.Text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        val detail = when {
            state.phase == Phase.RUNNING && state.paused && state.autoPaused ->
                "Paused after $idle min without requests. The URL still works; tap Resume to let Claude in."
            state.phase == Phase.RUNNING && state.paused -> "The URL still works. Tap Resume to let Claude in again."
            else -> state.status
        }
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextMuted, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp))
    }
}

@Composable
private fun ConnectorPanel(url: String, paused: Boolean) {
    val ctx = LocalContext.current
    var reveal by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1800); copied = false } }

    Panel(accent = !paused) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("CONNECTOR URL", style = MaterialTheme.typography.labelSmall, color = Palette.Orange, modifier = Modifier.weight(1f))
            Text("keep it secret", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Bg)
                .border(1.dp, Palette.Line, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                Text(if (reveal) url else maskUrl(url), style = MaterialTheme.typography.labelSmall,
                    color = Palette.Text, maxLines = 1, softWrap = false)
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { reveal = !reveal }, contentAlignment = Alignment.Center) {
                Ic(if (reveal) R.drawable.ic_visibility_off else R.drawable.ic_visibility, Palette.TextMuted, 20.dp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(if (copied) "Copied" else "Copy", primary = true,
                icon = if (copied) R.drawable.ic_check_circle else R.drawable.ic_content_copy,
                modifier = Modifier.weight(1f), onClick = { copy(ctx, "Phone MCP URL", url); copied = true })
            PillButton("QR", icon = R.drawable.ic_qr_code_2, onClick = { showQr = !showQr })
            PillButton(if (paused) "Resume" else "Pause", icon = if (paused) R.drawable.ic_play_arrow else R.drawable.ic_pause,
                onClick = { McpService.send(ctx, McpService.ACTION_TOGGLE_PAUSE) })
        }
        AnimatedVisibility(showQr, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                val qr = remember(url) { qrBitmap(url, 600) }
                Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White).padding(14.dp)) {
                    Image(qr, contentDescription = "QR code of the connector URL", modifier = Modifier.size(220.dp))
                }
            }
        }
    }
}

@Composable
private fun StatsRow(activity: List<ToolCallRecord>) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    val last = activity.firstOrNull()
    val ago = last?.let { ((now - it.atEpochMs) / 1000).coerceAtLeast(0) }
    val acting = ago != null && ago * 1000 < ControlBorder.LINGER_MS
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("Calls", activity.size.toString() + if (activity.size >= 50) "+" else "", Modifier.weight(1f))
        StatTile("Last call", when {
            ago == null -> "—"
            ago < 60 -> "${ago}s"
            ago < 3600 -> "${ago / 60}m"
            else -> "${ago / 3600}h"
        }, Modifier.weight(1f))
        StatTile("Claude", if (acting) "Active" else "Idle", Modifier.weight(1f),
            valueColor = if (acting) Palette.Orange else Palette.TextMuted)
    }
}

private fun toolIcon(name: String) = when {
    name == "screenshot" -> R.drawable.ic_photo_camera
    name == "get_ui_tree" -> R.drawable.ic_account_tree
    name in setOf("tap", "tap_element", "long_press", "swipe") -> R.drawable.ic_touch_app
    name in setOf("type_text", "press_key") -> R.drawable.ic_keyboard
    name.contains("app") -> R.drawable.ic_apps
    name.contains("notification") -> R.drawable.ic_notifications
    name == "say" || name == "wait_for_user" -> R.drawable.ic_chat_bubble
    name.startsWith("wait") -> R.drawable.ic_schedule
    name == "background_screen" -> R.drawable.ic_visibility
    name == "get_device_state" -> R.drawable.ic_tune
    else -> R.drawable.ic_bolt
}

@Composable
private fun ActivityPanel(activity: List<ToolCallRecord>) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var all by remember { mutableStateOf(false) }
    Panel(padding = 14.dp) {
        if (activity.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                Ic(R.drawable.ic_history, Palette.TextFaint)
                Spacer(Modifier.width(10.dp))
                Text("No tool calls yet. They show up here as Claude works.", style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted)
            }
        }
        val shown = if (all) activity else activity.take(8)
        shown.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(if (r.ok) Palette.SurfaceHigh else Palette.RedSoft),
                    contentAlignment = Alignment.Center) {
                    Ic(toolIcon(r.tool), if (r.ok) Palette.OrangeBright else Palette.Red, 18.dp)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(r.tool, style = MaterialTheme.typography.labelMedium, color = if (r.ok) Palette.Text else Palette.Red)
                    if (r.summary.isNotBlank()) Text(r.summary.replace('\n', ' '), style = MaterialTheme.typography.bodySmall,
                        color = Palette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(fmt.format(Date(r.atEpochMs)), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                    Text("${r.millis} ms", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                }
            }
        }
        if (activity.size > 8) {
            Text(if (all) "Show less" else "Show all ${activity.size}", style = MaterialTheme.typography.labelLarge, color = Palette.Orange,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { all = !all }.padding(6.dp))
        }
    }
}

@Composable
private fun LogPanel(log: List<String>) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val chevron by animateFloatAsState(if (open) 90f else 0f, label = "chev")
    val border by animateColorAsState(if (open) Palette.LineStrong else Palette.Line, label = "b")
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Palette.Surface)
            .border(1.dp, border, RoundedCornerShape(24.dp)),
    ) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Ic(R.drawable.ic_terminal, Palette.TextMuted)
            Spacer(Modifier.width(12.dp))
            Text("Diagnostics", style = MaterialTheme.typography.titleSmall, color = Palette.Text, modifier = Modifier.weight(1f))
            Text("${log.size} lines", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            Spacer(Modifier.width(6.dp))
            Ic(R.drawable.ic_chevron_right, Palette.TextFaint, modifier = Modifier.rotate(chevron))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Bg).padding(12.dp)
                    .horizontalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(log.joinToString("\n").ifEmpty { "(empty)" }, style = MaterialTheme.typography.labelSmall, color = Palette.TextMuted)
                    }
                }
                PillButton("Copy log", icon = R.drawable.ic_content_copy, onClick = { copy(ctx, "Phone MCP tunnel log", log.joinToString("\n")) })
            }
        }
    }
}

private fun qrBitmap(text: String, size: Int): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { i -> if (matrix.get(i % size, i / size)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}
