package dev.phonemcp.link

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import dev.phonemcp.AppState
import dev.phonemcp.Phase

/**
 * How a connected app on this phone finds the server: it binds this service and sends [ASK], and gets a [Bundle] back.
 * Android says which app sent each message, so there is nothing for an app to copy, store or leak.
 *
 *  - `version` Int, 1
 *  - `state` String: `not_connected` (open [ConnectActivity] first), `stopped` (open it to turn Phone MCP on),
 *    `starting`, `paused` (the user has to tap Resume) or `running`
 *  - `message` String: what went wrong, while stopped by a problem
 *  - `url` and `token` String, with `paused` and `running`: MCP over HTTP with `Authorization: Bearer <token>`.
 *    Add `?view=video` for an AI that can watch video. The token replaces the one before it.
 */
class LinkService : Service() {
    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val to = msg.replyTo ?: return
            if (msg.what != ASK) return
            try {
                to.send(Message.obtain(null, ASK, msg.arg1, 0).apply { data = answer(msg.sendingUid) })
            } catch (_: RemoteException) {
                // The app is gone.
            }
        }
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun answer(uid: Int) = Bundle().apply {
        putInt("version", 1)
        val app = Links.appOf(this@LinkService, uid)
        if (app == null) {
            putString("state", "not_connected")
            return@apply
        }
        val now = AppState.ui.value
        val access = Links.book(this@LinkService).issue(app)
        putString("state", when {
            access != null -> if (now.paused) "paused" else "running"
            now.phase == Phase.STARTING -> "starting"
            else -> "stopped"
        })
        if (access == null && now.phase == Phase.ERROR) putString("message", now.status)
        access?.let { (url, token) -> putString("url", url); putString("token", token) }
    }

    companion object {
        const val ASK = 1
    }
}
