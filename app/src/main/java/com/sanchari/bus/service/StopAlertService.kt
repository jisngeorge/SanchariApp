package com.sanchari.bus.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.PermissionChecker
import androidx.core.location.LocationManagerCompat
import com.sanchari.bus.R
import com.sanchari.bus.data.local.DatabaseManager
import com.sanchari.bus.data.local.StopAlertSessionStore
import com.sanchari.bus.data.manager.StopAlertEvaluator
import com.sanchari.bus.data.manager.StopAlertSampling
import com.sanchari.bus.data.manager.StopLocationManager
import com.sanchari.bus.data.model.GeoPoint
import com.sanchari.bus.data.model.StopAlertConfig
import com.sanchari.bus.data.model.StopAlertPhase
import com.sanchari.bus.data.model.StopAlertStatus
import com.sanchari.bus.ui.activity.StopAlertActivity
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StopAlertService : Service() {
    private sealed interface Command {
        data object Start : Command
        data object Tick : Command
        data object Timeout : Command
        data object AudioError : Command
        data class Fix(val location: Location) : Command
        data class Stop(val sessionId: String) : Command
        data object ProviderChanged : Command
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Channel<Command>(Channel.UNLIMITED)
    private var status: StopAlertStatus? = null
    private var evaluator: StopAlertEvaluator? = null
    private var ticker: Job? = null
    private var timeout: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastQualifiedMillis = 0L
    private var lastNotificationMillis = 0L
    private var listening = false
    private lateinit var locations: LocationManager
    private lateinit var alarm: StopAlertAlarm
    private lateinit var store: StopAlertSessionStore
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            commands.trySend(Command.Fix(Location(location)))
        }
        override fun onProviderEnabled(provider: String) { commands.trySend(Command.ProviderChanged) }
        override fun onProviderDisabled(provider: String) { commands.trySend(Command.ProviderChanged) }
        @Deprecated("Required on older Android versions")
        override fun onStatusChanged(provider: String?, state: Int, extras: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        locations = getSystemService(LocationManager::class.java)
        store = StopAlertSessionStore(this)
        alarm = StopAlertAlarm(this) { commands.trySend(Command.AudioError) }
        scope.launch {
            for (command in commands) {
                try {
                    when (command) {
                        Command.Start -> startMonitoring()
                        Command.Tick -> tick()
                        Command.ProviderChanged -> providerChanged()
                        Command.Timeout -> finish(StopAlertPhase.TRIGGERED, keepNotification = true)
                        Command.AudioError -> if (status?.phase == StopAlertPhase.RINGING) {
                            publish(status!!.copy(error = getString(R.string.stop_alert_audio_failed)), true)
                        }
                        is Command.Fix -> acceptFix(command.location)
                        is Command.Stop -> if (status?.config?.sessionId == command.sessionId) {
                            finish(if (status?.phase == StopAlertPhase.RINGING) StopAlertPhase.TRIGGERED
                                else StopAlertPhase.CANCELLED)
                        }
                    }
                } catch (e: IOException) {
                    finish(StopAlertPhase.INTERRUPTED, getString(R.string.stop_alert_storage_failed), true)
                } catch (e: SQLiteException) {
                    finish(StopAlertPhase.INTERRUPTED, getString(R.string.location_lookup_failed), true)
                } catch (e: SecurityException) {
                    finish(StopAlertPhase.INTERRUPTED, getString(R.string.stop_alert_access_lost), true)
                } catch (e: IllegalArgumentException) {
                    finish(StopAlertPhase.INTERRUPTED, getString(R.string.stop_alert_location_failed), true)
                } catch (e: IllegalStateException) {
                    finish(StopAlertPhase.INTERRUPTED, getString(R.string.stop_alert_start_failed), true)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            commands.trySend(Command.Stop(intent.getStringExtra(EXTRA_SESSION).orEmpty()))
            if (status == null) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || status != null) {
            if (status == null) stopSelf()
            return START_NOT_STICKY
        }
        val config = IntentCompat.getParcelableExtra(intent, EXTRA_CONFIG, StopAlertConfig::class.java)
        if (config == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        status = StopAlertStatus(config, StopAlertPhase.STARTING)
        StopAlertRuntime.running = true
        StopAlertRuntime.mutableStatus.value = status
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(status!!),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            commands.trySend(Command.Start)
        } catch (e: SecurityException) {
            failStart()
        } catch (e: IllegalStateException) {
            failStart()
        }
        return START_NOT_STICKY
    }

    private fun failStart() {
        status = status?.copy(phase = StopAlertPhase.INTERRUPTED,
            error = getString(R.string.stop_alert_start_failed))
        StopAlertRuntime.mutableStatus.value = status
        StopAlertRuntime.running = false
        stopSelf()
    }

    private suspend fun startMonitoring() {
        val current = status ?: return
        val blocker = startBlocker(this)
        if (blocker != null) {
            finish(StopAlertPhase.INTERRUPTED, getString(blocker), true)
            return
        }
        val config = current.config
        val unchanged = withContext(Dispatchers.IO) {
            DatabaseManager.withSnapshotLock {
                config.stopId?.let { id ->
                    val stop = StopLocationManager(this@StopAlertService).locationById(id)
                    stop != null && stop.name == config.destinationName && stop.point == config.point
                } ?: true
            }
        }
        if (!unchanged) {
            finish(StopAlertPhase.INTERRUPTED, getString(R.string.location_selection_changed), true)
            return
        }
        withContext(Dispatchers.IO) { store.write(current) }
        val latestBlocker = startBlocker(this)
        if (latestBlocker != null) {
            finish(StopAlertPhase.INTERRUPTED, getString(latestBlocker), true)
            return
        }
        val now = SystemClock.elapsedRealtime()
        evaluator = StopAlertEvaluator(config.radiusMeters, now)
        lastQualifiedMillis = now
        publish(current.copy(phase = StopAlertPhase.WAITING), true)
        registerLocations()
        ticker = scope.launch {
            while (true) {
                delay(5_000L)
                commands.send(Command.Tick)
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun registerLocations() {
        locations.removeUpdates(listener)
        listening = false
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val providers = buildList {
            if (fine && locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        providers.forEach { provider ->
            locations.requestLocationUpdates(provider, status!!.locationIntervalMillis, 0f, listener, Looper.getMainLooper())
            listening = true
        }
        if (!listening) {
            publish(status!!.copy(phase = StopAlertPhase.DEGRADED,
                error = getString(R.string.stop_alert_location_failed)), true)
        }
    }

    private fun providerChanged() {
        if (status?.phase?.active != true || status?.phase == StopAlertPhase.RINGING) return
        registerLocations()
        if (listening) {
            publish(status!!.copy(phase = StopAlertPhase.WAITING, distanceMeters = null,
                fixElapsedMillis = null, error = null), true)
        }
    }

    private suspend fun acceptFix(location: Location) {
        val current = status ?: return
        if (!current.phase.active || current.phase == StopAlertPhase.RINGING) return
        val point = GeoPoint.fromValues(location.latitude, location.longitude) ?: return
        val distance = FloatArray(1)
        Location.distanceBetween(point.latitude, point.longitude,
            current.config.latitude, current.config.longitude, distance)
        val fixMillis = location.elapsedRealtimeNanos / 1_000_000
        val now = SystemClock.elapsedRealtime()
        val accuracy = location.accuracy.toDouble().takeIf { location.hasAccuracy() }
        when (evaluator?.evaluate(distance[0].toDouble(), accuracy, fixMillis, now)) {
            StopAlertEvaluator.Result.OUTSIDE, StopAlertEvaluator.Result.TRIGGER -> {
                lastQualifiedMillis = now
                val updated = current.copy(phase = StopAlertPhase.MONITORING,
                    distanceMeters = distance[0].toDouble(), accuracyMeters = accuracy,
                    fixElapsedMillis = fixMillis, error = null,
                    locationIntervalMillis = StopAlertSampling.intervalMillis(
                        distance[0].toDouble(), current.config.radiusMeters))
                if (distance[0] <= current.config.radiusMeters) {
                    ring(updated)
                } else {
                    publish(updated)
                    if (updated.locationIntervalMillis != current.locationIntervalMillis) registerLocations()
                }
            }
            else -> Unit
        }
    }

    private suspend fun ring(current: StopAlertStatus) {
        // Persist the trigger before output so repeated callbacks cannot replay it.
        val ringing = current.copy(phase = StopAlertPhase.RINGING)
        withContext(Dispatchers.IO) { store.write(ringing) }
        locations.removeUpdates(listener)
        listening = false
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(ringing),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        publish(ringing, true)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sanchari:StopAlert").apply {
                acquire(ALARM_TIMEOUT_MILLIS + 5_000L)
            }
        timeout = scope.launch {
            delay(ALARM_TIMEOUT_MILLIS)
            commands.send(Command.Timeout)
        }
        alarm.start()
    }

    private suspend fun tick() {
        val current = status ?: return
        if (!current.phase.active) return
        if (!notificationsAllowed(this) ||
            (current.phase != StopAlertPhase.RINGING && !locationGranted(this))) {
            finish(StopAlertPhase.INTERRUPTED, getString(R.string.stop_alert_access_lost), true)
            return
        }
        if (current.phase == StopAlertPhase.RINGING) return
        if (!LocationManagerCompat.isLocationEnabled(locations)) {
            publish(current.copy(phase = StopAlertPhase.DEGRADED,
                distanceMeters = null, error = getString(R.string.stop_alert_location_failed)))
        } else if (SystemClock.elapsedRealtime() - lastQualifiedMillis >=
            StopAlertSampling.unavailableAfterMillis(current.locationIntervalMillis)) {
            publish(current.copy(phase = StopAlertPhase.DEGRADED, distanceMeters = null,
                error = getString(R.string.stop_alert_location_failed)))
            if (!listening) registerLocations()
        } else {
            publish(current)
        }
    }

    private fun publish(updated: StopAlertStatus, force: Boolean = false) {
        val previous = status
        status = updated
        StopAlertRuntime.mutableStatus.value = updated
        val now = SystemClock.elapsedRealtime()
        if (force || updated.phase != previous?.phase || updated.error != previous.error ||
            now - lastNotificationMillis >= 15_000L) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(updated))
            lastNotificationMillis = now
        }
    }

    private suspend fun finish(
        phase: StopAlertPhase,
        error: String? = null,
        keepNotification: Boolean = false
    ) {
        val current = status ?: return
        if (!current.phase.active) return
        alarm.stop()
        locations.removeUpdates(listener)
        listening = false
        ticker?.cancel()
        timeout?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        var finished = current.copy(phase = phase, error = error)
        try {
            withContext(Dispatchers.IO) { store.write(finished) }
        } catch (e: IOException) {
            finished = finished.copy(error = getString(R.string.stop_alert_storage_failed))
        }
        status = finished
        StopAlertRuntime.running = false
        StopAlertRuntime.mutableStatus.value = finished
        if (keepNotification && notificationsAllowed(this)) {
            try {
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(finished))
            } catch (e: SecurityException) {
                StopAlertRuntime.mutableStatus.value = finished.copy(error = getString(R.string.stop_alert_access_lost))
            }
        }
        stopForeground(if (keepNotification) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(current: StopAlertStatus): Notification {
        ensureChannels(this)
        val ringing = current.phase == StopAlertPhase.RINGING
        val intent = Intent(this, StopAlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val public = NotificationCompat.Builder(this, MONITORING_CHANNEL)
            .setSmallIcon(R.drawable.ic_stop_alert).setContentTitle(getString(R.string.stop_alert_title)).build()
        val builder = NotificationCompat.Builder(this, if (ringing) ALARM_CHANNEL else MONITORING_CHANNEL)
            .setSmallIcon(R.drawable.ic_stop_alert)
            .setContentTitle(if (ringing) getString(R.string.stop_alert_prepare) else current.config.destinationName)
            .setContentText(current.error ?: getString(phaseString(current.phase)))
            .setContentIntent(content).setOnlyAlertOnce(true)
            .setOngoing(current.phase.active).setAutoCancel(!current.phase.active)
            .setCategory(if (ringing) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_SERVICE)
            .setPriority(if (ringing) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setSilent(!ringing)
        if (current.phase.active) {
            val stop = Intent(this, StopAlertActionReceiver::class.java)
                .setAction(ACTION_STOP).setData(android.net.Uri.parse("sanchari:stop-alert/${current.config.sessionId}"))
                .putExtra(EXTRA_SESSION, current.config.sessionId)
            val action = PendingIntent.getBroadcast(this, 0, stop,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(0, getString(if (ringing) R.string.stop_alert_dismiss else R.string.stop_alert_stop), action)
        }
        return builder.build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        alarm.stop()
        locations.removeUpdates(listener)
        ticker?.cancel()
        timeout?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        status?.takeIf { it.phase.active }?.let {
            StopAlertRuntime.mutableStatus.value = it.copy(phase = StopAlertPhase.INTERRUPTED,
                error = getString(R.string.stop_alert_interrupted))
        }
        StopAlertRuntime.running = false
        commands.close()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.sanchari.bus.STOP_ALERT_START"
        const val ACTION_STOP = "com.sanchari.bus.STOP_ALERT_STOP"
        const val EXTRA_CONFIG = "stop_alert_config"
        const val EXTRA_SESSION = "stop_alert_session"
        const val ALARM_TIMEOUT_MILLIS = 5 * 60_000L
        private const val NOTIFICATION_ID = 7001
        private const val MONITORING_CHANNEL = "stop_alert_monitoring"
        private const val ALARM_CHANNEL = "stop_alert_alarm"

        fun startBlocker(context: Context): Int? = when {
            !LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java)) ->
                R.string.stop_alert_enable_location
            !locationGranted(context) -> R.string.stop_alert_allow_location
            !notificationsAllowed(context) -> R.string.stop_alert_allow_notifications
            else -> null
        }

        fun locationGranted(context: Context): Boolean =
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
                PermissionChecker.checkSelfPermission(context, it) == PermissionChecker.PERMISSION_GRANTED
            }

        fun notificationsAllowed(context: Context): Boolean {
            ensureChannels(context)
            return (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
                NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                (Build.VERSION.SDK_INT < 26 || listOf(MONITORING_CHANNEL, ALARM_CHANNEL).all {
                    context.getSystemService(NotificationManager::class.java).getNotificationChannel(it)
                        ?.importance != NotificationManager.IMPORTANCE_NONE
                })
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
                    NotificationChannel(MONITORING_CHANNEL, context.getString(R.string.stop_alert_channel_monitoring),
                        NotificationManager.IMPORTANCE_LOW),
                    NotificationChannel(ALARM_CHANNEL, context.getString(R.string.stop_alert_channel_alarm),
                        NotificationManager.IMPORTANCE_HIGH)
                ).onEach {
                    it.setSound(null, null)
                    it.enableVibration(false)
                    it.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                })
            }
        }

        fun phaseString(phase: StopAlertPhase): Int = when (phase) {
            StopAlertPhase.STARTING -> R.string.stop_alert_starting
            StopAlertPhase.WAITING -> R.string.stop_alert_waiting
            StopAlertPhase.MONITORING -> R.string.stop_alert_monitoring
            StopAlertPhase.DEGRADED -> R.string.stop_alert_location_failed
            StopAlertPhase.RINGING -> R.string.stop_alert_prepare
            StopAlertPhase.TRIGGERED -> R.string.stop_alert_triggered
            StopAlertPhase.CANCELLED -> R.string.stop_alert_cancelled
            StopAlertPhase.INTERRUPTED -> R.string.stop_alert_interrupted
        }
    }
}

class StopAlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val session = intent.getStringExtra(StopAlertService.EXTRA_SESSION) ?: return
        val current = StopAlertRuntime.status.value
        if (intent.action != StopAlertService.ACTION_STOP || !StopAlertRuntime.running ||
            current?.config?.sessionId != session || !current.phase.active) return
        try {
            context.startService(Intent(context, StopAlertService::class.java)
                .setAction(StopAlertService.ACTION_STOP).putExtra(StopAlertService.EXTRA_SESSION, session))
        } catch (e: IllegalStateException) {
            StopAlertRuntime.mutableStatus.value = current.copy(error =
                context.getString(R.string.stop_alert_interrupted))
        } catch (e: SecurityException) {
            StopAlertRuntime.mutableStatus.value = current.copy(error =
                context.getString(R.string.stop_alert_access_lost))
        }
    }
}
