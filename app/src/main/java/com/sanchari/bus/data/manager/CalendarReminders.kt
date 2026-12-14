package com.sanchari.bus.data.manager

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import com.sanchari.bus.R
import com.sanchari.bus.data.local.RecordsStore
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.ui.activity.CalendarActivity
import com.sanchari.bus.ui.activity.DiaryEditorActivity
import com.sanchari.bus.ui.activity.RecordsBaseActivity

object CalendarReminders {
    const val CHANNEL = "calendar_reminders"
    const val ACTION_FIRE = "com.sanchari.bus.CALENDAR_REMINDER"
    const val EXTRA_TRIGGER = "trigger"

    fun notificationsAllowed(context: Context): Boolean {
        ensureChannel(context)
        return (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 26 || context.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
    }

    fun exactAlarmsAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun available(context: Context) = notificationsAllowed(context) && exactAlarmsAllowed(context)

    /** Call on IO while holding RecordsAccess.mutex. Returns false if reminders are blocked. */
    fun reconcile(context: Context, store: RecordsStore, now: Long = System.currentTimeMillis()): Boolean {
        val manager = context.getSystemService(AlarmManager::class.java)
        val pending = alarmIntent(context, 0)
        manager.cancel(pending)
        val records = store.exportDocument(now).records
        val byId = records.associateBy { it.id }
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.notification.extras.containsKey("calendar_updated_at") }
            .forEach { posted ->
                val record = byId[posted.tag]
                if (record == null || record.deleted ||
                    record.updatedAt != posted.notification.extras.getLong("calendar_updated_at")) {
                    cancelNotification(context, posted.tag)
                }
            }
        if (!available(context)) return false
        val next = ReminderSchedule.next(records, now).firstOrNull() ?: return true
        return try {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at, alarmIntent(context, next.at))
            true
        } catch (_: SecurityException) {
            // Exact-alarm access can be revoked between checking and scheduling.
            false
        }
    }

    fun deliver(context: Context, store: RecordsStore, trigger: Long, now: Long = System.currentTimeMillis()) {
        if (trigger <= 0 || trigger > now || !notificationsAllowed(context)) return
        val records = store.exportDocument(now).records
        val byId = records.associateBy { it.id }
        val preferences = context.getSharedPreferences("CalendarReminderDelivery", Context.MODE_PRIVATE)
        val last = preferences.getLong("last_trigger", 0)
        var after = if (last in trigger..now) last else trigger - 1
        // A delayed idle-mode alarm must also deliver notes that became due while waiting.
        while (true) {
            val due = ReminderSchedule.next(records, after)
            val at = due.firstOrNull()?.at ?: break
            if (at > now) break
            due.forEach { event -> byId[event.recordId]?.let { notify(context, it, event) } }
            check(preferences.edit().putLong("last_trigger", at).commit())
            after = at
        }
    }

    fun cancelNotification(context: Context, id: String) {
        NotificationManagerCompat.from(context).cancel(id, 0)
    }

    private fun alarmIntent(context: Context, trigger: Long): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, CalendarReminderReceiver::class.java)
            .setAction(ACTION_FIRE).putExtra(EXTRA_TRIGGER, trigger),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.calendar_reminder_channel), NotificationManager.IMPORTANCE_HIGH)
                    .apply { lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE }
            )
        }
    }

    private fun notify(context: Context, record: CalendarRecord, event: RecordReminderEvent) {
        val calendar = Intent(context, CalendarActivity::class.java)
            .putExtra(RecordsBaseActivity.EXTRA_DATE, event.date.toString())
        val editor = Intent(context, DiaryEditorActivity::class.java)
            .setData(Uri.parse("sanchari:calendar/${event.key}"))
            .putExtra(RecordsBaseActivity.EXTRA_RECORD_ID, record.id)
            .putExtra(RecordsBaseActivity.EXTRA_DATE, event.date.toString())
        val content = TaskStackBuilder.create(context).addNextIntentWithParentStack(calendar).apply {
            if (record.type == RecordTypes.DIARY) addNextIntent(editor)
        }.getPendingIntent(event.key.hashCode(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val public = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_calendar).setContentTitle(context.getString(R.string.calendar_reminder_channel)).build()
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_calendar)
            .setContentTitle(record.title.ifBlank { context.getString(R.string.calendar_reminder_channel) })
            .setContentText(record.notes.ifBlank { event.date.toString() })
            .setStyle(NotificationCompat.BigTextStyle().bigText(record.notes))
            .setContentIntent(content).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_SOUND)
            .addExtras(Bundle().apply { putLong("calendar_updated_at", record.updatedAt) })
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public).build()
        try {
            NotificationManagerCompat.from(context).notify(record.id, 0, notification)
        } catch (_: SecurityException) {
            // A revocation racing delivery is reflected by the Calendar access warning.
        }
    }
}
