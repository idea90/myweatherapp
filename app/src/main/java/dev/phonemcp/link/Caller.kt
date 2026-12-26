package dev.phonemcp.link

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The connected app on this phone (Hoppi, say) that a tool call comes from. Calls through a connector URL have
 * none: those are Claude's. [video]: its AI watches short clips of the screen instead of screenshots.
 */
class Caller(val pkg: String, val name: String, val video: Boolean = false) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Caller>
}

/** Who is asking, for prompts and labels the user reads. */
suspend fun callerName(): String = coroutineContext[Caller]?.name ?: "Claude"
