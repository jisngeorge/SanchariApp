package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.sanchari.bus.BuildConfig
import com.sanchari.bus.R
import com.sanchari.bus.data.local.LocalVersionManager
import com.sanchari.bus.data.local.BusStandPreferences
import com.sanchari.bus.data.manager.BusStandSchedule
import com.sanchari.bus.databinding.ActivitySettingsBinding
import com.sanchari.bus.ui.helper.ApkDownloadManager
import com.sanchari.bus.ui.helper.AppUpdateManager

/** Update and bus-stand preferences, app-update checks and version information. */
class SettingsActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_BUS_STAND = "bus_stand_settings"
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var apkDownloadManager: ApkDownloadManager
    private lateinit var appUpdateManager: AppUpdateManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        apkDownloadManager = ApkDownloadManager(this, savedInstanceState)
        appUpdateManager = AppUpdateManager(this, apkDownloadManager::download)

        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        val standPreferences = BusStandPreferences(this)
        if (savedInstanceState == null) {
            binding.busStandDepartureWindow.setText(standPreferences.departureWindow.toString())
            binding.busStandArrivalWindow.setText(standPreferences.arrivalWindow.toString())
        }
        binding.busStandSeconds.isChecked = standPreferences.showSeconds
        binding.busStandSeconds.setOnCheckedChangeListener { _, checked -> standPreferences.showSeconds = checked }
        binding.busStandDepartureWindow.doAfterTextChanged { binding.busStandDepartureLayout.error = null }
        binding.busStandArrivalWindow.doAfterTextChanged { binding.busStandArrivalLayout.error = null }
        binding.saveBusStandWindows.setOnClickListener {
            val departure = binding.busStandDepartureWindow.text.toString().toIntOrNull()
            val arrival = binding.busStandArrivalWindow.text.toString().toIntOrNull()
            val range = BusStandSchedule.MIN_WINDOW..BusStandSchedule.MAX_WINDOW
            binding.busStandDepartureLayout.error =
                if (departure != null && departure in range) null else getString(R.string.bus_stand_invalid_window)
            binding.busStandArrivalLayout.error =
                if (arrival != null && arrival in range) null else getString(R.string.bus_stand_invalid_window)
            if (departure != null && departure in range && arrival != null && arrival in range) {
                standPreferences.departureWindow = departure
                standPreferences.arrivalWindow = arrival
                Toast.makeText(this, R.string.bus_stand_settings_saved, Toast.LENGTH_SHORT).show()
            }
        }
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_BUS_STAND, false)) {
            binding.settingsScroll.post {
                binding.settingsScroll.smoothScrollTo(0, binding.busStandSettingsHeading.top)
            }
        }
        binding.autoDatabaseUpdates.isChecked = LocalVersionManager.autoDatabaseUpdatesEnabled(this)
        binding.autoDatabaseUpdates.setOnCheckedChangeListener { _, enabled ->
            LocalVersionManager.setAutoDatabaseUpdatesEnabled(this, enabled)
        }
        binding.checkAppUpdate.setOnClickListener {
            appUpdateManager.showAppUpdateOptions(
                LocalVersionManager.getTimetableDbVersion(this),
                LocalVersionManager.getCommunityDbVersion(this),
                onUpdateAvailable = {},
                onUpdateComplete = ::showVersions
            )
        }
        binding.versionCode.setOnLongClickListener {
            startActivity(Intent(this, DebugActivity::class.java))
            true
        }
        ViewCompat.replaceAccessibilityAction(binding.versionCode, AccessibilityActionCompat.ACTION_LONG_CLICK,
            getString(R.string.settings_version_code_hint), null)
    }

    override fun onResume() {
        super.onResume()
        showVersions()
    }

    private fun showVersions() {
        binding.appVersion.showValue(R.string.settings_app_version, BuildConfig.VERSION_NAME)
        binding.versionCode.showValue(R.string.settings_version_code, BuildConfig.VERSION_CODE.toString())
        binding.timetableVersion.showValue(R.string.settings_timetable_db,
            "v${LocalVersionManager.getTimetableDbVersion(this)}")
        binding.communityVersion.showValue(R.string.settings_community_db,
            "v${LocalVersionManager.getCommunityDbVersion(this)}")
    }

    private fun TextView.showValue(@StringRes label: Int, value: String) {
        text = getString(label) + "\n" + value
    }

    override fun onPause() {
        apkDownloadManager.onPause()
        appUpdateManager.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        apkDownloadManager.saveState(outState)
        super.onSaveInstanceState(outState)
    }
}
