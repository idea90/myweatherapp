package dev.phonemcp.policy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

enum class Decision { ALLOW_ONCE, ALLOW_SESSION, DENY }

data class ApprovalRequest(
    val id: Long,
    val title: String,
    val detail: String,
    val sessionKey: String?,
    val createdAt: Long,
    /** The sub-agent that asked, or null for the main Claude. */
    val agent: String? = null,
    /** Claude, or the connected app whose AI is asking. */
    val who: String = "Claude",
)

object Approvals {
    private const val EXPIRY_MS = 2 * 60_000L
    private const val LATE_MS = 2 * 60_000L
    private const val CHANNEL_ID = "approvals"
    private const val NOTIF_ID = 42

    private class Entry(val req: ApprovalRequest, val key: String, val deferred: CompletableDeferred<Decision>) {
        var waiters = 0
    }
    private class Late(val decision: Decision, val at: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val queue = ArrayList<Entry>()
    private val sessionGrants = HashSet<String>()
    private val late = HashMap<String, Late>()
    private var nextId = 1L

    private val _pending = MutableStateFlow<ApprovalRequest?>(null)
    val pending: StateFlow<ApprovalRequest?> = _pending

    /** Every open request, oldest first (the agents window answers its agents' requests from here). */
    private val _requests = MutableStateFlow<List<ApprovalRequest>>(emptyList())
    val requests: StateFlow<List<ApprovalRequest>> = _requests

    fun isGrantedForSession(sessionKey: String): Boolean = synchronized(lock) { sessionKey in sessionGrants }

    fun clearSession() {
        val toCancel: List<Entry>
        synchronized(lock) {
            sessionGrants.clear()
            late.clear()
            toCancel = ArrayList(queue)
            queue.clear()
            _pending.value = null
            _requests.value = emptyList()
        }
        toCancel.forEach { it.deferred.cancel() }
        appContext?.let { cancelNotification(it) }
    }

    @Volatile private var appContext: Context? = null

    suspend fun request(
        context: Context,
        title: String,
        detail: String,
        sessionKey: String?,
        waitMs: Long = 25_000,
    ): Decision? {
        val app = context.applicationContext
        appContext = app
        val agent = kotlin.coroutines.coroutineContext[dev.phonemcp.agent.AgentCall]?.name
        val who = dev.phonemcp.link.callerName()
        // Each agent gets its own prompt: one "Allow once" must not also let another agent (on a screen the
        // user can't see) go ahead with the same request.
        val key = (sessionKey ?: (title + "\n" + detail)) + "\u0001" + (agent ?: "")
        val now = SystemClock.elapsedRealtime()
        var created = false
        val entry: Entry
        synchronized(lock) {
            if (sessionKey != null && sessionKey in sessionGrants) return Decision.ALLOW_SESSION
            late.entries.removeAll { now - it.value.at > LATE_MS }
            late.remove(key)?.let { return it.decision }
            val existing = queue.firstOrNull { it.key == key }
            if (existing != null) {
                entry = existing
            } else {
                val req = ApprovalRequest(nextId++, title, detail, sessionKey, now, agent, who)
                entry = Entry(req, key, CompletableDeferred())
                queue.add(entry)
                created = true
                updatePendingLocked()
            }
            entry.waiters++
        }
        if (created) {
            show(app, entry)
            scope.launch {
                delay(EXPIRY_MS)
                val removed = synchronized(lock) {
                    val r = queue.remove(entry)
                    if (r) updatePendingLocked()
                    r
                }
                if (removed) {
                    entry.deferred.cancel()
                    afterChange()
                }
            }
        }
        val result = try {
            withTimeoutOrNull(waitMs) { entry.deferred.await() }
        } catch (e: CancellationException) {
            if (entry.deferred.isCancelled) null else {
                synchronized(lock) { entry.waiters-- }
                throw e
            }
        }
        synchronized(lock) {
            entry.waiters--
            if (result != null) return result
            // Answer may have raced in just after the timeout.
            if (entry.deferred.isCompleted && !entry.deferred.isCancelled) {
                late.remove(key)
                return entry.deferred.getCompleted()
            }
        }
        return null
    }

    /** Brings the open prompt back, if the user left it for another app. */
    fun showAgain() {
        val app = appContext ?: return
        synchronized(lock) { queue.firstOrNull() }?.let { show(app, it) }
    }

    fun decide(id: Long, decision: Decision) {
        val entry: Entry
        synchronized(lock) {
            entry = queue.firstOrNull { it.req.id == id } ?: return
            queue.remove(entry)
            if (decision == Decision.ALLOW_SESSION) entry.req.sessionKey?.let { sessionGrants.add(it) }
            // No one waiting any more: keep the answer for the next identical request.
            if (entry.waiters <= 0) late[entry.key] = Late(decision, SystemClock.elapsedRealtime())
            entry.deferred.complete(decision)
            updatePendingLocked()
        }
        afterChange()
    }

    private fun updatePendingLocked() {
        _pending.value = queue.firstOrNull()?.req
        _requests.value = queue.map { it.req }
    }

    private fun afterChange() {
        val app = appContext ?: return
        val next = _pending.value
        if (next == null) cancelNotification(app) else {
            // Show the next one in queue.
            synchronized(lock) { queue.firstOrNull() }?.let { show(app, it) }
        }
    }

    private fun intentFor(context: Context) = Intent(context, ApprovalActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun show(context: Context, entry: Entry) {
        try {
            context.startActivity(intentFor(context))
        } catch (_: Throwable) {
        }
        try {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Approvals", NotificationManager.IMPORTANCE_HIGH)
            )
            val pi = PendingIntent.getActivity(
                context, 0, intentFor(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(dev.phonemcp.R.drawable.ic_stat)
                .setContentTitle("${entry.req.who} is asking for permission")
                .setContentText(entry.req.title)
                .setContentIntent(pi)
                .setAutoCancel(false)
                .build()
            nm.notify(NOTIF_ID, n)
        } catch (_: Throwable) {
        }
    }

    private fun cancelNotification(context: Context) {
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        } catch (_: Throwable) {
        }
    }
}
