package dev.phonemcp.a11y

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/** Read-only accessibility service. It never performs actions or gestures. */
class PhoneA11yService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        dev.phonemcp.agent.AgentWindow.serviceChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        events.tryEmit(Unit)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        dev.phonemcp.agent.AgentWindow.serviceChanged()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        dev.phonemcp.agent.AgentWindow.serviceChanged()
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: PhoneA11yService? = null
            internal set
        val events = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
            extraBufferCapacity = 64,
            onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
        )
    }
}
