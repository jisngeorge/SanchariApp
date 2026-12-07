package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.sanchari.bus.BuildConfig
import com.sanchari.bus.R
import com.sanchari.bus.data.local.LocalVersionManager
import com.sanchari.bus.data.local.BusStandPreferences
import com.sanchari.bus.data.local.BusSearchPreferences
import com.sanchari.bus.data.manager.BusStandSchedule
import com.sanchari.bus.databinding.ActivitySettingsBinding
import com.sanchari.bus.ui.helper.ApkDownloadManager
import com.sanchari.bus.ui.helper.AppUpdateManager
import com.sanchari.bus.ui.helper.AppNavigation
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale

/** Search, update and bus-stand preferences, app-update checks and version information. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private lateinit var apkDownloadManager: ApkDownloadManager
    private lateinit var appUpdateManager: AppUpdateManager
    private lateinit var standPreferences: BusStandPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        apkDownloadManager = ApkDownloadManager(this, savedInstanceState)
        appUpdateManager = AppUpdateManager(this, apkDownloadManager::download)
        AppNavigation.install(this, binding.root, binding.toolbar, checkDatabaseUpdates = {
            appUpdateManager.checkForUpdates(
                forceCheck = true,
                localTimetableVersion = LocalVersionManager.getTimetableDbVersion(this),
                localCommunityVersion = LocalVersionManager.getCommunityDbVersion(this),
                onUpdateAvailable = {},
                onUpdateComplete = ::showVersions,
                scope = AppUpdateManager.UpdateScope.DATABASES
            )
        })
        standPreferences = BusStandPreferences(this)
        setupWindowControl(binding.busStandDepartureLayout, binding.busStandDepartureWindow,
            standPreferences.departureWindow)
        setupWindowControl(binding.busStandArrivalLayout, binding.busStandArrivalWindow,
            standPreferences.arrivalWindow)
        binding.busStandSeconds.isChecked = standPreferences.showSeconds
        binding.busStandSeconds.setOnCheckedChangeListener { _, checked -> standPreferences.showSeconds = checked }
        binding.autoDatabaseUpdates.isChecked = LocalVersionManager.autoDatabaseUpdatesEnabled(this)
        binding.autoDatabaseUpdates.setOnCheckedChangeListener { _, enabled ->
            LocalVersionManager.setAutoDatabaseUpdatesEnabled(this, enabled)
        }
        val searchPreferences = BusSearchPreferences(this)
        binding.nextDeparturesFirst.isChecked = searchPreferences.nextDeparturesFirst
        binding.nextDeparturesFirst.setOnCheckedChangeListener { _, checked ->
            searchPreferences.nextDeparturesFirst = checked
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

    private fun setupWindowControl(layout: TextInputLayout, field: TextInputEditText, initial: Int) {
        field.keyListener = null
        field.isFocusable = false
        field.isFocusableInTouchMode = false
        fun show(value: Int) {
            field.setText(String.format(Locale.ROOT, "%d", value))
            layout.findViewById<android.view.View>(com.google.android.material.R.id.text_input_start_icon)
                .isEnabled = value > BusStandSchedule.MIN_WINDOW
            layout.findViewById<android.view.View>(com.google.android.material.R.id.text_input_end_icon)
                .isEnabled = value < BusStandSchedule.MAX_WINDOW
        }
        layout.setStartIconOnClickListener {
            show((field.text.toString().toInt() - 1).coerceAtLeast(BusStandSchedule.MIN_WINDOW))
        }
        layout.setEndIconOnClickListener {
            show((field.text.toString().toInt() + 1).coerceAtMost(BusStandSchedule.MAX_WINDOW))
        }
        show(initial)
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
        standPreferences.departureWindow = binding.busStandDepartureWindow.text.toString().toInt()
        standPreferences.arrivalWindow = binding.busStandArrivalWindow.text.toString().toInt()
        apkDownloadManager.onPause()
        appUpdateManager.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        apkDownloadManager.saveState(outState)
        super.onSaveInstanceState(outState)
    }
}
