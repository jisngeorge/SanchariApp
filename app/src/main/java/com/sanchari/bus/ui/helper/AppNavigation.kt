package com.sanchari.bus.ui.helper

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.view.doOnLayout
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.navigation.NavigationView
import com.sanchari.bus.R
import com.sanchari.bus.data.local.LocalVersionManager
import com.sanchari.bus.data.model.AppConfig
import com.sanchari.bus.databinding.ActivityNavigationBinding
import com.sanchari.bus.ui.activity.BusStandActivity
import com.sanchari.bus.ui.activity.CalendarActivity
import com.sanchari.bus.ui.activity.MainActivity
import com.sanchari.bus.ui.activity.SeatManagementActivity
import com.sanchari.bus.ui.activity.SettingsActivity
import com.sanchari.bus.ui.activity.StopAlertActivity
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Navigation shared by top-level pages; child editors keep their own back stack. */
class AppNavigation(
    private val activity: AppCompatActivity,
    private val drawer: DrawerLayout,
    private val navigation: NavigationView,
    private val checkDatabaseUpdates: () -> Unit,
    private val onShareLinkUnavailable: () -> Unit = checkDatabaseUpdates
) {
    companion object {
        fun install(
            activity: AppCompatActivity,
            content: View,
            toolbar: MaterialToolbar,
            checkDatabaseUpdates: (() -> Unit)? = null,
            onDataUpdated: () -> Unit = {}
        ) {
            val binding = ActivityNavigationBinding.inflate(activity.layoutInflater)
            binding.navigationContent.addView(content)
            activity.setContentView(binding.root)
            val check: () -> Unit = checkDatabaseUpdates ?: run {
                val stateKey = "navigation_apk"
                val apk = ApkDownloadManager(activity,
                    activity.savedStateRegistry.consumeRestoredStateForKey(stateKey))
                val updates = AppUpdateManager(activity, apk::download)
                activity.savedStateRegistry.registerSavedStateProvider(stateKey) {
                    Bundle().also(apk::saveState)
                }
                activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onPause(owner: LifecycleOwner) {
                        apk.onPause()
                        updates.onPause()
                    }
                })
                val action: () -> Unit = {
                    updates.checkForUpdates(
                        forceCheck = true,
                        localTimetableVersion = LocalVersionManager.getTimetableDbVersion(activity),
                        localCommunityVersion = LocalVersionManager.getCommunityDbVersion(activity),
                        onUpdateAvailable = {},
                        onUpdateComplete = onDataUpdated,
                        scope = AppUpdateManager.UpdateScope.DATABASES
                    )
                }
                action
            }
            val controller = AppNavigation(activity, binding.homeDrawer, binding.homeNavigation, check)
            toolbar.setNavigationIcon(R.drawable.ic_home_menu)
            toolbar.setNavigationContentDescription(R.string.home_open_navigation)
            toolbar.setNavigationOnClickListener { controller.open() }
        }
    }

    init {
        drawer.setDrawerTitle(GravityCompat.START, activity.getString(R.string.home_menu_title))
        val back = object : OnBackPressedCallback(activity !is MainActivity) {
            override fun handleOnBackPressed() {
                if (drawer.isDrawerVisible(navigation)) drawer.closeDrawer(navigation)
                else goTo(MainActivity::class.java)
            }
        }
        activity.onBackPressedDispatcher.addCallback(activity, back)
        drawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                back.isEnabled = activity !is MainActivity || slideOffset > 0f
            }

            override fun onDrawerOpened(drawerView: View) { back.isEnabled = true }
            override fun onDrawerClosed(drawerView: View) {
                back.isEnabled = activity !is MainActivity
            }
        })
        drawer.doOnLayout {
            back.isEnabled = activity !is MainActivity || drawer.isDrawerVisible(navigation)
        }
        navigation.setNavigationItemSelectedListener { item ->
            drawer.closeDrawer(navigation, false)
            when (item.itemId) {
                R.id.action_bus_search -> goTo(MainActivity::class.java)
                R.id.action_bus_stand -> goTo(BusStandActivity::class.java)
                R.id.action_stop_alert -> goTo(StopAlertActivity::class.java)
                R.id.action_seat_management -> goTo(SeatManagementActivity::class.java)
                R.id.action_calendar -> goTo(CalendarActivity::class.java)
                R.id.action_home_settings -> goTo(SettingsActivity::class.java)
                R.id.action_check_db_updates -> checkDatabaseUpdates()
                R.id.action_share_app -> shareApp()
                R.id.action_message_admin -> MainSubmissionHandler(activity).showMessageAdminDialog()
                else -> return@setNavigationItemSelectedListener false
            }
            true
        }
    }

    fun open() = drawer.openDrawer(navigation)

    private fun goTo(destination: Class<out AppCompatActivity>) {
        if (activity.javaClass == destination) return
        activity.startActivity(Intent(activity, destination).apply {
            if (destination == MainActivity::class.java) {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        })
        if (activity !is MainActivity) activity.finish()
    }

    private fun shareApp() {
        activity.lifecycleScope.launch {
            val url = LocalVersionManager.getLatestAppUrl(activity)?.takeIf { it.isNotBlank() }
                ?: withContext(Dispatchers.IO) {
                    try {
                        val config = activity.assets.open("app_config.json").bufferedReader().use { it.readText() }
                        Json { ignoreUnknownKeys = true }.decodeFromString<AppConfig>(config).latestAppUrl
                    } catch (e: IOException) {
                        Log.e("AppNavigation", "Could not read app configuration", e)
                        null
                    } catch (e: SerializationException) {
                        Log.e("AppNavigation", "Invalid app configuration", e)
                        null
                    }
                }
            if (url.isNullOrBlank()) {
                Toast.makeText(activity,
                    "Update link not available yet. Please check for updates first.", Toast.LENGTH_LONG).show()
                onShareLinkUnavailable()
            } else {
                LocalVersionManager.saveLatestAppUrl(activity, url)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Check out Sanchari Bus App")
                    putExtra(Intent.EXTRA_TEXT, "Download the Sanchari Bus App here: $url")
                }
                activity.startActivity(Intent.createChooser(send, "Share App via"))
            }
        }
    }
}
