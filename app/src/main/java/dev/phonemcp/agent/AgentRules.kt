package dev.phonemcp.agent

/** Plain rules for sub-agents, kept apart from Android code so they can be tested on their own. */
object AgentRules {
    /** An agent nobody has used for this long is closed: its Claude session most likely ended without stopping it. */
    const val IDLE_MS = 15 * 60_000L

    /** Names of agents to close for being idle: not used for [limit] ms and with no call running now. */
    fun idle(now: Long, lastUsed: Map<String, Long>, busy: Map<String, Int>, limit: Long = IDLE_MS): List<String> =
        lastUsed.filter { (name, at) -> (busy[name] ?: 0) <= 0 && now - at >= limit }.keys.sorted()

    /**
     * Whether `dumpsys activity activities` lists a task of [pkg] on [display]. A task line names its app
     * as `A=<uid>:<affinity>` or `I=<component>`; the package must match whole (Chrome is not Chrome Beta).
     */
    /** The app of the top task on [display] in `dumpsys activity activities`, or null if there is none. */
    fun topTask(dump: String, display: Int): String? {
        val displayRe = Regex("""^Display #$display(?!\d)""")
        var here = false
        for (raw in dump.lines()) {
            val line = raw.trim()
            if (line.startsWith("Display #")) { if (here) return null; here = displayRe.containsMatchIn(line); continue }
            if (!here || !line.startsWith("* Task{")) continue
            Regex("""(?:^|[\s{])I=([\w.]+)/""").find(line)?.let { return it.groupValues[1] }
            Regex("""(?:^|[\s{])A=(?:\d+:)?([\w.]+)""").find(line)?.let { return it.groupValues[1] }
        }
        return null
    }

    fun hasTask(dump: String, display: Int, pkg: String): Boolean {
        val pkgRe = Regex("""(?:^|[\s{])[AI]=(?:\d+:)?${Regex.escape(pkg)}(?![\w.])""")
        val displayRe = Regex("""^Display #$display(?!\d)""")
        var here = false
        for (raw in dump.lines()) {
            val line = raw.trim()
            if (line.startsWith("Display #")) { here = displayRe.containsMatchIn(line); continue }
            if (here && line.startsWith("* Task{") && pkgRe.containsMatchIn(line)) return true
        }
        return false
    }
}
