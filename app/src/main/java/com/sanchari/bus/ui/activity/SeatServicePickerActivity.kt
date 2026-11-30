package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyImporter
import com.sanchari.bus.data.manager.SeatBookingData
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatServiceMatch
import com.sanchari.bus.data.manager.SeatServiceRoute
import com.sanchari.bus.databinding.ActivitySeatServicePickerBinding
import com.sanchari.bus.databinding.ItemSeatServiceMatchBinding
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finds a timetable service for a booking file or before manual passenger entry. */
class SeatServicePickerActivity : SeatBaseActivity() {
    companion object {
        private const val MAX_RESULTS = 50
        private const val SEARCH_DELAY_MS = 150L
    }

    private lateinit var binding: ActivitySeatServicePickerBinding
    private var data: SeatBookingData? = null
    private var routes = emptyList<SeatServiceRoute>()
    private var search: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatServicePickerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        val path = intent.getStringExtra(EXTRA_STAGED_PATH)
        val manual = intent.getBooleanExtra(EXTRA_MANUAL_ENTRY, false)
        if (path == null && !manual) return finish()
        binding.serviceSearch.doAfterTextChanged { if (data != null) schedule(SEARCH_DELAY_MS) }
        runOperation({
            val file = if (path == null) SeatBookingData(emptyList()) else SeatJourneyImporter.load(applicationContext, path)
            file to SeatJourneyImporter.timetableRoutes(applicationContext).routes
        }, failure = { finish() }) { (file, all) ->
            data = file
            routes = all
            schedule(0)
        }
    }

    override fun onDestroy() {
        search?.cancel()
        super.onDestroy()
    }

    private fun schedule(wait: Long) {
        val file = data ?: return
        val query = binding.serviceSearch.text?.toString().orEmpty()
        search?.cancel()
        search = lifecycleScope.launch {
            delay(wait)
            val ranked = withContext(Dispatchers.Default) { SeatImport.rankServices(file, routes, query) }
            render(ranked, query.isNotBlank())
        }
    }

    private fun render(matches: List<SeatServiceMatch>, searching: Boolean) {
        binding.serviceResults.removeAllViews()
        binding.pickerSummary.text = when {
            matches.isEmpty() && searching -> getString(R.string.seat_no_service_search_results)
            matches.isEmpty() -> getString(R.string.seat_no_service_matches)
            matches.size > MAX_RESULTS -> getString(R.string.seat_service_matches_limited, matches.size, MAX_RESULTS)
            else -> resources.getQuantityString(R.plurals.seat_service_matches, matches.size, matches.size)
        }
        matches.take(MAX_RESULTS).forEach { match ->
            val card = ItemSeatServiceMatchBinding.inflate(layoutInflater, binding.serviceResults, true)
            card.matchName.text = match.serviceName
            card.matchType.text = match.busType.ifBlank { getString(R.string.seat_unknown_type) }
            card.matchRoute.text = getString(
                R.string.seat_route_summary, match.visits.first().name, match.visits.last().name, match.visits.size
            )
            card.matchReasons.text = if (intent.getBooleanExtra(EXTRA_MANUAL_ENTRY, false)) {
                match.referenceTime?.let { getString(R.string.seat_reason_time, TimetableTimeFormatter.format(it)) }.orEmpty()
            } else reasons(match)
            card.matchReasons.setTextColor(
                getColor(if (match.fitsBookings) R.color.brand_primary else R.color.service_not_running)
            )
            card.root.contentDescription = listOf(
                match.serviceName, card.matchType.text, card.matchRoute.text, card.matchReasons.text
            ).joinToString(". ")
            card.root.setOnClickListener {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_SERVICE_ID, match.serviceId))
                finish()
            }
        }
    }

    private fun reasons(match: SeatServiceMatch): String {
        val reasons = mutableListOf(
            if (match.fitsBookings) getString(R.string.seat_reason_route)
            else getString(R.string.seat_reason_partial_route, match.matchedStops)
        )
        when (match.nameScore) {
            2 -> reasons += getString(R.string.seat_reason_name)
            1 -> reasons += getString(R.string.seat_reason_name_partial)
        }
        if (match.typeMatches) reasons += getString(R.string.seat_reason_type)
        match.referenceTime?.let { time ->
            reasons += match.timeDifference?.let {
                getString(R.string.seat_reason_time_difference, TimetableTimeFormatter.format(time), it)
            } ?: getString(R.string.seat_reason_time, TimetableTimeFormatter.format(time))
        }
        return reasons.joinToString(" · ")
    }
}
