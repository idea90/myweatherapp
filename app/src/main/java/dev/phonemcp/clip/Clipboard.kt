package dev.phonemcp.clip

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the clipboard held. [sensitive]: the app that copied it marked it as private (a password, say). */
class ClipContent(val text: String?, val sensitive: Boolean, val hasNonText: Boolean)

/**
 * The clipboard. Writing works from the background; reading doesn't (Android 10+ only lets the app in
 * front, or the keyboard, read it), so [read] opens an invisible window of Phone MCP's for a moment,
 * reads once it has focus, and closes it.
 */
object Clipboard {
    @Volatile private var waiting: CompletableDeferred<ClipContent?>? = null

    suspend fun write(context: Context, text: String) = withContext(Dispatchers.Main) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phone MCP", text))
    }

    /** Null when the invisible window couldn't get focus in time. */
    suspend fun read(context: Context, timeoutMs: Long = 4_000): ClipContent? {
        val d = CompletableDeferred<ClipContent?>()
        waiting?.complete(null)
        waiting = d
        withContext(Dispatchers.Main) {
            context.startActivity(Intent(context, ClipboardActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        }
        return try { withTimeoutOrNull(timeoutMs) { d.await() } } finally { if (waiting === d) waiting = null }
    }

    internal fun deliver(context: Context) {
        val d = waiting ?: return
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip
        if (clip == null || clip.itemCount == 0) { d.complete(ClipContent(null, false, false)); return }
        val extras = clip.description.extras
        val sensitive = extras?.getBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE") == true
        val sb = StringBuilder()
        var nonText = false
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val t = item.text
            if (t != null) { if (sb.isNotEmpty()) sb.append('\n'); sb.append(t) } else nonText = true
        }
        d.complete(ClipContent(if (sb.isEmpty()) null else sb.toString(), sensitive, nonText))
    }
}

/** Invisible, so the user sees at most a flicker. Reads the clipboard once it has focus, then closes. */
class ClipboardActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        runCatching { Clipboard.deliver(this) }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}
