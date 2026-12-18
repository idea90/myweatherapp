package dev.phonemcp.policy

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.phonemcp.R
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.PillButton

/**
 * Extra layer only: drops events from virtual devices (e.g. `input keyevent`, which uses the virtual
 * keyboard). It can't catch everything: `input tap` reuses the real touchscreen's device id, and root
 * can write to the touchscreen directly. The real protection is in PhoneTools: while an approval is
 * showing, every input tool on the main screen is refused, and this app is on the hard block list.
 */
internal object InputCheck {
    fun isRealInput(deviceId: Int): Boolean {
        if (deviceId <= 0) return false
        val dev = InputDevice.getDevice(deviceId) ?: return false
        return !dev.isVirtual
    }
}

class ApprovalActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Deliberately not shown over the lock screen: approving needs an unlocked phone.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            PhoneMcpTheme {
                Box(Modifier.fillMaxSize().background(Palette.Bg)) {
                    ApprovalContent(onEmpty = { finish() })
                }
            }
        }
    }

    // Security: drop every injected event so Claude cannot press the buttons.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        if (!InputCheck.isRealInput(ev.deviceId)) true else super.dispatchTouchEvent(ev)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        if (!InputCheck.isRealInput(event.deviceId)) true else super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean =
        if (!InputCheck.isRealInput(ev.deviceId)) true else super.dispatchGenericMotionEvent(ev)

    companion object {
        fun launch(context: Context) {
            try {
                context.startActivity(
                    Intent(context, ApprovalActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (_: Throwable) {
            }
        }
    }
}

@Composable
private fun ApprovalContent(onEmpty: () -> Unit) {
    val req by Approvals.pending.collectAsState()
    BackHandler(enabled = true) { /* user must choose */ }
    val r = req
    if (r == null) {
        LaunchedEffect(Unit) { onEmpty() }
        return
    }
    // Time the current request was first shown on this screen.
    val shownAt = remember(r.id) { SystemClock.elapsedRealtime() }
    fun ready() = SystemClock.elapsedRealtime() - shownAt >= 600

    Canvas(Modifier.fillMaxWidth().height(420.dp)) {
        drawRect(Brush.radialGradient(
            0f to Palette.Orange.copy(alpha = 0.22f), 0.6f to Palette.OrangeDeep.copy(alpha = 0.05f), 1f to Color.Transparent,
            center = Offset(size.width / 2, size.height * 0.38f), radius = size.width * 0.8f,
        ))
    }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(56.dp))
        Box(
            Modifier.size(84.dp).clip(RoundedCornerShape(28.dp))
                .background(Brush.linearGradient(listOf(Palette.OrangeBright, Palette.OrangeDeep))),
            contentAlignment = Alignment.Center,
        ) { Ic(R.drawable.ic_shield_lock, Color(0xFF1A0D05), 44.dp) }
        Spacer(Modifier.height(22.dp))
        Text("CLAUDE IS ASKING", style = MaterialTheme.typography.labelSmall, color = Palette.Orange)
        Spacer(Modifier.height(8.dp))
        Text(r.title, style = MaterialTheme.typography.headlineLarge, color = Palette.Text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        Text(
            r.detail, style = MaterialTheme.typography.bodyLarge, color = Palette.TextMuted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.Surface)
                .border(1.dp, Palette.Line, RoundedCornerShape(20.dp)).padding(18.dp),
        )
        Spacer(Modifier.height(28.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Allow once", primary = true, icon = R.drawable.ic_check_circle, modifier = Modifier.fillMaxWidth(),
                onClick = { if (ready()) Approvals.decide(r.id, Decision.ALLOW_ONCE) })
            if (r.sessionKey != null) {
                PillButton("Allow until Phone MCP stops", icon = R.drawable.ic_schedule, modifier = Modifier.fillMaxWidth(),
                    onClick = { if (ready()) Approvals.decide(r.id, Decision.ALLOW_SESSION) })
            }
            PillButton("Deny", danger = true, icon = R.drawable.ic_close, modifier = Modifier.fillMaxWidth(),
                onClick = { if (ready()) Approvals.decide(r.id, Decision.DENY) })
        }
        Spacer(Modifier.height(18.dp))
        Text("Claude can't press these buttons: while this is showing, it can't tap or type on the main screen.",
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint, textAlign = TextAlign.Center)
    }
}
