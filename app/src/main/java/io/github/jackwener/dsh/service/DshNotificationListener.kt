package io.github.jackwener.dsh.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.jackwener.dsh.core.trigger.TriggerEvents
import io.github.jackwener.dsh.core.privacy.hidesVerificationCode

/** Notification reading (whitelisted apps) + notification triggers + media session access. */
class DshNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.notification.hidesVerificationCode()) return
        val extras = sbn.notification.extras
        TriggerEvents.notificationPosted(
            sbn.packageName,
            extras.getCharSequence("android.title")?.toString() ?: "",
            (extras.getCharSequence("android.bigText") ?: extras.getCharSequence("android.text"))?.toString() ?: "",
        )
    }

    companion object {
        @Volatile var instance: DshNotificationListener? = null
            private set
    }
}
