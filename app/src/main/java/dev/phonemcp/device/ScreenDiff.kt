package dev.phonemcp.device

/**
 * A short text account of what an action changed on screen, from the UI tree labels before and after,
 * so Claude often doesn't need a screenshot to check. Pure Kotlin, unit tested.
 */
object ScreenDiff {
    /**
     * [before] null means there was no earlier look at this screen. Returns null when there is nothing
     * useful to say (no readable text before or after).
     */
    fun summarize(before: List<String>?, after: List<String>, appBefore: String?, appAfter: String?, maxNew: Int = 12): String? {
        val parts = ArrayList<String>()
        if (appAfter != null && appBefore != null && appAfter != appBefore) parts += "App now in front: $appAfter."
        val clean = after.map { it.replace('\n', ' ').trim().take(80) }.filter { it.isNotEmpty() }
        if (before == null) {
            if (clean.isEmpty()) return parts.joinToString(" ").ifEmpty { null }
            parts += "Screen shows: " + clean.distinct().take(maxNew).joinToString(" | ") { "\"$it\"" } +
                if (clean.distinct().size > maxNew) " …" else ""
            return parts.joinToString(" ")
        }
        val old = before.map { it.replace('\n', ' ').trim().take(80) }.filter { it.isNotEmpty() }
        val oldSet = old.toSet(); val newSet = clean.toSet()
        val appeared = clean.distinct().filter { it !in oldSet }
        val gone = old.distinct().count { it !in newSet }
        when {
            clean.isEmpty() && old.isEmpty() -> {}
            appeared.isEmpty() && gone == 0 -> parts += "No text on screen changed (look again if you expected a change; some apps draw without text)."
            else -> {
                if (appeared.isNotEmpty()) parts += "New on screen: " + appeared.take(maxNew).joinToString(" | ") { "\"$it\"" } +
                    (if (appeared.size > maxNew) " and ${appeared.size - maxNew} more" else "") + "."
                if (gone > 0) parts += "$gone earlier item(s) gone."
            }
        }
        return parts.joinToString(" ").ifEmpty { null }
    }
}
