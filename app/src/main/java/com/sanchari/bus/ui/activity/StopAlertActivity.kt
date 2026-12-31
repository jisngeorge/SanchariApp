package com.sanchari.bus.ui.activity

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sanchari.bus.R
import com.sanchari.bus.data.local.DatabaseManager
import com.sanchari.bus.data.local.StopAlertSessionStore
import com.sanchari.bus.data.manager.SearchManager
import com.sanchari.bus.data.manager.StopAlertSampling
import com.sanchari.bus.data.manager.StopLocationManager
import com.sanchari.bus.data.model.GeoPoint
import com.sanchari.bus.data.model.StopAlertConfig
import com.sanchari.bus.data.model.StopAlertPhase
import com.sanchari.bus.data.model.StopAlertStatus
import com.sanchari.bus.data.model.StopLocation
import com.sanchari.bus.databinding.ActivityStopAlertBinding
import com.sanchari.bus.service.StopAlertArrival
import com.sanchari.bus.service.StopAlertRuntime
import com.sanchari.bus.service.StopAlertService
import com.sanchari.bus.ui.helper.AppNavigation
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StopAlertActivity : SanchariActivity() {
    private lateinit var binding: ActivityStopAlertBinding
    private var selected: StopLocation? = null
    private var restoredTarget: StopAlertConfig? = null
    private var lastSession: StopAlertStatus? = null
    private var arming = false
    private var requestedPermissions = false
    private var error: String? = null
    private var pickerJob: Job? = null
    private var testJob: Job? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        clearError()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStopAlertBinding.inflate(layoutInflater)
        AppNavigation.install(this, binding.root, binding.toolbar, onDataUpdated = ::loadStops)
        binding.radiusInput.setText(StopLocationManager.DEFAULT_RADIUS_KM.toString())
        restoredTarget = savedInstanceState?.let {
            BundleCompat.getParcelable(it, "target", StopAlertConfig::class.java)
        } ?: IntentCompat.getParcelableExtra(intent, EXTRA_TARGET, StopAlertConfig::class.java)
        savedInstanceState?.let {
            requestedPermissions = it.getBoolean("requested_permissions")
            binding.mode.check(if (it.getBoolean("manual")) R.id.coordinateMode else R.id.stopMode)
            binding.coordinateInput.setText(it.getString("coordinates"))
            binding.radiusInput.setText(it.getString("radius", "5"))
            binding.stopInput.setText(it.getString("stop_text"), false)
        }
        binding.mode.setOnCheckedChangeListener { _, id ->
            binding.stopLayout.isVisible = id == R.id.stopMode
            binding.coordinateLayout.isVisible = id == R.id.coordinateMode
            clearError()
        }
        binding.stopLayout.isVisible = binding.mode.checkedRadioButtonId == R.id.stopMode
        binding.coordinateLayout.isVisible = !binding.stopLayout.isVisible
        binding.stopInput.doAfterTextChanged {
            if (selected?.let(::stopLabel) != it.toString()) selected = null
            binding.stopLayout.error = null
            clearError()
        }
        binding.coordinateInput.doAfterTextChanged {
            binding.coordinateLayout.error = null
            clearError()
        }
        binding.radiusInput.doAfterTextChanged {
            binding.radiusLayout.error = null
            clearError()
        }
        binding.start.setOnClickListener { requestStart() }
        binding.enableAccess.setOnClickListener { enableAccess() }
        binding.stop.setOnClickListener {
            val current = StopAlertRuntime.status.value
            if (!StopAlertRuntime.running || current?.phase?.active != true) {
                StopAlertArrival.dismiss(this)
                render()
                return@setOnClickListener
            }
            try {
                startService(Intent(this, StopAlertService::class.java)
                    .setAction(StopAlertService.ACTION_STOP)
                    .putExtra(StopAlertService.EXTRA_SESSION, current.config.sessionId))
            } catch (e: IllegalStateException) {
                showError(getString(R.string.stop_alert_interrupted))
            }
        }
        binding.settings.setOnClickListener { showSettings() }
        binding.test.setOnClickListener {
            testJob?.cancel()
            clearError()
            if (!StopAlertService.notificationsAllowed(this)) {
                showError(getString(R.string.stop_alert_allow_notifications))
                return@setOnClickListener
            }
            StopAlertArrival.showTest(this)
            testJob = lifecycleScope.launch {
                delay(3_000L)
                StopAlertArrival.cancelTest(this@StopAlertActivity)
            }
        }
        loadStops()
        lifecycleScope.launch {
            try {
                val stored = withContext(Dispatchers.IO) { StopAlertSessionStore(this@StopAlertActivity).read() }
                lastSession = stored?.let {
                    if (it.phase.active) it.copy(phase = StopAlertPhase.INTERRUPTED) else it
                }
                render()
            } catch (e: IOException) {
                showError(getString(R.string.stop_alert_storage_failed))
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { StopAlertRuntime.status.collect { render() } }
                launch {
                    while (true) {
                        render()
                        delay(1_000L)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        testJob?.cancel()
        StopAlertArrival.cancelTest(this)
        binding.stopInput.dismissDropDown()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val target = IntentCompat.getParcelableExtra(intent, EXTRA_TARGET, StopAlertConfig::class.java) ?: return
        if (StopAlertRuntime.status.value?.phase?.active == true) {
            showError(getString(R.string.stop_alert_active_exists))
        } else {
            restoredTarget = target
            loadStops()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("manual", binding.mode.checkedRadioButtonId == R.id.coordinateMode)
        outState.putString("coordinates", binding.coordinateInput.text.toString())
        outState.putString("radius", binding.radiusInput.text.toString())
        outState.putString("stop_text", binding.stopInput.text.toString())
        outState.putParcelable("target", selected?.let { configFor(it) } ?: restoredTarget)
        outState.putBoolean("requested_permissions", requestedPermissions)
        super.onSaveInstanceState(outState)
    }

    private fun loadStops() {
        pickerJob?.cancel()
        pickerJob = lifecycleScope.launch {
            try {
                val stops = withContext(Dispatchers.IO) {
                    DatabaseManager.withSnapshotLock { SearchManager.getStopLocations(this@StopAlertActivity) }
                }
                binding.stopInput.setAdapter(ArrayAdapter(this@StopAlertActivity,
                    android.R.layout.simple_dropdown_item_1line, stops.map(::stopLabel)))
                binding.stopInput.setOnItemClickListener { _, _, index, _ ->
                    val label = binding.stopInput.adapter.getItem(index).toString()
                    selected = stops.singleOrNull { stopLabel(it) == label }
                }
                val target = restoredTarget
                if (target != null && StopAlertRuntime.status.value?.phase?.active != true) {
                    val stop = stops.singleOrNull { it.stopId == target.stopId && it.name == target.destinationName &&
                        it.point == target.point }
                    if (stop == null) {
                        showError(getString(R.string.location_selection_changed))
                    } else {
                        binding.mode.check(R.id.stopMode)
                        binding.stopInput.setText(stopLabel(stop), false)
                        selected = stop
                    }
                    restoredTarget = null
                }
            } catch (e: SQLiteException) {
                showError(getString(R.string.location_lookup_failed))
            }
        }
    }

    private fun stopLabel(stop: StopLocation): String = getString(R.string.stop_alert_stop_choice,
        stop.name, stop.stopId, stop.point.latitude.toString(), stop.point.longitude.toString())

    private fun configFor(stop: StopLocation): StopAlertConfig = StopAlertConfig(
        UUID.randomUUID().toString(), stop.name, stop.point.latitude, stop.point.longitude,
        StopLocationManager.DEFAULT_RADIUS_METERS, stop.stopId)

    private fun requestStart() {
        if (arming || StopAlertRuntime.status.value?.phase?.active == true) {
            showError(getString(R.string.stop_alert_active_exists))
            return
        }
        val blocker = StopAlertService.startBlocker(this)
        if (blocker != null) {
            showError(getString(blocker))
            return
        }
        clearError()
        val radius = StopLocationManager.parseRadiusMeters(binding.radiusInput.text.toString())
        binding.radiusLayout.error = if (radius == null) getString(R.string.location_radius_invalid) else null
        val point: GeoPoint?
        val name: String
        val id: Int?
        if (binding.mode.checkedRadioButtonId == R.id.coordinateMode) {
            point = GeoPoint.parse(binding.coordinateInput.text.toString())
            binding.coordinateLayout.error = if (point == null) getString(R.string.location_coordinates_invalid) else null
            name = getString(R.string.stop_alert_manual_destination)
            id = null
        } else {
            point = selected?.point
            name = selected?.name.orEmpty()
            id = selected?.stopId
            binding.stopLayout.error = if (selected == null) getString(R.string.stop_alert_choose_required) else null
        }
        if (radius == null || point == null) return
        startAlert(StopAlertConfig(UUID.randomUUID().toString(), name,
            point.latitude, point.longitude, radius, id))
    }

    private fun enableAccess() {
        val manager = getSystemService(android.location.LocationManager::class.java)
        if (!androidx.core.location.LocationManagerCompat.isLocationEnabled(manager)) {
            openSettings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            return
        }
        val needed = buildList {
            if (!StopAlertService.locationGranted(this@StopAlertActivity)) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@StopAlertActivity,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty() &&
            (!requestedPermissions || needed.any(::shouldShowRequestPermissionRationale))) {
            requestedPermissions = true
            permissions.launch(needed.toTypedArray())
        } else {
            openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun startAlert(config: StopAlertConfig) {
        if (StopAlertRuntime.status.value?.phase?.active == true) {
            showError(getString(R.string.stop_alert_active_exists))
            return
        }
        val blocker = StopAlertService.startBlocker(this)
        if (blocker != null) {
            showError(getString(blocker))
            return
        }
        testJob?.cancel()
        StopAlertArrival.cancelTest(this)
        arming = true
        render()
        try {
            ContextCompat.startForegroundService(this, Intent(this, StopAlertService::class.java)
                .setAction(StopAlertService.ACTION_START).putExtra(StopAlertService.EXTRA_CONFIG, config))
        } catch (e: SecurityException) {
            showError(getString(R.string.stop_alert_start_failed))
        } catch (e: IllegalStateException) {
            showError(getString(R.string.stop_alert_start_failed))
        } finally {
            arming = false
            render()
        }
    }

    private fun render() {
        val current = StopAlertRuntime.status.value ?: lastSession
        val active = StopAlertRuntime.running && current?.phase?.active == true
        val arrivalShowing = !active && StopAlertArrival.isShowing(this)
        val blocker = if (!active) StopAlertService.startBlocker(this) else null
        binding.start.isVisible = !active
        binding.start.isEnabled = !arming && blocker == null
        binding.enableAccess.isVisible = !active && blocker != null
        binding.accessStatus.isVisible = !active && blocker != null
        binding.accessStatus.text = blocker?.let(::getString).orEmpty()
        binding.stop.isVisible = active || arrivalShowing
        binding.stop.setText(if (active) R.string.stop_alert_stop else R.string.stop_alert_dismiss)
        listOf(binding.stopMode, binding.coordinateMode, binding.stopInput, binding.coordinateInput,
            binding.radiusInput, binding.test).forEach { it.isEnabled = !active && !arming }
        listOf(binding.stopLayout, binding.coordinateLayout, binding.radiusLayout)
            .forEach { it.isEnabled = !active && !arming }
        binding.status.text = getString(current?.phase?.let(StopAlertService::phaseString) ?: R.string.stop_alert_idle)
        binding.destination.text = current?.config?.let {
            getString(R.string.stop_alert_destination_summary, it.destinationName, decimal(it.radiusMeters / 1000))
        }.orEmpty()
        val age = current?.fixElapsedMillis?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0) }
        binding.fix.text = if (current?.distanceMeters != null && current.accuracyMeters != null && age != null) {
            if (age > StopAlertSampling.unavailableAfterMillis(current.locationIntervalMillis)) getString(R.string.stop_alert_fix_stale)
            else getString(R.string.stop_alert_fix_summary, decimal(current.distanceMeters / 1000),
                decimal(current.accuracyMeters), age / 1000)
        } else ""
        binding.checkPeriod.isVisible = active
        current?.let {
            binding.checkPeriod.text = if (it.locationIntervalMillis >= 60_000) {
                getString(R.string.stop_alert_checks_minutes, it.locationIntervalMillis / 60_000)
            } else getString(R.string.stop_alert_checks_seconds, it.locationIntervalMillis / 1000)
        }
        binding.error.text = error ?: current?.error.orEmpty()
        binding.coarseWarning.isVisible = StopAlertService.locationGranted(this) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
    }

    private fun decimal(value: Double): String = String.format(Locale.getDefault(), "%.2f", value)
    private fun clearError() { error = null; if (::binding.isInitialized) render() }
    private fun showError(message: String) { error = message; render() }

    private fun showSettings() {
        AlertDialog.Builder(this).setTitle(R.string.stop_alert_settings)
            .setItems(arrayOf(getString(R.string.stop_alert_notification_settings),
                getString(R.string.stop_alert_location_settings), getString(R.string.stop_alert_sound_settings))) { _, index ->
                val settings = when (index) {
                    0 -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    1 -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    else -> Intent(Settings.ACTION_SOUND_SETTINGS)
                }
                openSettings(settings)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            showError(getString(R.string.stop_alert_settings_unavailable))
        }
    }

    companion object {
        private const val EXTRA_TARGET = "stop_alert_target"
        fun newIntent(context: Context, stop: StopLocation): Intent =
            Intent(context, StopAlertActivity::class.java).putExtra(EXTRA_TARGET, StopAlertConfig(
                UUID.randomUUID().toString(), stop.name, stop.point.latitude, stop.point.longitude,
                StopLocationManager.DEFAULT_RADIUS_METERS, stop.stopId))
    }
}
