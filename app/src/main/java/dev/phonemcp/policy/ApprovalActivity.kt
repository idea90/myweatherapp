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
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.dp
import dev.phonemcp.ui.Dot
import dev.phonemcp.ui.Gutter
import dev.phonemcp.ui.OutlineButton
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.SolidButton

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

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(horizontal = Gutter, vertical = 20.dp),
    ) {
        Spacer(Modifier.height(48.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.tertiaryContainer))
            Spacer(Modifier.width(14.dp))
            Text(if (r.agent != null) "${r.agent} is asking" else "${r.who} is asking", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.tertiary)
        }
        Spacer(Modifier.height(12.dp))
        Text(r.title, style = MaterialTheme.typography.headlineLarge, color = Palette.Ink)
        Spacer(Modifier.height(12.dp))
        Text(r.detail, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink2)
        Spacer(Modifier.height(32.dp))
        SolidButton(if (r.sessionKey != null) "Allow this step only" else "Allow once", modifier = Modifier.fillMaxWidth(),
            onClick = { if (ready()) Approvals.decide(r.id, Decision.ALLOW_ONCE) })
        if (r.sessionKey != null) {
            Spacer(Modifier.height(10.dp))
            OutlineButton("Allow until Phone MCP stops", modifier = Modifier.fillMaxWidth(),
                onClick = { if (ready()) Approvals.decide(r.id, Decision.ALLOW_SESSION) })
        }
        Spacer(Modifier.height(10.dp))
        OutlineButton("Deny", color = Palette.Red, modifier = Modifier.fillMaxWidth(),
            onClick = { if (ready()) Approvals.decide(r.id, Decision.DENY) })
        Spacer(Modifier.height(20.dp))
        Text("${r.who} can't press these buttons. While this is on screen, its taps and typing on the main screen are refused.",
            style = MaterialTheme.typography.bodySmall, color = Palette.Ink3)
    }
}
