package dev.phonemcp.policy

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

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
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) {
                Surface(modifier = Modifier.fillMaxSize()) {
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
        androidx.compose.runtime.LaunchedEffect(Unit) { onEmpty() }
        return
    }
    // Time the current request was first shown on this screen.
    val shownAt = androidx.compose.runtime.remember(r.id) { SystemClock.elapsedRealtime() }
    fun ready() = SystemClock.elapsedRealtime() - shownAt >= 600

    Column(
        Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(r.title, style = MaterialTheme.typography.headlineMedium)
        Text(r.detail, style = MaterialTheme.typography.bodyLarge)
        Text(
            "Claude can't press these buttons.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { if (ready()) Approvals.decide(r.id, Decision.DENY) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Deny") }
        Button(
            onClick = { if (ready()) Approvals.decide(r.id, Decision.ALLOW_ONCE) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Allow once") }
        if (r.sessionKey != null) {
            Button(
                onClick = { if (ready()) Approvals.decide(r.id, Decision.ALLOW_SESSION) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Allow for this session") }
        }
    }
}
