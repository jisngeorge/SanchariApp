package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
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
import com.sanchari.bus.data.local.RecordsAccess
import com.sanchari.bus.data.local.RecordsStore
import com.sanchari.bus.data.manager.CalendarReminders
import android.database.sqlite.SQLiteException
import com.sanchari.bus.ui.adapter.RecentSearchAdapter
import com.sanchari.bus.data.manager.SearchManager
import com.sanchari.bus.ui.helper.UploadManager
import com.sanchari.bus.data.manager.UserDataManager
import com.sanchari.bus.ui.helper.AppNavigation
import com.sanchari.bus.R
import com.sanchari.bus.ui.helper.SavedContributionsDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var recentSearchAdapter: RecentSearchAdapter

    // Refactored Managers
    private lateinit var appUpdateManager: AppUpdateManager
    private lateinit var apkDownloadManager: ApkDownloadManager
    private lateinit var uploadManager: UploadManager
    private lateinit var busSearchHandler: BusSearchHandler
    private lateinit var stopLocationHandler: StopLocationHandler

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
            try {
                RecordsAccess.mutex.withLock {
                    RecordsStore(applicationContext).use { CalendarReminders.reconcile(applicationContext, it) }
                }
            } catch (_: SQLiteException) {
                Log.e(TAG, "Could not reload calendar reminders. Open Calendar to retry.")
            } catch (_: IllegalArgumentException) {
                Log.e(TAG, "Could not reload calendar reminders. Open Calendar to review.")
            }
            Log.i(TAG, "Initializing databases...")
            DatabaseManager.initializeDatabases(applicationContext)
            launch { uploadManager.retryPendingUploads() }
            busSearchHandler.loadStopSuggestions()
            withContext(Dispatchers.Main) { loadAppData() }
        }
    }

    private fun setupHomeNavigation() {
        val navigation = AppNavigation(this, binding.homeDrawer, binding.homeNavigation,
            ::checkDatabaseUpdates, ::checkForUpdatesManually)
        binding.homeMenuButton.setOnClickListener { navigation.open() }
        TooltipCompat.setTooltipText(binding.homeMenuButton, binding.homeMenuButton.contentDescription)
        TooltipCompat.setTooltipText(binding.homeUpdateButton, binding.homeUpdateButton.contentDescription)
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