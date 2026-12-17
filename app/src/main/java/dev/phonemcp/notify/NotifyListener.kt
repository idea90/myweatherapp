package dev.phonemcp.notify

import android.service.notification.NotificationListenerService

/** Bound by the system once notification access is granted. State lives in [Notifications]. */
class NotifyListener : NotificationListenerService() {
    override fun onListenerConnected() {
        Notifications.instance = this
    }

    override fun onListenerDisconnected() {
        if (Notifications.instance === this) Notifications.instance = null
    }

    override fun onDestroy() {
        if (Notifications.instance === this) Notifications.instance = null
        super.onDestroy()
    }
}
