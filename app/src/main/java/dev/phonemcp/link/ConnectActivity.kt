package dev.phonemcp.link

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.phonemcp.AppState
import dev.phonemcp.McpService
import dev.phonemcp.Phase
import dev.phonemcp.policy.InputCheck
import dev.phonemcp.ui.Gutter
import dev.phonemcp.ui.OutlineButton
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.SolidButton

/**
 * Another app asks to control the phone, or to turn Phone MCP on again. It has to be opened with
 * startActivityForResult: only then does Android say which app is asking. The answer is RESULT_OK or RESULT_CANCELED.
 */
class ConnectActivity : ComponentActivity() {
    private var shownAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val pkg = callingPackage?.takeIf { it != packageName }
        val cert = pkg?.let { Links.certificate(this, it) }
        if (pkg == null || cert == null) return finish()
        val name = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg).take(40)
        val book = Links.book(this)
        val known = book.find(listOf(pkg to cert)) != null
        val on = AppState.ui.value.phase.let { it == Phase.RUNNING || it == Phase.STARTING }
        if (known && on) return done()

        // Nothing may be drawn over the question, to hide it or to trick the user into a tap.
        window.setHideOverlayWindows(true)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        shownAt = SystemClock.elapsedRealtime()
        fun allow() {
            if (SystemClock.elapsedRealtime() - shownAt < 600) return
            if (!known) book.add(LinkedApp(pkg, cert, name))
            if (!on) McpService.start(this, onlyThisPhone = true)
            done()
        }
        setContent {
            PhoneMcpTheme {
                Column(
                    Modifier.fillMaxSize().background(Palette.Bg).windowInsetsPadding(WindowInsets.safeDrawing)
                        .verticalScroll(rememberScrollState()).padding(horizontal = Gutter, vertical = 20.dp),
                ) {
                    Spacer(Modifier.height(48.dp))
                    Text(if (known) "Turn on Phone MCP?" else "Let $name control this phone?", style = MaterialTheme.typography.headlineLarge, color = Palette.Ink)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (known) "$name wants to use this phone. Phone MCP is off."
                        else "The AI you pick in $name will be able to see the screen, tap and type for you. What it sees is sent to that AI.\n\n" +
                            "Phone MCP asks you before it uses each app, and before buttons that look like send, buy or delete. It can miss some, so keep an eye on it.\n\n" +
                            "You can pause or stop it from the notification, and disconnect $name in Phone MCP.",
                        style = MaterialTheme.typography.bodyLarge, color = Palette.Ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(pkg, style = MaterialTheme.typography.bodySmall, color = Palette.Ink3)
                    Spacer(Modifier.height(32.dp))
                    SolidButton(if (known) "Turn on" else "Allow", modifier = Modifier.fillMaxWidth(), onClick = ::allow)
                    Spacer(Modifier.height(10.dp))
                    OutlineButton("Not now", modifier = Modifier.fillMaxWidth(), onClick = ::finish)
                }
            }
        }
    }

    private fun done() {
        setResult(RESULT_OK, Intent())
        finish()
    }

    // An extra layer: Phone MCP is on its own block list, so its input tools refuse to act here anyway.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = if (!InputCheck.isRealInput(ev.deviceId)) true else super.dispatchTouchEvent(ev)
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = if (!InputCheck.isRealInput(event.deviceId)) true else super.dispatchKeyEvent(event)
}
