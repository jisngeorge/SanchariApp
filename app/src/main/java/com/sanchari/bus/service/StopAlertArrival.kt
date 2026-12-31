package com.sanchari.bus.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.sanchari.bus.R
import com.sanchari.bus.ui.activity.StopAlertActivity

/**
 * Arrival alarm delivered as a standard high-priority notification, so no foreground service
 * remains after the destination is reached. On Android 8+ the sound repeats (insistent) until
 * the user dismisses or taps it, opens the notification shade, or the timeout removes it.
 */
object StopAlertArrival {
    const val ACTION_DISMISS = "com.sanchari.bus.STOP_ALERT_DISMISS"
    const val NOTIFICATION_ID = 7002
    const val TEST_NOTIFICATION_ID = 7003
    const val TIMEOUT_MILLIS = 5 * 60_000L
    const val CHANNEL = "stop_alert_arrival"
    private const val LEGACY_CHANNEL = "stop_alert_alarm"
    private val VIBRATION = longArrayOf(0, 500, 500, 500, 1500)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(LEGACY_CHANNEL)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,
            context.getString(R.string.stop_alert_channel_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(alarmTone(), AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            enableVibration(true)
            vibrationPattern = VIBRATION
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }

    fun channelEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 26) return true
        ensureChannel(context)
        return context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun show(context: Context, destinationName: String, sessionId: String) {
        notify(context, NOTIFICATION_ID, context.getString(R.string.stop_alert_prepare), destinationName,
            sessionId, insistent = true)
    }

    fun showTest(context: Context) {
        notify(context, TEST_NOTIFICATION_ID, context.getString(R.string.stop_alert_test),
            context.getString(R.string.stop_alert_title), null, insistent = false)
    }

    fun cancelTest(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(TEST_NOTIFICATION_ID)
    }

    fun dismiss(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun isShowing(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIFICATION_ID }

    private fun notify(
        context: Context,
        id: Int,
        title: String,
        text: String,
        sessionId: String?,
        insistent: Boolean
    ) {
        ensureChannel(context)
        val open = PendingIntent.getActivity(context, id, Intent(context, StopAlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val public = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stop_alert)
            .setContentTitle(context.getString(R.string.stop_alert_title)).build()
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stop_alert)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(open).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setSound(alarmTone(), AudioManager.STREAM_ALARM)
            .setVibrate(VIBRATION)
            .setTimeoutAfter(TIMEOUT_MILLIS)
        if (sessionId != null) {
            val dismiss = Intent(context, StopAlertActionReceiver::class.java).setAction(ACTION_DISMISS)
                .setData(Uri.parse("sanchari:stop-alert-dismiss/$sessionId"))
            builder.addAction(0, context.getString(R.string.stop_alert_dismiss), PendingIntent.getBroadcast(
                context, 0, dismiss, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        val notification = builder.build()
        // Below Android 8 there is no notification timeout, so the sound plays once there.
        if (insistent && Build.VERSION.SDK_INT >= 26) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        context.getSystemService(NotificationManager::class.java).notify(id, notification)
    }

    private fun alarmTone(): Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
}
