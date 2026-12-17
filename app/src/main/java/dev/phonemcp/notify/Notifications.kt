package dev.phonemcp.notify

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.phonemcp.device.RootShell
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

data class NotifInfo(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val ongoing: Boolean,
    val actions: List<String>,
)

object Notifications {
    private const val OWN_PKG = "dev.phonemcp"
    private const val LISTENER = "dev.phonemcp/dev.phonemcp.notify.NotifyListener"
    private const val MAX_TEXT = 500

    @Volatile
    internal var instance: NotifyListener? = null

    private val labels = ConcurrentHashMap<String, String>()

    val connected: Boolean get() = instance != null

    private fun active(svc: NotifyListener): List<StatusBarNotification> =
        try {
            svc.activeNotifications?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }

    private fun find(svc: NotifyListener, key: String): StatusBarNotification? =
        active(svc).firstOrNull { it.key == key }

    fun list(): List<NotifInfo> {
        val svc = instance ?: return emptyList()
        return active(svc)
            .filter { it.packageName != OWN_PKG }
            .mapNotNull { toInfo(svc, it) }
            .sortedByDescending { it.postedAt }
    }

    private fun toInfo(svc: NotifyListener, sbn: StatusBarNotification): NotifInfo? {
        val n = sbn.notification
        val extras = n.extras
        val title = (extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE))?.toString().orEmpty()
        val text = extractText(extras)
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0 && title.isEmpty() && text.isEmpty()) return null
        return NotifInfo(
            key = sbn.key,
            pkg = sbn.packageName,
            appLabel = labelFor(svc, sbn.packageName),
            title = title,
            text = text,
            postedAt = sbn.postTime,
            ongoing = sbn.isOngoing || !sbn.isClearable,
            actions = n.actions?.mapNotNull { it.title?.toString() } ?: emptyList(),
        )
    }

    @Suppress("DEPRECATION")
    private fun extractText(extras: Bundle): String {
        var body: String? = null
        try {
            val raw = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (raw != null && raw.isNotEmpty()) {
                val msgs = Notification.MessagingStyle.Message.getMessagesFromBundleArray(raw)
                body = msgs.takeLast(3).joinToString("\n") { m ->
                    val sender = m.senderPerson?.name?.toString() ?: m.sender?.toString()
                    val t = m.text?.toString().orEmpty()
                    if (sender.isNullOrEmpty()) t else "$sender: $t"
                }.ifEmpty { null }
            }
        } catch (e: Exception) {
            body = null
        }
        if (body == null) {
            body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        }
        val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        var out = body.orEmpty()
        if (!sub.isNullOrEmpty()) out = if (out.isEmpty()) "($sub)" else "$out ($sub)"
        return if (out.length > MAX_TEXT) out.substring(0, MAX_TEXT) else out
    }

    private fun labelFor(svc: NotifyListener, pkg: String): String =
        labels.getOrPut(pkg) {
            try {
                val pm = svc.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                pkg
            }
        }

    fun open(key: String): Boolean {
        val svc = instance ?: return false
        val sbn = find(svc, key) ?: return false
        val pi = sbn.notification.contentIntent ?: return false
        return try {
            val options: Bundle? = if (Build.VERSION.SDK_INT >= 34) {
                @Suppress("DEPRECATION")
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else null
            pi.send(svc.applicationContext, 0, null, null, null, null, options)
            if (sbn.notification.flags and Notification.FLAG_AUTO_CANCEL != 0 && sbn.isClearable) {
                try { svc.cancelNotification(key) } catch (e: Exception) { }
            }
            true
        } catch (e: PendingIntent.CanceledException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    fun dismiss(key: String): Boolean {
        val svc = instance ?: return false
        val sbn = find(svc, key) ?: return false
        if (!sbn.isClearable || sbn.isOngoing) return false
        return try {
            svc.cancelNotification(key)
            true
        } catch (e: Exception) {
            false
        }
    }

    suspend fun ensureAccess(context: Context): Boolean {
        if (connected) return true
        RootShell.exec("cmd notification allow_listener ${RootShell.quote(LISTENER)}")
        try {
            NotificationListenerService.requestRebind(ComponentName(context, NotifyListener::class.java))
        } catch (e: Exception) {
        }
        var waited = 0
        while (!connected && waited < 5_000) {
            delay(200)
            waited += 200
        }
        return connected
    }

    suspend fun revokeAccess() {
        RootShell.exec("cmd notification disallow_listener ${RootShell.quote(LISTENER)}")
    }
}
