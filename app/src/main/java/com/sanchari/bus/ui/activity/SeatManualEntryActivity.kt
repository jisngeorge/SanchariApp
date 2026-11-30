package com.sanchari.bus.ui.activity

import android.content.Intent
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Filterable
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyImporter
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.databinding.ActivitySeatManualEntryBinding
import com.sanchari.bus.databinding.ItemSeatManualBookingBinding
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SeatManualEntryActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_BOOKINGS = "manual_bookings"
        private const val STATE_SERVICE = "manual_service"
        private const val STATE_NAMES = "manual_passenger_names"
        private const val STATE_PHONES = "manual_passenger_phones"
    }

    private lateinit var binding: ActivitySeatManualEntryBinding
    private val rows = mutableListOf<ItemSeatManualBookingBinding>()
    private var serviceId: String? = null
    private var linkedRoute: SeatJourneyImporter.LinkedRoute? = null
    private var stopNames = emptyList<String>()
    private var suggestionsJob: Job? = null
    private val setup = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) finish()
    }
    private val servicePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = result.data?.getStringExtra(EXTRA_SERVICE_ID)
        if (result.resultCode == RESULT_OK && selected != null) {
            serviceId = selected
            loadStopSuggestions()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatManualEntryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        serviceId = savedInstanceState?.getString(STATE_SERVICE)
        val restored = savedInstanceState?.getStringArrayList(STATE_BOOKINGS)
        val names = savedInstanceState?.getStringArrayList(STATE_NAMES)
        val phones = savedInstanceState?.getStringArrayList(STATE_PHONES)
        if (restored == null) addRow() else restored.chunked(3).forEachIndexed { index, values ->
            addRow(values, names?.getOrNull(index).orEmpty(), phones?.getOrNull(index).orEmpty())
        }
        binding.totalSeats.doAfterTextChanged { binding.totalSeatsLayout.error = null }
        binding.linkManualService.setOnClickListener {
            if (ready()) servicePicker.launch(Intent(this, SeatServicePickerActivity::class.java)
                .putExtra(EXTRA_MANUAL_ENTRY, true))
        }
        binding.unlinkManualService.setOnClickListener {
            if (ready()) {
                serviceId = null
                loadStopSuggestions()
            }
        }
        binding.retryManualStops.setOnClickListener { loadStopSuggestions() }
        binding.addManualBooking.setOnClickListener {
            if (ready()) {
                if (rows.size >= SeatImport.MAX_BOOKINGS) {
                    message(getString(R.string.seat_manual_booking_limit, SeatImport.MAX_BOOKINGS))
                } else {
                    val previous = rows.last()
                    val row = addRow(listOf("", value(previous.boardingStop), value(previous.alightingStop)))
                    row.seatNumber.requestFocus()
                    binding.manualScroll.post {
                        if (rows.lastOrNull() === row) binding.manualScroll.smoothScrollTo(0, row.root.bottom)
                    }
                }
            }
        }
        binding.continueManual.setOnClickListener { proceed() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!ready()) return
                val changed = serviceId != null || binding.totalSeats.text?.isNotBlank() == true ||
                    rows.any { row ->
                        listOf(row.seatNumber, row.boardingStop, row.alightingStop, row.passengerName, row.passengerPhone)
                            .any { value(it).isNotBlank() }
                    }
                if (changed) confirm(getString(R.string.seat_discard), getString(R.string.seat_manual_discard)) { finish() }
                else finish()
            }
        })
    }

    override fun onStart() {
        super.onStart()
        loadStopSuggestions()
    }

    override fun onResume() {
        super.onResume()
        rows.forEach { row ->
            showSuggestions(row.boardingStop)
            showSuggestions(row.alightingStop)
        }
    }

    override fun onPause() {
        rows.forEach { row ->
            row.boardingStop.dismissDropDown()
            row.alightingStop.dismissDropDown()
        }
        super.onPause()
    }

    override fun onStop() {
        suggestionsJob?.cancel()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SERVICE, serviceId)
        outState.putStringArrayList(STATE_BOOKINGS, ArrayList(rows.flatMap {
            listOf(value(it.seatNumber), value(it.boardingStop), value(it.alightingStop))
        }))
        outState.putStringArrayList(STATE_NAMES, ArrayList(rows.map { value(it.passengerName) }))
        outState.putStringArrayList(STATE_PHONES, ArrayList(rows.map { value(it.passengerPhone) }))
    }

    private fun value(field: android.widget.TextView) = field.text.toString().trim()

    private fun loadStopSuggestions() {
        suggestionsJob?.cancel()
        val selected = serviceId
        linkedRoute = null
        stopNames = emptyList()
        updateSuggestions()
        binding.manualStopsError.visibility = View.GONE
        binding.retryManualStops.visibility = View.GONE
        binding.manualServiceSummary.setText(R.string.seat_manual_stops_loading)
        binding.linkManualService.setText(if (selected == null) R.string.seat_link_timetable else R.string.seat_change_timetable)
        binding.unlinkManualService.visibility = if (selected == null) View.GONE else View.VISIBLE
        suggestionsJob = lifecycleScope.launch {
            try {
                if (selected == null) {
                    stopNames = withContext(Dispatchers.IO) {
                        SeatJourneyImporter.timetableOptions(applicationContext).stops.map { it.name }
                            .distinctBy(SeatImport::key)
                    }
                    binding.manualServiceSummary.setText(R.string.seat_manual_stop_search)
                    if (stopNames.isEmpty()) showStopError(R.string.seat_manual_stops_empty)
                } else {
                    val route = SeatJourneyImporter.timetableService(applicationContext, selected)
                    linkedRoute = route
                    if (route == null) {
                        binding.manualServiceSummary.setText(R.string.seat_route_missing)
                        showStopError(R.string.seat_manual_route_failed)
                    } else {
                        stopNames = route.visits.map { it.name }.distinctBy(SeatImport::key)
                        binding.manualServiceSummary.text = getString(R.string.seat_manual_linked_summary,
                            getString(R.string.seat_route_timetable, route.name),
                            getString(R.string.seat_route_summary, route.visits.first().name,
                                route.visits.last().name, route.visits.size))
                    }
                }
                if (stopNames.isNotEmpty()) {
                    binding.manualStopsError.visibility = View.GONE
                    binding.retryManualStops.visibility = View.GONE
                }
                updateSuggestions()
            } catch (e: SQLiteException) {
                binding.manualServiceSummary.setText(R.string.seat_manual_stop_search)
                showStopError(if (selected == null) R.string.seat_manual_stops_failed else R.string.seat_manual_route_failed)
            }
        }
    }

    private fun showStopError(message: Int) {
        binding.manualStopsError.setText(message)
        binding.manualStopsError.visibility = View.VISIBLE
        binding.retryManualStops.visibility = View.VISIBLE
    }

    private fun updateSuggestions() {
        rows.forEach { row ->
            setSuggestions(row.boardingStop)
            setSuggestions(row.alightingStop)
        }
    }

    private fun setSuggestions(field: MaterialAutoCompleteTextView) {
        field.dismissDropDown()
        field.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, stopNames))
        field.setOnFocusChangeListener { _, focused ->
            if (focused) showSuggestions(field) else field.dismissDropDown()
        }
        field.setOnClickListener { showSuggestions(field) }
        showSuggestions(field)
    }

    private fun showSuggestions(field: MaterialAutoCompleteTextView) {
        if (!field.hasFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            stopNames.isEmpty() || field.text.isEmpty()) return
        val query = field.text.toString()
        val adapter = field.adapter ?: return
        val filter = (adapter as? Filterable)?.filter ?: return
        filter.filter(query) { count ->
            if (count > 0 && field.hasFocus() && field.isAttachedToWindow &&
                field.adapter === adapter && field.text.toString() == query &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) field.showDropDown()
        }
    }

    private fun addRow(
        values: List<String> = listOf("", "", ""),
        passengerName: String = "",
        passengerPhone: String = ""
    ): ItemSeatManualBookingBinding {
        val row = ItemSeatManualBookingBinding.inflate(layoutInflater, binding.manualBookings, false)
        row.root.isSaveFromParentEnabled = false
        row.seatNumber.setText(values[0])
        row.boardingStop.setText(values[1], false)
        row.alightingStop.setText(values[2], false)
        row.passengerName.setText(passengerName)
        row.passengerPhone.setText(passengerPhone)
        setSuggestions(row.boardingStop)
        setSuggestions(row.alightingStop)
        row.seatNumber.doAfterTextChanged { row.seatNumberLayout.error = null }
        row.boardingStop.doAfterTextChanged {
            row.boardingStopLayout.error = null
            row.alightingStopLayout.error = null
        }
        row.alightingStop.doAfterTextChanged { row.alightingStopLayout.error = null }
        row.removeBooking.setOnClickListener {
            if (ready()) {
                rows.remove(row)
                binding.manualBookings.removeView(row.root)
                numberRows()
            }
        }
        rows += row
        binding.manualBookings.addView(row.root)
        numberRows()
        return row
    }

    private fun numberRows() {
        rows.forEachIndexed { index, row ->
            row.bookingNumber.text = getString(R.string.seat_manual_booking_number, index + 1)
            row.removeBooking.contentDescription = getString(R.string.seat_manual_remove, index + 1)
            row.removeBooking.visibility = if (rows.size == 1) View.GONE else View.VISIBLE
        }
    }

    private fun proceed() {
        if (!ready()) return
        if (serviceId != null && linkedRoute == null) {
            showStopError(R.string.seat_manual_route_failed)
            binding.retryManualStops.requestFocus()
            return
        }
        val total = value(binding.totalSeats).toIntOrNull()
        binding.totalSeatsLayout.error = when {
            total == null -> getString(R.string.seat_enter_total)
            total !in 1..SeatImport.MAX_SEATS -> getString(R.string.seat_total_range, SeatImport.MAX_SEATS)
            else -> null
        }
        var firstError: View? = if (binding.totalSeatsLayout.error != null) binding.totalSeats else null
        val bookings = JSONArray()
        rows.forEach { row ->
            val seat = value(row.seatNumber)
            val boarding = SeatImport.clean(value(row.boardingStop))
            val alighting = SeatImport.clean(value(row.alightingStop))
            row.seatNumberLayout.error = when {
                seat.isEmpty() -> getString(R.string.seat_manual_required)
                seat.length > SeatPlans.MAX_LABEL_LENGTH -> getString(R.string.seat_manual_seat_length, SeatPlans.MAX_LABEL_LENGTH)
                else -> null
            }
            row.boardingStopLayout.error = if (boarding.isEmpty()) getString(R.string.seat_manual_required) else null
            row.alightingStopLayout.error = when {
                alighting.isEmpty() -> getString(R.string.seat_manual_required)
                SeatImport.key(boarding) == SeatImport.key(alighting) -> getString(R.string.seat_manual_different_stops)
                else -> null
            }
            if (firstError == null) firstError = when {
                row.seatNumberLayout.error != null -> row.seatNumber
                row.boardingStopLayout.error != null -> row.boardingStop
                row.alightingStopLayout.error != null -> row.alightingStop
                else -> null
            }
            val booking = JSONObject().put("seat", seat).put("boardingStop", boarding).put("alightingStop", alighting)
            value(row.passengerName).takeIf { it.isNotEmpty() }?.let { booking.put("passengerName", it) }
            value(row.passengerPhone).takeIf { it.isNotEmpty() }?.let { booking.put("passengerPhone", it) }
            bookings.put(booking)
        }
        firstError?.let {
            it.requestFocus()
            return
        }
        val bytes = JSONObject().put("totalSeats", total).put("bookings", bookings).toString().toByteArray(Charsets.UTF_8)
        runOperation({ SeatJourneyImporter.stage(applicationContext, bytes) }) { staged ->
            setup.launch(Intent(this, SeatImportActivity::class.java)
                .putExtra(EXTRA_STAGED_PATH, staged.path)
                .putExtra(EXTRA_SERVICE_ID, serviceId)
                .putExtra(EXTRA_MANUAL_ENTRY, true))
        }
    }
}
