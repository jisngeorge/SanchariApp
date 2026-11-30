package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.GravityCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.drawerlayout.widget.DrawerLayout
import android.widget.LinearLayout
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sanchari.bus.databinding.ActivityMainBinding
import com.sanchari.bus.ui.helper.AppUpdateManager
import com.sanchari.bus.ui.helper.ApkDownloadManager
import com.sanchari.bus.ui.helper.BusSearchHandler
import com.sanchari.bus.ui.helper.StopLocationHandler
import com.sanchari.bus.data.local.DatabaseManager
import com.sanchari.bus.data.local.LocalVersionManager
import com.sanchari.bus.ui.adapter.RecentSearchAdapter
import com.sanchari.bus.data.manager.SearchManager
import com.sanchari.bus.ui.helper.UploadManager
import com.sanchari.bus.data.manager.UserDataManager
import com.sanchari.bus.ui.helper.MainSubmissionHandler
import com.sanchari.bus.data.model.AppConfig
import com.sanchari.bus.R
import com.sanchari.bus.ui.helper.SavedContributionsDialog
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var recentSearchAdapter: RecentSearchAdapter

    // Refactored Managers
    private lateinit var appUpdateManager: AppUpdateManager
    private lateinit var apkDownloadManager: ApkDownloadManager
    private lateinit var uploadManager: UploadManager
    private lateinit var busSearchHandler: BusSearchHandler
    private lateinit var stopLocationHandler: StopLocationHandler
    private lateinit var mainSubmissionHandler: MainSubmissionHandler

    private var dataInitialized = false

    companion object {
        private const val TAG = "MainActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Initialize Managers
        apkDownloadManager = ApkDownloadManager(this, savedInstanceState)
        appUpdateManager = AppUpdateManager(this, apkDownloadManager::download)
        uploadManager = UploadManager(this)
        busSearchHandler = BusSearchHandler(this, binding, addSearchMetadata = { intent, from, to ->
            stopLocationHandler.addSearchMetadata(intent, from, to)
        })
        mainSubmissionHandler = MainSubmissionHandler(this)

        // --- Setup UI ---
        busSearchHandler.setup() // Sets up search bars and buttons
        busSearchHandler.restoreSelectedStop(savedInstanceState?.getBoolean("selected_stop_is_from", true) ?: true)
        stopLocationHandler = StopLocationHandler(this, binding, busSearchHandler::validateMapStop,
            selectedStopIsFrom = { busSearchHandler.selectedStopIsFrom })
        stopLocationHandler.setup(savedInstanceState)

        LocalVersionManager.migrateUpdateAvailability(this)
        setupHomeNavigation()
        updateAvailabilityUI()

        // --- NEW: Check First Run & Show Intro Activity ---
        if (LocalVersionManager.isFirstRun(this)) {
            // Launch IntroductionActivity in "Intro Mode" (no data entry required)
            val intent = Intent(this, IntroductionActivity::class.java).apply {
                putExtra("EXTRA_IS_INTRO", true)
            }
            startActivity(intent)
            LocalVersionManager.setFirstRunCompleted(this)
        }
        // ----------------------------------------

        binding.buttonSwapLocations.setOnClickListener {
            stopLocationHandler.swapFields()
        }

        // --- ADDED NEW CLICK LISTENER ---
        binding.buttonAddNewBus.setOnClickListener {
            val intent = SuggestEditActivity.newIntentForNew(this)
            startActivity(intent)
        }

        binding.buttonDrafts.setOnClickListener {
            showDraftsAndSubmissions()
        }

        binding.homeUpdateButton.setOnClickListener { checkForUpdatesManually() }
        binding.homePrimaryActions.doOnLayout { actions ->
            val stacked = resources.configuration.fontScale > 1.2f ||
                actions.width / resources.displayMetrics.density < 328
            binding.homePrimaryActions.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            for (button in listOf(binding.buttonAddNewBus, binding.buttonDrafts)) {
                button.layoutParams = (button.layoutParams as LinearLayout.LayoutParams).apply {
                    width = if (stacked) ViewGroup.LayoutParams.MATCH_PARENT else 0
                    weight = if (stacked) 0f else 1f
                    if (stacked) {
                        marginStart = 0
                        marginEnd = 0
                    }
                }
            }
        }

        setupRecentSearchesRecyclerView()

        // --- Background Initialization ---
        lifecycleScope.launch(Dispatchers.IO) {
            Log.i(TAG, "Initializing databases...")
            DatabaseManager.initializeDatabases(applicationContext)
            launch { uploadManager.retryPendingUploads() }
            busSearchHandler.loadStopSuggestions()
            withContext(Dispatchers.Main) { loadAppData() }
        }
    }

    private fun setupHomeNavigation() {
        val drawer = binding.homeDrawer
        val navigation = binding.homeNavigation
        drawer.setDrawerTitle(GravityCompat.START, getString(R.string.home_menu_title))
        val closeOnBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                drawer.closeDrawer(navigation)
            }
        }
        onBackPressedDispatcher.addCallback(this, closeOnBack)
        drawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                closeOnBack.isEnabled = slideOffset > 0f
            }

            override fun onDrawerOpened(drawerView: View) {
                closeOnBack.isEnabled = true
            }

            override fun onDrawerClosed(drawerView: View) {
                closeOnBack.isEnabled = false
            }
        })
        drawer.doOnLayout { closeOnBack.isEnabled = drawer.isDrawerVisible(navigation) }
        binding.homeMenuButton.setOnClickListener { drawer.openDrawer(navigation) }
        TooltipCompat.setTooltipText(binding.homeMenuButton, binding.homeMenuButton.contentDescription)
        TooltipCompat.setTooltipText(binding.homeUpdateButton, binding.homeUpdateButton.contentDescription)
        navigation.setNavigationItemSelectedListener { item ->
            drawer.closeDrawer(navigation, false)
            when (item.itemId) {
                R.id.action_bus_stand -> startActivity(Intent(this, BusStandActivity::class.java))
                R.id.action_seat_management -> startActivity(Intent(this, SeatManagementActivity::class.java))
                R.id.action_check_db_updates -> checkDatabaseUpdates()
                R.id.action_home_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                R.id.action_share_app -> shareApp()
                R.id.action_message_admin -> mainSubmissionHandler.showMessageAdminDialog()
                else -> return@setNavigationItemSelectedListener false
            }
            true
        }
    }

    private fun checkDatabaseUpdates() {
        appUpdateManager.checkForUpdates(
            forceCheck = true,
            localTimetableVersion = LocalVersionManager.getTimetableDbVersion(this),
            localCommunityVersion = LocalVersionManager.getCommunityDbVersion(this),
            onUpdateAvailable = { updateAvailabilityUI() },
            onUpdateComplete = ::onUpdatesCompleted,
            scope = AppUpdateManager.UpdateScope.DATABASES
        )
    }

    private fun checkForUpdatesManually() {
        appUpdateManager.showAvailableUpdates(
            onUpdateAvailable = { updateAvailabilityUI() },
            onUpdateComplete = ::onUpdatesCompleted
        )
    }

    private fun shareApp() {
        val appUrl = LocalVersionManager.getLatestAppUrl(this)
        if (!appUrl.isNullOrBlank()) {
            shareAppUrl(appUrl)
        } else {
            lifecycleScope.launch(Dispatchers.IO) {
                val assetUrl = getAppUrlFromAssets()
                withContext(Dispatchers.Main) {
                    if (!assetUrl.isNullOrBlank()) {
                        shareAppUrl(assetUrl)
                        LocalVersionManager.saveLatestAppUrl(this@MainActivity, assetUrl)
                    } else {
                        Toast.makeText(this@MainActivity, "Update link not available yet. Please check for updates first.", Toast.LENGTH_LONG).show()
                        checkForUpdatesManually()
                    }
                }
            }
        }
    }

    private fun shareAppUrl(url: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Check out Sanchari Bus App")
            putExtra(Intent.EXTRA_TEXT, "Download the Sanchari Bus App here: $url")
        }
        startActivity(Intent.createChooser(shareIntent, "Share App via"))
    }

    private fun onUpdatesCompleted() {
        updateAvailabilityUI()
        lifecycleScope.launch {
            busSearchHandler.loadStopSuggestions()
        }
    }

    private fun showDraftsAndSubmissions() {
        SavedContributionsDialog.show(this) { draft ->
            val intent = SuggestEditActivity.newIntentForNew(this)
            intent.putExtra(SuggestEditActivity.EXTRA_LOAD_DRAFT_FILE, draft.fileName)
            startActivity(intent)
        }
    }

    private fun updateAvailabilityUI() {
        binding.homeUpdateButton.isVisible = LocalVersionManager.updateAvailability(this)
            .showHomeAction(LocalVersionManager.autoDatabaseUpdatesEnabled(this))
    }

    override fun onResume() {
        super.onResume()
        updateAvailabilityUI()
        busSearchHandler.resumeSuggestions()
        stopLocationHandler.onResume()
        if (dataInitialized) {
            refreshRecentSearches()
            checkAutomaticUpdates()
        }
    }

    override fun onPause() {
        apkDownloadManager.onPause()
        appUpdateManager.onPause()
        stopLocationHandler.onPause()
        busSearchHandler.pauseSuggestions()
        super.onPause()
    }

    override fun onStop() {
        stopLocationHandler.onStop(isChangingConfigurations)
        super.onStop()
    }

    override fun onDestroy() {
        stopLocationHandler.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        apkDownloadManager.saveState(outState)
        outState.putBoolean("selected_stop_is_from", busSearchHandler.selectedStopIsFrom)
        super.onSaveInstanceState(outState)
        stopLocationHandler.saveState(outState)
    }

    private fun refreshRecentSearches() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val recentSearches = UserDataManager.getRecentViews(applicationContext)
                withContext(Dispatchers.Main) {
                    if (::recentSearchAdapter.isInitialized) {
                        recentSearchAdapter.updateData(recentSearches)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error refreshing recent searches", e)
            }
        }
    }

    private val appConfigJson = Json { ignoreUnknownKeys = true }

    private fun getAppUrlFromAssets(): String? {
        return try {
            val jsonString = assets.open("app_config.json").bufferedReader().use { it.readText() }
            val config = appConfigJson.decodeFromString<AppConfig>(jsonString)
            config.latestAppUrl
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read app_config.json from MainActivity", e)
            null
        }
    }

    /**
     * Sets up the RecyclerView for recent searches with an empty adapter.
     */
    private fun setupRecentSearchesRecyclerView() {
        recentSearchAdapter = RecentSearchAdapter(emptyList()) { recentSearch ->
            Log.i(TAG, "Clicked recent search: ${recentSearch.serviceName}")
            lifecycleScope.launch(Dispatchers.IO) {

                // --- NEW: Update timestamp by re-adding it ---
                UserDataManager.addRecentView(
                    applicationContext,
                    recentSearch.serviceId,
                    recentSearch.serviceName
                )
                // ---------------------------------------------

                val service = SearchManager.getBusServiceById(applicationContext, recentSearch.serviceId)
                withContext(Dispatchers.Main) {
                    if (service != null) {
                        val intent = BusDetailsActivity.newIntent(this@MainActivity, service)
                        startActivity(intent)
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "Could not find details for this service.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
        binding.recentSearchesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.recentSearchesRecyclerView.adapter = recentSearchAdapter
    }

    /**
     * Main data loading function. Checks for user info, then loads recent searches,
     * and finally checks for updates.
     */
    private fun loadAppData() {
        Log.i(TAG, "loadAppData: Loading data without forced user info check...")

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // We no longer verify user info here.
                // We proceed directly to loading content and checking updates.

                val recentSearches = UserDataManager.getRecentViews(applicationContext)
                withContext(Dispatchers.Main) {
                    recentSearchAdapter.updateData(recentSearches)
                    dataInitialized = true
                    updateAvailabilityUI()
                    checkAutomaticUpdates()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading app data", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Error loading app data", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun checkAutomaticUpdates() {
        appUpdateManager.checkForUpdates(
            forceCheck = false,
            localTimetableVersion = LocalVersionManager.getTimetableDbVersion(this),
            localCommunityVersion = LocalVersionManager.getCommunityDbVersion(this),
            onUpdateAvailable = { updateAvailabilityUI() },
            onUpdateComplete = ::onUpdatesCompleted
        )
    }
}