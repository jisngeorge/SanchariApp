package com.sanchari.bus.ui.activity

import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.sanchari.bus.R
import com.sanchari.bus.data.local.StoredSeatJourney
import com.sanchari.bus.data.manager.SeatAvailability
import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.databinding.ActivitySeatBookingBinding

/** Adds a pending booking, or edits one that has not yet reached its boarding stop. */
class SeatBookingActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_SEAT = "booking_seat"
        private const val STATE_BOARDING = "booking_boarding"
        private const val STATE_ALIGHTING = "booking_alighting"
    }

    private lateinit var binding: ActivitySeatBookingBinding
    private lateinit var journeyId: String
    private var assignmentId: String? = null
    private var stored: StoredSeatJourney? = null
    private var seat: String? = null
    private var boarding = -1
    private var alighting = -1
    private var restored = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatBookingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        journeyId = intent.getStringExtra(EXTRA_JOURNEY_ID) ?: return finish()
        assignmentId = intent.getStringExtra(EXTRA_ASSIGNMENT_ID)
        binding.toolbar.title = getString(if (assignmentId == null) R.string.seat_add_booking else R.string.seat_edit)
        savedInstanceState?.let {
            restored = true
            seat = it.getString(STATE_SEAT)
            boarding = it.getInt(STATE_BOARDING, -1)
            alighting = it.getInt(STATE_ALIGHTING, -1)
        }
        if (seat == null) seat = intent.getStringExtra(EXTRA_SEAT)
        binding.seatChoice.setOnItemClickListener { parent, _, position, _ ->
            seat = parent.getItemAtPosition(position) as String
            renderChoices()
        }
        binding.boardingChoice.setOnItemClickListener { _, _, position, _ ->
            boarding = (stored?.journey?.currentVisit ?: 0) + position
            renderChoices()
        }
        binding.alightingChoice.setOnItemClickListener { _, _, position, _ ->
            alighting = boarding + 1 + position
            renderChoices()
        }
        binding.saveBooking.setOnClickListener { save() }
        loadJourney(journeyId) { show(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SEAT, seat)
        outState.putInt(STATE_BOARDING, boarding)
        outState.putInt(STATE_ALIGHTING, alighting)
    }

    private fun show(value: StoredSeatJourney) {
        val journey = value.journey
        if (journey.complete || journey.currentVisit >= journey.visits.lastIndex) {
            Toast.makeText(this, R.string.toast_seat_booking_closed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        stored = value
        binding.toolbar.subtitle = value.serviceName
        val id = assignmentId
        if (id != null) {
            val existing = journey.assignments.singleOrNull { it.id == id }
            if (existing == null || existing.kind != SeatAssignmentKind.BOOKING ||
                existing.status != SeatAssignmentStatus.PENDING || existing.boardingVisit < journey.currentVisit
            ) {
                Toast.makeText(this, R.string.toast_seat_booking_not_editable, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            binding.reference.isEnabled = false
            if (!restored) {
                binding.reference.setText(existing.id)
                binding.passengerName.setText(existing.passengerName.orEmpty())
                binding.passengerPhone.setText(existing.passengerPhone.orEmpty())
                seat = existing.seat
                boarding = existing.boardingVisit
                alighting = existing.alightingVisit
            }
        }
        binding.bookingContent.visibility = View.VISIBLE
        binding.saveBooking.isEnabled = true
        renderChoices()
    }

    private fun renderChoices() {
        val journey = stored?.journey ?: return
        val last = journey.visits.lastIndex
        if (seat !in journey.seats) seat = journey.seats.first()
        if (boarding !in journey.currentVisit until last) boarding = journey.currentVisit
        if (alighting !in boarding + 1..last) alighting = last
        setOptions(binding.seatChoice, journey.seats, journey.seats.indexOf(seat))
        setOptions(binding.boardingChoice, (journey.currentVisit until last).map { visitLabel(journey, it) },
            boarding - journey.currentVisit)
        setOptions(binding.alightingChoice, (boarding + 1..last).map { visitLabel(journey, it) }, alighting - boarding - 1)
        val selected = seat ?: return
        val check = assignmentId?.let { id -> journey.copy(assignments = journey.assignments.filterNot { it.id == id }) }
            ?: journey
        val free = SeatAvailability.availableSeats(check, boarding, alighting).contains(selected)
        binding.availabilityHelp.setTextColor(getColor(if (free) R.color.action_green else R.color.service_not_running))
        binding.availabilityHelp.text = if (free) {
            getString(R.string.seat_booking_free, selected, stopName(journey, boarding), stopName(journey, alighting))
        } else {
            val until = SeatAvailability.availableUntil(check, selected, boarding)
            if (until != null) getString(R.string.seat_booking_free_until, selected, stopName(journey, until))
            else getString(R.string.seat_booking_taken, selected, stopName(journey, boarding))
        }
    }

    private fun setOptions(field: MaterialAutoCompleteTextView, options: List<String>, selected: Int) {
        field.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, options))
        field.setText(options.getOrNull(selected).orEmpty(), false)
    }

    private fun save() {
        val journey: SeatJourney = stored?.journey ?: return
        val reference = binding.reference.text?.toString().orEmpty().trim()
        if (reference.isEmpty()) {
            binding.referenceLayout.error = getString(R.string.seat_enter_booking_id)
            return
        }
        binding.referenceLayout.error = null
        val selected = seat ?: return
        if (assignmentId == null && journey.assignments.any { it.id == reference }) {
            binding.referenceLayout.error = getString(R.string.seat_booking_id_used)
            return
        }
        val assignment = SeatAssignment(
            reference, selected, boarding, alighting, SeatAssignmentKind.BOOKING, SeatAssignmentStatus.PENDING,
            passengerName = binding.passengerName.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            passengerPhone = binding.passengerPhone.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        )
        mutate(journeyId, {
            if (assignmentId == null) SeatAvailability.addAssignment(it, assignment)
            else SeatAvailability.editPendingBooking(it, assignment)
        }) { finish() }
    }
}
