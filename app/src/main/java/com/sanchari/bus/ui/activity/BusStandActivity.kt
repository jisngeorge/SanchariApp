package com.sanchari.bus.ui.activity

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.view.MenuItem
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Filterable
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.sanchari.bus.R
import com.sanchari.bus.data.local.BusStandPreferences
import com.sanchari.bus.data.local.LocalVersionManager
import com.sanchari.bus.data.manager.BusStandManager
import com.sanchari.bus.data.manager.BusStandSchedule
import com.sanchari.bus.data.model.EditorStopOption
import com.sanchari.bus.databinding.ActivityBusStandBinding
import com.sanchari.bus.databinding.DialogBusStandPickerBinding
import com.sanchari.bus.ui.adapter.BusStandAdapter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class BusStandActivity : AppCompatActivity() {
    internal var currentTimeMillis: () -> Long = System::currentTimeMillis
    private lateinit var binding: ActivityBusStandBinding
    private lateinit var preferences: BusStandPreferences
    private lateinit var adapter: BusStandAdapter
    private var snapshot: BusStandManager.Snapshot? = null
    private var loadJob: Job? = null
    private var pickerJob: Job? = null
    private var lastMinute: Long? = null
    private var loadedPreferenceVersion = 0
    private var showSeconds = true
    private var pickerOpen = false
    private var pickerQuery = ""
    private var pickerSelectedId: Int? = null
    private var pickerBinding: DialogBusStandPickerBinding? = null
    private var pickerDialog: AlertDialog? = null

    private val timeChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            lastMinute = null
            renderTime()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBusStandBinding.inflate(layoutInflater)
        setContentView(binding.root)
        preferences = BusStandPreferences(this)
        adapter = BusStandAdapter(
            openService = { startActivity(BusDetailsActivity.newIntent(this, it)) },
            retry = ::loadBoard
        )
        binding.board.layoutManager = LinearLayoutManager(this)
        binding.board.adapter = adapter
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.toolbar.menu.add(R.string.bus_stand_settings).apply {
            setIcon(R.drawable.ic_settings)
            icon?.setTint(android.graphics.Color.WHITE)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            setOnMenuItemClickListener {
                startActivity(Intent(this@BusStandActivity, SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_BUS_STAND, true))
                true
            }
        }
        binding.chooseStand.setOnClickListener {
            if (pickerDialog == null) {
                pickerQuery = ""
                pickerSelectedId = null
                showPicker()
            }
        }
        pickerOpen = savedInstanceState?.getBoolean("picker_open") ?: false
        pickerQuery = savedInstanceState?.getString("picker_query").orEmpty()
        pickerSelectedId = savedInstanceState?.getInt("picker_stop_id")?.takeIf { it != -1 }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    renderTime()
                    val interval = if (showSeconds) 1_000L else 60_000L
                    delay(interval - currentTimeMillis() % interval)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showSeconds = preferences.showSeconds
        ContextCompat.registerReceiver(this, timeChanged, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        loadBoard()
        if (pickerOpen) showPicker()
    }

    override fun onPause() {
        loadJob?.cancel()
        pickerJob?.cancel()
        pickerBinding?.stop?.dismissDropDown()
        unregisterReceiver(timeChanged)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("picker_open", pickerOpen)
        outState.putString("picker_query", pickerQuery)
        outState.putInt("picker_stop_id", pickerSelectedId ?: -1)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        pickerDialog?.setOnDismissListener(null)
        pickerDialog?.dismiss()
        super.onDestroy()
    }

    private fun loadBoard() {
        loadJob?.cancel()
        snapshot = null
        lastMinute = null
        val stand = preferences.stand
        val label = stand?.let { getString(R.string.bus_stand_stop_label, it.name, it.id) }
        binding.chooseStand.text = label ?: getString(R.string.bus_stand_choose)
        binding.chooseStand.contentDescription = if (label == null) getString(R.string.bus_stand_choose)
            else "${getString(R.string.bus_stand_change)}: $label"
        renderTime()
        if (stand == null) {
            showMessage(getString(R.string.bus_stand_select_prompt))
            return
        }
        showMessage(getString(R.string.bus_stand_loading))
        val preferenceVersion = LocalVersionManager.getTimetableDbVersion(this)
        loadJob = lifecycleScope.launch {
            try {
                val loaded = BusStandManager.load(applicationContext, stand)
                snapshot = loaded
                loadedPreferenceVersion = preferenceVersion
                lastMinute = null
                renderTime()
            } catch (e: BusStandManager.StandChangedException) {
                showMessage(getString(R.string.bus_stand_changed))
            } catch (e: SQLiteException) {
                showMessage(getString(R.string.bus_stand_load_failed), retry = true)
            }
        }
    }

    internal fun renderTime(nowMillis: Long = currentTimeMillis()) {
        binding.clock.text = SimpleDateFormat(if (showSeconds) "h:mm:ss a" else "h:mm a", Locale.getDefault())
            .format(Date(nowMillis))
        val minuteKey = nowMillis / 60_000L
        if (lastMinute == minuteKey) return
        lastMinute = minuteKey
        val data = snapshot ?: return
        if (LocalVersionManager.getTimetableDbVersion(this) != loadedPreferenceVersion) {
            loadBoard()
            return
        }
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        val board = BusStandSchedule.board(data.events, minute, preferences.departureWindow, preferences.arrivalWindow)
        val rows = mutableListOf<BusStandAdapter.Row>()
        if (data.excludedTimes > 0) rows.add(BusStandAdapter.Row.Text("excluded",
            resources.getQuantityString(R.plurals.bus_stand_excluded, data.excludedTimes, data.excludedTimes)))
        fun section(key: String, title: String, events: List<BusStandSchedule.Upcoming>) {
            rows.add(BusStandAdapter.Row.Text(key, title, heading = true))
            if (events.isEmpty()) rows.add(BusStandAdapter.Row.Text("$key-empty", getString(R.string.bus_stand_empty)))
            else rows.addAll(events.map { BusStandAdapter.Row.Event(it) })
        }
        section("now", getString(R.string.bus_stand_now_heading), board.departingNow)
        section("departures", resources.getQuantityString(R.plurals.bus_stand_departures_heading,
            preferences.departureWindow, preferences.departureWindow), board.departingSoon)
        section("arrivals", resources.getQuantityString(R.plurals.bus_stand_arrivals_heading,
            preferences.arrivalWindow, preferences.arrivalWindow), board.arrivingSoon)
        adapter.submitList(rows)
    }

    private fun showMessage(message: String, retry: Boolean = false) {
        val rows = mutableListOf<BusStandAdapter.Row>(
            BusStandAdapter.Row.Text("status", message)
        )
        if (retry) rows.add(BusStandAdapter.Row.Text("retry", getString(R.string.bus_stand_retry), retry = true))
        adapter.submitList(rows)
    }

    private fun showPicker() {
        pickerOpen = true
        if (pickerDialog == null) {
            val picker = DialogBusStandPickerBinding.inflate(layoutInflater)
            pickerBinding = picker
            picker.root.isFocusableInTouchMode = true
            picker.root.requestFocus()
            picker.stop.setText(pickerQuery, false)
            picker.stop.doAfterTextChanged {
                pickerQuery = it.toString()
                pickerSelectedId = null
                picker.stopLayout.error = null
            }
            pickerDialog = AlertDialog.Builder(this)
                .setTitle(R.string.bus_stand_choose)
                .setView(picker.root)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.bus_stand_retry, null)
                .create().also { dialog ->
                    dialog.setOnDismissListener {
                        pickerOpen = false
                        pickerJob?.cancel()
                        pickerBinding = null
                        pickerDialog = null
                    }
                    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    dialog.show()
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { loadPickerStops() }
                }
        }
        loadPickerStops()
    }

    private fun loadPickerStops() {
        pickerJob?.cancel()
        val picker = pickerBinding ?: return
        val dialog = pickerDialog ?: return
        picker.stop.isEnabled = false
        picker.stopLayout.helperText = getString(R.string.bus_stand_loading)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        pickerJob = lifecycleScope.launch {
            try {
                val options = BusStandManager.stops(applicationContext)
                picker.stopLayout.helperText = getString(R.string.bus_stand_picker_help)
                if (options.isEmpty()) {
                    picker.stopLayout.error = getString(R.string.bus_stand_no_stops)
                    return@launch
                }
                // Every choice carries its physical stop ID, even when the name is unique.
                val choices = options.map { it.copy(label = getString(R.string.bus_stand_stop_label, it.name, it.id)) }
                val chosen = pickerSelectedId?.let { id ->
                    choices.firstOrNull { it.id == id && it.label == pickerQuery }
                }
                pickerSelectedId = chosen?.id
                picker.stop.setAdapter(ArrayAdapter(this@BusStandActivity,
                    android.R.layout.simple_dropdown_item_1line, choices))
                picker.stop.isEnabled = true
                picker.stop.setOnItemClickListener { parent, _, position, _ ->
                    pickerSelectedId = (parent.getItemAtPosition(position) as EditorStopOption).id
                    picker.stop.dismissDropDown()
                    picker.root.requestFocus()
                }
                picker.stop.setOnClickListener { showPickerSuggestions(picker) }
                picker.stop.setOnFocusChangeListener { _, focused ->
                    if (focused && pickerSelectedId == null) showPickerSuggestions(picker)
                    else picker.stop.dismissDropDown()
                }
                if (pickerSelectedId == null) showPickerSuggestions(picker)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    isEnabled = true
                    setOnClickListener {
                        val selected = choices.firstOrNull { it.id == pickerSelectedId && it.label == pickerQuery }
                        if (selected == null) {
                            picker.stopLayout.error = getString(R.string.bus_stand_select_required)
                        } else {
                            // loadBoard validates the ID/name again under the snapshot lock.
                            preferences.selectStand(selected)
                            dialog.dismiss()
                            loadBoard()
                        }
                    }
                }
            } catch (e: SQLiteException) {
                picker.stopLayout.helperText = null
                picker.stopLayout.error = getString(R.string.bus_stand_load_failed)
            }
        }
    }

    private fun showPickerSuggestions(picker: DialogBusStandPickerBinding) {
        val field = picker.stop
        if (!field.isEnabled || !field.hasFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val adapter = field.adapter ?: return
        val filter = (adapter as? Filterable)?.filter ?: return
        val query = field.text.toString()
        filter.filter(query) { count ->
            if (count > 0 && pickerBinding === picker && field.adapter === adapter &&
                field.text.toString() == query && field.hasFocus() &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) field.showDropDown()
        }
    }
}
