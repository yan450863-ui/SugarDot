package io.github.jackwener.dsh.core.mainchat

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.session.MainConversation
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal enum class ReminderState { NONE, SCHEDULED, APPROXIMATE, BLOCKED, PAST, DELIVERED }

internal object ChatReminder {
    val pendingRecord = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    private const val CHANNEL = "private_chat_reminders"
    private const val FIRE = "io.github.jackwener.dsh.mainchat.FIRE"
    const val EXTRA_RECORD = "main_chat_record"
    private const val TIME = "when"

    fun validId(id: String?): String? =
        id?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }

    private fun alarmIntent(context: Context, id: String) =
        Intent(context, ChatReminderReceiver::class.java).setAction(FIRE)
            .setData(Uri.Builder().scheme("sugardot-chat-alarm").authority("record").appendPath(id).build())

    private fun notifications(context: Context) = context.getSystemService(NotificationManager::class.java)
    private fun hasNotifications(context: Context): Boolean = notifications(context).let { manager ->
        manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun state(context: Context, record: ChatRecord): ReminderState {
        val time = record.draft.reminderAt() ?: return ReminderState.NONE
        if (record.deliveredAt != null) return ReminderState.DELIVERED
        if (time <= System.currentTimeMillis()) return ReminderState.PAST
        val planned = PendingIntent.getBroadcast(context, 0, alarmIntent(context, record.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
        if (!hasNotifications(context) || planned == null) return ReminderState.BLOCKED
        val exact = context.getSystemService(AlarmManager::class.java).let {
            Build.VERSION.SDK_INT < 31 || it.canScheduleExactAlarms()
        }
        return if (exact) ReminderState.SCHEDULED else ReminderState.APPROXIMATE
    }

    fun schedule(context: Context, record: ChatRecord): ReminderState {
        val at = record.draft.reminderAt() ?: return ReminderState.NONE
        if (record.deliveredAt != null || at <= System.currentTimeMillis()) return state(context, record)
        if (!hasNotifications(context)) return ReminderState.BLOCKED
        val alarm = context.getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(context, 0, alarmIntent(context, record.id).putExtra(TIME, at),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return try {
            if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
                try {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
                    return ReminderState.SCHEDULED
                } catch (_: SecurityException) { /* Permission can change between check and submit. */ }
            }
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            ReminderState.APPROXIMATE
        } catch (_: RuntimeException) {
            pending.cancel()
            ReminderState.BLOCKED
        }
    }

    fun cancel(context: Context, id: String) {
        PendingIntent.getBroadcast(context, 0, alarmIntent(context, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let {
            context.getSystemService(AlarmManager::class.java).cancel(it)
            it.cancel()
        }
        notifications(context).cancel(id, 0)
    }

    fun deliver(context: Context, id: String): Boolean = try {
        val manager = notifications(context)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.chat_reminder_title),
            NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        if (!hasNotifications(context)) false else {
            val open = Intent(context, MainActivity::class.java)
                .setAction("io.github.jackwener.dsh.mainchat.SHOW.$id")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_RECORD, id)
            val content = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.notify(id, 0, Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(context.getString(R.string.chat_reminder_title))
                .setContentText(context.getString(R.string.chat_reminder_open))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true).setContentIntent(content).build())
            true
        }
    } catch (_: RuntimeException) { false }

    fun dispatch(context: Context, intent: Intent, finish: () -> Unit) {
        val alarm = intent.action == FIRE
        val recovery = intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
        val id = validId(intent.data?.lastPathSegment)
        if (!recovery && (!alarm || id == null)) { finish(); return }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ChatRecords.alarm(context, if (alarm) id else null, intent.getLongExtra(TIME, -1))
            } catch (_: Exception) {
                // Never log private record contents. Reconciliation runs on the next foreground entry.
            } finally { finish() }
        }
    }
}

class ChatReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        ChatReminder.dispatch(context.applicationContext, intent, pending::finish)
    }
}
