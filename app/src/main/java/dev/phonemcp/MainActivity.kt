package dev.phonemcp

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Switch
import dev.phonemcp.device.PhoneDevice
import dev.phonemcp.mcp.AppGuard
import dev.phonemcp.notify.Notifications
import dev.phonemcp.policy.AppPolicy
import dev.phonemcp.policy.AppPolicyScreen
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.phonemcp.tunnel.FunnelTunnel
import kotlinx.coroutines.launch
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) {
                var showPolicy by remember { mutableStateOf(false) }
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

@Composable
private fun AppAccessScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val policy = remember { AppPolicy(ctx) }
    val guard = remember { AppGuard.default(ctx.packageName) }
    val apps = remember { PhoneDevice(ctx).launchableApps().map { it.label to it.pkg } }
    Scaffold { pad ->
        androidx.compose.foundation.layout.Box(Modifier.padding(pad)) {
            AppPolicyScreen(policy, apps, alwaysBlocked = { guard.reasonBlocked(it) != null }, onBack = onBack)
        }
    }
}

@Composable
private fun HomeScreen(onOpenAppAccess: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val state by AppState.ui.collectAsState()
    var mode by remember { mutableStateOf(prefs.mode) }
    var idle by remember { mutableIntStateOf(prefs.idleMinutes) }
    var scale by remember { mutableFloatStateOf(prefs.screenshotScale) }
    var showLog by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    val running = state.phase == Phase.RUNNING || state.phase == Phase.STARTING

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }

    Scaffold { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Phone MCP", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text("Version ${BuildConfig.VERSION_NAME}: root backend, main display only.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            // Big start/stop
            Button(
                onClick = { McpService.send(ctx, if (running) McpService.ACTION_STOP else McpService.ACTION_START) },
                modifier = Modifier.fillMaxWidth().height(72.dp),
                colors = if (running) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                shape = RoundedCornerShape(20.dp),
            ) { Text(if (running) "Stop MCP" else "Start MCP", style = MaterialTheme.typography.titleLarge) }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val dot = when (state.phase) {
                            Phase.RUNNING -> if (state.paused) Color(0xFFFFB300) else Color(0xFF2E7D32)
                            Phase.STARTING -> Color(0xFFFFB300)
                            Phase.ERROR -> MaterialTheme.colorScheme.error
                            Phase.STOPPED -> MaterialTheme.colorScheme.outline
                        }
                        Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(dot))
                        Spacer(Modifier.size(8.dp))
                        Text(when {
                            state.phase != Phase.RUNNING || !state.paused -> state.status
                            state.autoPaused -> "Paused after $idle min without requests. The URL still works; tap Resume to let Claude in."
                            else -> "Paused"
                        }, style = MaterialTheme.typography.bodyLarge)
                    }
                    Text("Backend: " + when (state.root) { true -> "root (granted)"; false -> "root NOT granted"; null -> "root (checked when you start)" },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

                    state.action?.let { a ->
                        Text(a.title, style = MaterialTheme.typography.labelLarge)
                        Text(a.text, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.url))) }
                            }) { Text(a.button) }
                            OutlinedButton(onClick = {
                                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(a.title, a.url))
                            }) { Text("Copy link") }
                        }
                    }

                    state.url?.let { url ->
                        Text("Connector URL (keep it secret: anyone with it controls your phone)", style = MaterialTheme.typography.labelLarge)
                        Text(url, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phone MCP URL", url))
                            }) { Text("Copy URL") }
                            OutlinedButton(onClick = { showQr = !showQr }) { Text(if (showQr) "Hide QR" else "QR code") }
                            OutlinedButton(onClick = { McpService.send(ctx, McpService.ACTION_TOGGLE_PAUSE) }) { Text(if (state.paused) "Resume" else "Pause") }
                        }
                        if (showQr) {
                            val qr = remember(url) { qrBitmap(url, 600) }
                            Image(qr, contentDescription = "QR code of the connector URL", modifier = Modifier.size(240.dp).align(Alignment.CenterHorizontally))
                        }
                    }
                }
            }

            // Settings (only while stopped)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Connection", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = mode == ConnectionMode.QUICK_TUNNEL, enabled = !running,
                            onClick = { mode = ConnectionMode.QUICK_TUNNEL; prefs.mode = mode }, label = { Text("Cloudflare quick tunnel") })
                        FilterChip(selected = mode == ConnectionMode.TAILSCALE_FUNNEL, enabled = !running,
                            onClick = { mode = ConnectionMode.TAILSCALE_FUNNEL; prefs.mode = mode }, label = { Text("Tailscale Funnel") })
                    }
                    FilterChip(selected = mode == ConnectionMode.LOCAL_ONLY, enabled = !running,
                        onClick = { mode = ConnectionMode.LOCAL_ONLY; prefs.mode = mode }, label = { Text("Local only") })
                    Text(
                        when (mode) {
                            ConnectionMode.QUICK_TUNNEL -> "Gives a public https URL Claude can reach, no account needed. The URL changes each time you press Start; Pause keeps it."
                            ConnectionMode.TAILSCALE_FUNNEL -> "A fixed https://<name>.<tailnet>.ts.net URL that stays the same, so you add it in Claude once. " +
                                "Needs a free Tailscale account with HTTPS and Funnel turned on in the admin console. Encryption ends on this phone."
                            ConnectionMode.LOCAL_ONLY -> "For testing only (adb forward). Claude connects from Anthropic's servers, so it can't reach this."
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (mode == ConnectionMode.TAILSCALE_FUNNEL) {
                        var host by remember { mutableStateOf(prefs.tsHostname) }
                        OutlinedTextField(
                            value = host, enabled = !running, singleLine = true,
                            onValueChange = { host = it; prefs.tsHostname = FunnelTunnel.cleanHostname(it) },
                            label = { Text("Device name (first part of the URL)") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val scope = rememberCoroutineScope()
                        var loggedOut by remember { mutableStateOf(false) }
                        TextButton(enabled = !running, onClick = {
                            scope.launch { FunnelTunnel.logout(ctx); loggedOut = true }
                        }) { Text(if (loggedOut) "Logged out of Tailscale" else "Log out of Tailscale") }
                    }

                    Text("Auto-pause after ${if (idle == 0) "never" else "$idle min"} without requests (the URL stays the same)", style = MaterialTheme.typography.bodyMedium)
                    Slider(value = idle.toFloat(), onValueChange = { idle = it.toInt() }, valueRange = 0f..60f, steps = 11, enabled = !running,
                        onValueChangeFinished = { prefs.idleMinutes = idle })

                    Text("Screenshot scale: ${"%.2f".format(scale)} (smaller saves Claude's context)", style = MaterialTheme.typography.bodyMedium)
                    Slider(value = scale, onValueChange = { scale = it }, valueRange = 0.25f..1f, enabled = !running,
                        onValueChangeFinished = { prefs.screenshotScale = scale; AppState.screenshotScale = scale })

                    TextButton(enabled = !running, onClick = { prefs.regenerateSecret() }) { Text("Regenerate secret (old URLs stop working)") }
                }
            }

            // What Claude may do
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("What Claude may do", style = MaterialTheme.typography.titleMedium)
                    Text("Choose per app: allow, ask you first, or block. You can also make the phone ask before Claude types, closes apps or opens notifications.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onOpenAppAccess) { Text("App access and approvals") }
                    var bubble by remember { mutableStateOf(prefs.bubbleEnabled) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Chat bubble over other apps", style = MaterialTheme.typography.bodyMedium)
                            Text("Talk to Claude while it works, and Pause or Stop it from anywhere.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = bubble, onCheckedChange = { on ->
                            bubble = on
                            prefs.bubbleEnabled = on
                            if (running) McpService.send(ctx, McpService.ACTION_SHOW_BUBBLE)
                        })
                    }
                    var notif by remember { mutableStateOf(prefs.notificationsAllowed) }
                    val scope = rememberCoroutineScope()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Let Claude read notifications", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = notif, onCheckedChange = { on ->
                            notif = on
                            prefs.notificationsAllowed = on
                            AppState.notificationsAllowed = on
                            if (running) scope.launch {
                                if (on) Notifications.ensureAccess(ctx) else Notifications.revokeAccess()
                            }
                        })
                    }
                }
            }

            // Activity
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Activity", style = MaterialTheme.typography.titleMedium)
                    if (state.activity.isEmpty()) Text("No tool calls yet.", style = MaterialTheme.typography.bodySmall)
                    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
                    state.activity.forEach { r ->
                        Text("${fmt.format(Date(r.atEpochMs))}  ${if (r.ok) "✓" else "✗"} ${r.tool} (${r.millis} ms)  ${r.summary.take(70)}",
                            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                            color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                    }
                }
            }

            TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide tunnel log" else "Show tunnel log") }
            if (showLog) {
                OutlinedButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Phone MCP tunnel log", state.tunnelLog.joinToString("\n")))
                }) { Text("Copy log") }
                Text(state.tunnelLog.joinToString("\n").ifEmpty { "(empty)" }, style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private fun qrBitmap(text: String, size: Int): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { i -> if (matrix.get(i % size, i / size)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}
