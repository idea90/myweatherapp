package dev.phonemcp.activity

import android.content.Context
import dev.phonemcp.mcp.ToolCallRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The saved activity log for the app: entries come from the MCP handler after each call, thumbnails
 * from the tools a moment after each action. A thumbnail can arrive before or after its entry, so it
 * is matched by tool name and start time.
 */
object ActivityLog {
    @Volatile private var store: ActivityStore? = null
    /** Bumped on every change, so the activity screen can reload. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    /** The user's setting: save thumbnails. */
    @Volatile var thumbnailsEnabled = true

    private class Recent(val id: Long, val tool: String, val at: Long)
    private class Pending(val tool: String, val startedAt: Long, val jpeg: ByteArray, val received: Long)
    private val recent = ArrayDeque<Recent>()
    private val pending = ArrayList<Pending>()

    fun init(context: Context): ActivityStore =
        store ?: synchronized(this) { store ?: ActivityStore(java.io.File(context.filesDir, "activity")).also { store = it } }

    fun record(r: ToolCallRecord) {
        val s = store ?: return
        // Only the first line is saved: later lines can be content (clipboard text, file or command output).
        val id = s.add(r.tool, r.ok, r.millis, r.atEpochMs, r.summary.lineSequence().firstOrNull().orEmpty())
        synchronized(this) {
            recent.addLast(Recent(id, r.tool, r.atEpochMs))
            while (recent.size > 20) recent.removeFirst()
            val now = System.currentTimeMillis()
            pending.removeAll { now - it.received > 30_000 }
            pending.firstOrNull { matches(it.tool, it.startedAt, r.tool, r.atEpochMs) }?.let { p ->
                pending.remove(p)
                s.attachThumbnail(id, p.jpeg)
            }
        }
        _version.value++
    }

    /** [startedAt]: when the tool call began, as the tools saw it. */
    fun thumbnail(tool: String, startedAt: Long, jpeg: ByteArray) {
        if (!thumbnailsEnabled) return
        val s = store ?: return
        synchronized(this) {
            val hit = recent.lastOrNull { matches(tool, startedAt, it.tool, it.at) }
            if (hit != null) s.attachThumbnail(hit.id, jpeg)
            else pending += Pending(tool, startedAt, jpeg, System.currentTimeMillis())
        }
        _version.value++
    }

    private fun matches(tool: String, startedAt: Long, entryTool: String, entryAt: Long) =
        tool == entryTool && startedAt - entryAt in -100L..2_000L

    fun clear() {
        store?.clear()
        synchronized(this) { recent.clear(); pending.clear() }
        _version.value++
    }
}
