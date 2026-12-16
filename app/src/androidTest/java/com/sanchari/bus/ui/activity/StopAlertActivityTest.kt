package com.sanchari.bus.ui.activity

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import com.sanchari.bus.R
import com.sanchari.bus.data.local.StopAlertSessionStore
import com.sanchari.bus.data.model.StopAlertConfig
import com.sanchari.bus.data.model.StopAlertPhase
import com.sanchari.bus.data.model.StopAlertStatus
import com.sanchari.bus.service.StopAlertActionReceiver
import com.sanchari.bus.service.StopAlertAlarm
import com.sanchari.bus.service.StopAlertRuntime
import com.sanchari.bus.service.StopAlertService
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StopAlertActivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val locations: LocationManager get() = context.getSystemService(LocationManager::class.java)
    private var providerInstalled = false
    private var previousFile: ByteArray? = null
    private val sessionFile: File get() = File(context.noBackupFilesDir, "stop_alert_session.json")

    @Before
    fun prepare() {
        previousFile = sessionFile.takeIf { it.exists() }?.readBytes()
        context.stopService(Intent(context, StopAlertService::class.java))
        instrumentation.waitForIdleSync()
        StopAlertRuntime.mutableStatus.value = null
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
            shell("pm grant ${context.packageName} $permission")
        }
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant ${context.packageName} ${Manifest.permission.POST_NOTIFICATIONS}")
    }

    @After
    fun cleanUp() {
        context.stopService(Intent(context, StopAlertService::class.java))
        instrumentation.waitForIdleSync()
        context.getSystemService(NotificationManager::class.java).cancel(7001)
        StopAlertRuntime.mutableStatus.value = null
        if (providerInstalled) {
            locations.removeTestProvider(LocationManager.GPS_PROVIDER)
            shell("appops set ${context.packageName} android:mock_location default")
        }
        val old = previousFile
        if (old == null) sessionFile.delete() else sessionFile.writeBytes(old)
    }

    @Test
    fun disabledLocationBlocksStartAndReturningFromSettingsRequiresExplicitStart() {
        val previousMode = android.provider.Settings.Secure.getInt(context.contentResolver,
            android.provider.Settings.Secure.LOCATION_MODE, 0)
        try {
            shell("settings put secure location_mode 0")
            ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
                scenario.onActivity {
                    assertEquals(R.string.stop_alert_enable_location, StopAlertService.startBlocker(it))
                    assertFalse(it.findViewById<android.view.View>(R.id.start).isEnabled)
                    assertEquals(android.view.View.VISIBLE, it.findViewById<android.view.View>(R.id.enableAccess).visibility)
                    assertEquals(it.getString(R.string.stop_alert_enable_location),
                        it.findViewById<TextView>(R.id.accessStatus).text.toString())
                }
                shell("settings put secure location_mode 3")
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity {
                    assertTrue(it.findViewById<android.view.View>(R.id.start).isEnabled)
                    assertFalse(StopAlertRuntime.running)
                }
            }
        } finally {
            shell("settings put secure location_mode $previousMode")
        }
    }

    @Test
    fun missingLocationPermissionIsRejectedBySharedStartupGate() {
        val denied = object : android.content.ContextWrapper(context) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
                return if (permission == Manifest.permission.ACCESS_COARSE_LOCATION ||
                    permission == Manifest.permission.ACCESS_FINE_LOCATION) {
                    android.content.pm.PackageManager.PERMISSION_DENIED
                } else {
                    super.checkPermission(permission, pid, uid)
                }
            }
        }
        assertFalse(StopAlertService.locationGranted(denied))
        assertEquals(R.string.stop_alert_allow_location, StopAlertService.startBlocker(denied))
        assertFalse(StopAlertRuntime.running)
    }

    @Test
    fun disabledLocationAlsoBlocksDirectServiceStartup() {
        val previousMode = android.provider.Settings.Secure.getInt(context.contentResolver,
            android.provider.Settings.Secure.LOCATION_MODE, 0)
        try {
            shell("settings put secure location_mode 0")
            ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
                scenario.onActivity { start(it, config()) }
                waitUntil {
                    StopAlertRuntime.status.value?.phase == StopAlertPhase.INTERRUPTED && !StopAlertRuntime.running
                }
                assertEquals(context.getString(R.string.stop_alert_enable_location),
                    StopAlertRuntime.status.value?.error)
            }
        } finally {
            shell("settings put secure location_mode $previousMode")
        }
    }

    @Test
    fun manualCoordinatesValidateAndSurviveRecreationWithoutArming() {
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.findViewById<MaterialRadioButton>(R.id.coordinateMode).performClick()
                it.findViewById<TextInputEditText>(R.id.coordinateInput).setText("0, 0")
                it.findViewById<TextInputEditText>(R.id.radiusInput).setText("0.25")
            }
            scenario.recreate()
            scenario.onActivity {
                assertEquals("0, 0", it.findViewById<TextInputEditText>(R.id.coordinateInput).text.toString())
                assertEquals("0.25", it.findViewById<TextInputEditText>(R.id.radiusInput).text.toString())
                assertNull(StopAlertRuntime.status.value)
                it.findViewById<TextInputEditText>(R.id.radiusInput).setText("0")
                it.findViewById<android.view.View>(R.id.start).performClick()
                assertNotNull(it.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.radiusLayout).error)
                assertFalse(StopAlertRuntime.running)
            }
        }
    }

    @Test
    fun storeRetainsOnlyDestinationAndOutcomeAndRejectsCorruption() {
        val config = config()
        val status = StopAlertStatus(config, StopAlertPhase.MONITORING, 123.0, 5.0, 12_345)
        val store = StopAlertSessionStore(context)
        store.write(status)
        assertEquals(StopAlertStatus(config, StopAlertPhase.MONITORING), store.read())
        val text = sessionFile.readText()
        assertFalse(text.contains("fixElapsed"))
        assertFalse(text.contains("distanceMeters"))
        assertFalse(text.contains("accuracy"))
        sessionFile.writeText("{broken")
        try {
            store.read()
            fail("Corrupt session must be reported")
        } catch (expected: java.io.IOException) {
            assertNotNull(expected.cause)
        }
    }

    @Test
    fun storedActiveSessionIsDisplayedAsInterruptedNotMonitoring() {
        StopAlertSessionStore(context).write(StopAlertStatus(config(), StopAlertPhase.MONITORING))
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            waitUntil {
                var interrupted = false
                scenario.onActivity {
                    interrupted = it.findViewById<TextView>(R.id.status).text.toString() ==
                        it.getString(R.string.stop_alert_interrupted)
                }
                interrupted
            }
            assertFalse(StopAlertRuntime.running)
        }
    }

    @Test
    fun accurateLocationTriggersWhilePageIsBackgroundedAndDismissStopsService() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity { start(it, config()) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            waitForFix(10.05, 76.0, StopAlertPhase.MONITORING)
            val session = StopAlertRuntime.status.value!!.config.sessionId
            scenario.recreate()
            assertEquals(session, StopAlertRuntime.status.value?.config?.sessionId)
            scenario.moveToState(Lifecycle.State.CREATED)
            shell("input keyevent KEYCODE_SLEEP")
            try {
                assertFalse(context.getSystemService(android.os.PowerManager::class.java).isInteractive)
                waitForFix(10.0, 76.0, StopAlertPhase.RINGING)
            } finally {
                shell("input keyevent KEYCODE_WAKEUP")
            }
            val notification = context.getSystemService(NotificationManager::class.java).activeNotifications
                .single { it.id == 7001 }.notification
            assertEquals(android.app.Notification.VISIBILITY_PRIVATE, notification.visibility)
            notification.actions.single().actionIntent.send()
            waitUntil { !StopAlertRuntime.running }
            assertEquals(StopAlertPhase.TRIGGERED, StopAlertRuntime.status.value?.phase)
            assertEquals(StopAlertPhase.TRIGGERED, StopAlertSessionStore(context).read()?.phase)
        }
    }

    @Test
    fun defaultAlarmSoundStartsAndStopsWithoutLeavingPlayback() {
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            lateinit var alarm: StopAlertAlarm
            val error = java.util.concurrent.atomic.AtomicBoolean(false)
            scenario.onActivity {
                alarm = StopAlertAlarm(it) { error.set(true) }
                alarm.start()
            }
            try {
                waitUntil { alarm.soundPlaying || error.get() }
                assertFalse("Default alarm sound must be playable on the test device", error.get())
                assertTrue(alarm.soundPlaying)
            } finally {
                scenario.onActivity { alarm.stop() }
            }
            assertFalse(alarm.soundPlaying)
        }
    }

    @Test
    fun unavailableFixWaitsForSamplingIntervalAndGraceThenRecovers() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity { start(it, config()) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            val began = SystemClock.elapsedRealtime()
            waitUntil(105_000) { StopAlertRuntime.status.value?.phase == StopAlertPhase.DEGRADED }
            assertTrue(SystemClock.elapsedRealtime() - began >= 89_000)
            assertNotNull(StopAlertRuntime.status.value?.error)
            waitForFix(10.05, 76.0, StopAlertPhase.MONITORING)
            assertNull(StopAlertRuntime.status.value?.error)
        }
    }

    @Test
    fun fiveMinuteTimeoutStopsForegroundOutputAndRetainsTriggeredNotification() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity { start(it, config()) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            waitForFix(10.0, 76.0, StopAlertPhase.RINGING)
            val began = SystemClock.elapsedRealtime()
            waitUntil(StopAlertService.ALARM_TIMEOUT_MILLIS + 15_000) {
                StopAlertRuntime.status.value?.phase == StopAlertPhase.TRIGGERED && !StopAlertRuntime.running
            }
            // waitForFix polls once a second after sending, so it can observe ringing slightly late.
            assertTrue(SystemClock.elapsedRealtime() - began >= StopAlertService.ALARM_TIMEOUT_MILLIS - 2_000)
            assertEquals(StopAlertPhase.TRIGGERED, StopAlertSessionStore(context).read()?.phase)
            val notification = context.getSystemService(NotificationManager::class.java).activeNotifications
                .single { it.id == 7001 }.notification
            assertEquals(0, notification.flags and android.app.Notification.FLAG_ONGOING_EVENT)
            assertNull(notification.actions)
        }
    }

    @Test
    fun manualStartActionArmsAndFirstInsideFixTriggersOnlyOnce() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.findViewById<MaterialRadioButton>(R.id.coordinateMode).performClick()
                it.findViewById<TextInputEditText>(R.id.coordinateInput).setText("10, 76")
                it.findViewById<android.view.View>(R.id.start).performClick()
            }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            val session = StopAlertRuntime.status.value!!.config.sessionId
            assertEquals(5_000.0, StopAlertRuntime.status.value!!.config.radiusMeters, 0.0)
            assertEquals(300_000L, StopAlertService.ALARM_TIMEOUT_MILLIS)
            waitForFix(10.0, 76.0, StopAlertPhase.RINGING)
            fix(10.0, 76.0)
            scenario.onActivity {
                assertEquals(session, StopAlertRuntime.status.value?.config?.sessionId)
                assertFalse(it.findViewById<TextInputEditText>(R.id.coordinateInput).isEnabled)
                it.findViewById<android.view.View>(R.id.stop).performClick()
            }
            waitUntil { !StopAlertRuntime.running }
            assertEquals(StopAlertPhase.TRIGGERED, StopAlertRuntime.status.value?.phase)
        }
    }

    @Test
    fun poorAccuracyDoesNotRingAndAnAccurateFixRecovers() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity { start(it, config().copy(radiusMeters = 100.0)) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            repeat(6) {
                fix(10.0, 76.0, 500f)
                SystemClock.sleep(1_000)
            }
            assertEquals(StopAlertPhase.WAITING, StopAlertRuntime.status.value?.phase)
            waitForFix(10.0, 76.0, StopAlertPhase.RINGING)
        }
    }

    @Test
    fun farDestinationUsesTwoMinutesAndApproachSwitchesToFifteenSeconds() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity { start(it, config()) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            assertEquals(60_000L, StopAlertRuntime.status.value!!.locationIntervalMillis)
            waitForFix(10.4, 76.0, StopAlertPhase.MONITORING)
            assertEquals(120_000L, StopAlertRuntime.status.value!!.locationIntervalMillis)
            val deadline = SystemClock.uptimeMillis() + 135_000
            while (StopAlertRuntime.status.value?.locationIntervalMillis != 15_000L &&
                SystemClock.uptimeMillis() < deadline) {
                fix(10.05, 76.0)
                SystemClock.sleep(1_000)
            }
            assertEquals(15_000L, StopAlertRuntime.status.value?.locationIntervalMillis)
            scenario.onActivity {
                assertEquals(it.getString(R.string.stop_alert_checks_seconds, 15),
                    it.findViewById<TextView>(R.id.checkPeriod).text.toString())
            }
        }
    }

    @Test
    fun staleNotificationActionCannotStopANewAlert() {
        installProvider()
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            val config = config()
            scenario.onActivity { start(it, config) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.WAITING }
            context.sendBroadcast(Intent(context, StopAlertActionReceiver::class.java)
                .setAction(StopAlertService.ACTION_STOP)
                .putExtra(StopAlertService.EXTRA_SESSION, UUID.randomUUID().toString()))
            instrumentation.waitForIdleSync()
            assertTrue(StopAlertRuntime.running)
            assertEquals(config.sessionId, StopAlertRuntime.status.value?.config?.sessionId)
            scenario.onActivity {
                it.startService(Intent(it, StopAlertService::class.java).setAction(StopAlertService.ACTION_STOP)
                    .putExtra(StopAlertService.EXTRA_SESSION, config.sessionId))
            }
            waitUntil { !StopAlertRuntime.running }
            assertEquals(StopAlertPhase.CANCELLED, StopAlertRuntime.status.value?.phase)
        }
    }

    @Test
    fun changedPhysicalStopFailsExplicitlyBeforeMonitoring() {
        ActivityScenario.launch(StopAlertActivity::class.java).use { scenario ->
            scenario.onActivity { start(it, config().copy(stopId = Int.MAX_VALUE)) }
            waitUntil { StopAlertRuntime.status.value?.phase == StopAlertPhase.INTERRUPTED && !StopAlertRuntime.running }
            assertFalse(StopAlertRuntime.running)
            assertNotNull(StopAlertRuntime.status.value?.error)
        }
    }

    private fun config() = StopAlertConfig(UUID.randomUUID().toString(), "Test destination", 10.0, 76.0, 5_000.0)

    private fun start(activity: StopAlertActivity, config: StopAlertConfig) {
        ContextCompat.startForegroundService(activity, Intent(activity, StopAlertService::class.java)
            .setAction(StopAlertService.ACTION_START).putExtra(StopAlertService.EXTRA_CONFIG, config))
    }

    @Suppress("DEPRECATION")
    private fun installProvider() {
        shell("appops set ${context.packageName} android:mock_location allow")
        locations.addTestProvider(LocationManager.GPS_PROVIDER, false, false, false,
            false, true, true, true, Criteria.POWER_HIGH, Criteria.ACCURACY_FINE)
        locations.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        providerInstalled = true
    }

    private fun fix(latitude: Double, longitude: Double, accuracyMeters: Float = 5f) {
        locations.setTestProviderLocation(LocationManager.GPS_PROVIDER, Location(LocationManager.GPS_PROVIDER).apply {
            this.latitude = latitude
            this.longitude = longitude
            accuracy = accuracyMeters
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
    }

    private fun waitForFix(latitude: Double, longitude: Double, phase: StopAlertPhase) {
        val deadline = SystemClock.uptimeMillis() +
            (StopAlertRuntime.status.value?.locationIntervalMillis ?: 60_000L) + 15_000
        while (StopAlertRuntime.status.value?.phase != phase && SystemClock.uptimeMillis() < deadline) {
            fix(latitude, longitude)
            SystemClock.sleep(1_000)
        }
        assertEquals(phase, StopAlertRuntime.status.value?.phase)
    }

    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
    }

    private fun waitUntil(timeoutMillis: Long = 15_000, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (!check() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        assertTrue("Stop alert did not reach expected state: ${StopAlertRuntime.status.value?.phase}", check())
    }
}
