package com.sanchari.bus.ui.activity

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import com.google.android.material.chip.Chip
import com.sanchari.bus.R
import com.sanchari.bus.data.local.StoredSeatJourney
import com.sanchari.bus.data.manager.SeatAvailability
import com.sanchari.bus.data.manager.SeatAvailability.SeatStatus
import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.databinding.ActivitySeatDetailsBinding
import com.sanchari.bus.databinding.ItemSeatAssignmentBinding
import java.util.UUID

/** One seat: availability, walk-on allocation and every booking or occupancy recorded for it. */
class SeatDetailsActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_WALK_ON_STOP = "walk_on_stop"
    }

    private lateinit var binding: ActivitySeatDetailsBinding
    private lateinit var journeyId: String
    private lateinit var seat: String
    private var fromVisit = -1
    private var toVisit = -1
    private var walkOnStop = -1
    private var stored: StoredSeatJourney? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        journeyId = intent.getStringExtra(EXTRA_JOURNEY_ID) ?: return finish()
        seat = intent.getStringExtra(EXTRA_SEAT) ?: return finish()
        fromVisit = intent.getIntExtra(EXTRA_FROM, -1)
        toVisit = intent.getIntExtra(EXTRA_TO, -1)
        walkOnStop = savedInstanceState?.getInt(STATE_WALK_ON_STOP, -1) ?: -1
        binding.toolbar.title = getString(R.string.seat_label, seat)
        binding.allocate.setOnClickListener { allocate() }
        binding.addSeatBooking.setOnClickListener {
            if (ready()) startActivity(
                Intent(this, SeatBookingActivity::class.java)
                    .putExtra(EXTRA_JOURNEY_ID, journeyId).putExtra(EXTRA_SEAT, seat)
            )
        }
    }

    override fun onStart() {
        super.onStart()
        if (!busy) loadJourney(journeyId) { show(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_WALK_ON_STOP, walkOnStop)
    }

    private fun show(value: StoredSeatJourney) {
        if (seat !in value.journey.seats) return finish()
        stored = value
        render()
    }

    private fun render() {
        val value = stored ?: return
        val journey = value.journey
        val last = journey.visits.lastIndex
        if (fromVisit !in journey.currentVisit until last) fromVisit = minOf(journey.currentVisit, last)
        if (toVisit !in fromVisit + 1..last) toVisit = last
        binding.toolbar.subtitle = value.serviceName
        binding.detailsContent.visibility = View.VISIBLE
        renderStatus(journey)
        renderWalkOn(journey)
        renderAssignments(journey)
        binding.addSeatBooking.visibility =
            if (journey.complete || journey.currentVisit >= last) View.GONE else View.VISIBLE
    }

    private fun renderStatus(journey: SeatJourney) {
        val last = journey.visits.lastIndex
        val state = SeatAvailability.states(journey, fromVisit, if (fromVisit >= last) last else toVisit)
            .first { it.seat == seat }
        val (fill, outline) = statusColors(state.status)
        binding.statusCard.setCardBackgroundColor(getColor(fill))
        binding.statusCard.strokeColor = getColor(outline)
        binding.statusTitle.text = getString(R.string.seat_status_title, seat, statusName(state.status))
        binding.statusText.text = if (fromVisit >= last) stateDescription(journey, state, last, last)
        else getString(R.string.seat_for_segment, stopName(journey, fromVisit), stopName(journey, toVisit)) +
            "\n" + stateDescription(journey, state, fromVisit, toVisit)
        binding.currentAvailability.text = currentAvailability(journey)
    }

    private fun currentAvailability(journey: SeatJourney): String {
        if (journey.complete) return getString(R.string.seat_finished)
        val current = journey.currentVisit
        if (current >= journey.visits.lastIndex) return getString(R.string.seat_last_stop_summary)
        val until = SeatAvailability.availableUntil(journey, seat, current)
        return if (until != null) {
            getString(R.string.seat_now_free_until, stopName(journey, current), stopName(journey, until))
        } else {
            SeatAvailability.nextAvailableFrom(journey, seat, current)
                ?.let { getString(R.string.seat_now_taken_free_from, stopName(journey, current), stopName(journey, it)) }
                ?: getString(R.string.seat_now_taken, stopName(journey, current))
        }
    }

    private fun renderWalkOn(journey: SeatJourney) {
        val current = journey.currentVisit
        val until = if (journey.complete || current >= journey.visits.lastIndex) null
        else SeatAvailability.availableUntil(journey, seat, current)
        binding.walkOnSection.visibility = if (until == null) View.GONE else View.VISIBLE
        if (until == null) return
        if (walkOnStop !in current + 1..until) walkOnStop = if (toVisit in current + 1..until) toVisit else until
        val options = (current + 1..until).map { visitLabel(journey, it) }
        binding.walkOnStop.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, options))
        binding.walkOnStop.setText(options[walkOnStop - current - 1], false)
        binding.walkOnStop.setOnItemClickListener { _, _, position, _ ->
            walkOnStop = current + 1 + position
            renderWalkOn(journey)
        }
        binding.walkOnIntro.text = getString(R.string.seat_walk_on_intro, stopName(journey, current))
        val vacate = until < journey.visits.lastIndex
        binding.vacateWarning.visibility = if (vacate) View.VISIBLE else View.GONE
        binding.vacateWarning.text = getString(R.string.seat_vacate_warning, stopName(journey, until))
    }

    private fun allocate() {
        val journey = stored?.journey ?: return
        val assignment = SeatAssignment(
            "W-${UUID.randomUUID().toString().take(8)}", seat, journey.currentVisit, walkOnStop,
            SeatAssignmentKind.WALK_ON, SeatAssignmentStatus.BOARDED
        )
        mutate(journeyId, { SeatAvailability.addAssignment(it, assignment) }) {
            walkOnStop = -1
            show(it)
            message(getString(R.string.seat_allocated, seat, stopName(it.journey, assignment.alightingVisit)))
        }
    }

    private fun renderAssignments(journey: SeatJourney) {
        binding.assignments.removeAllViews()
        val assignments = journey.assignments.filter { it.seat == seat }
            .sortedWith(compareBy({ it.boardingVisit }, { it.alightingVisit }, { it.id }))
        binding.noAssignments.visibility = if (assignments.isEmpty()) View.VISIBLE else View.GONE
        assignments.forEach { renderAssignment(journey, it) }
    }

    private fun renderAssignment(journey: SeatJourney, assignment: SeatAssignment) {
        val card = ItemSeatAssignmentBinding.inflate(layoutInflater, binding.assignments, true)
        val warning = SeatAvailability.warning(journey, assignment)
        card.assignmentTitle.text = assignmentTitle(assignment)
        card.assignmentStatus.text = statusLabel(assignment.status)
        val badge = when {
            warning != null -> SeatStatus.ATTENTION
            assignment.status == SeatAssignmentStatus.PENDING -> SeatStatus.BOOKED
            assignment.status == SeatAssignmentStatus.BOARDED -> SeatStatus.OCCUPIED
            else -> SeatStatus.ENDED
        }
        card.assignmentStatus.background = null
        card.assignmentStatus.setBackgroundColor(getColor(statusColors(badge).first))
        card.assignmentSegment.text = getString(
            R.string.seat_segment_times, stopName(journey, assignment.boardingVisit),
            visitTime(journey.visits[assignment.boardingVisit]), stopName(journey, assignment.alightingVisit),
            visitTime(journey.visits[assignment.alightingVisit])
        )
        val passenger = listOfNotNull(assignment.passengerName, assignment.passengerPhone).joinToString(" · ")
        card.assignmentPassenger.text = passenger.ifEmpty { getString(R.string.seat_no_passenger_details) }
        card.assignmentPassenger.visibility =
            if (passenger.isEmpty() && assignment.kind == SeatAssignmentKind.WALK_ON) View.GONE else View.VISIBLE
        assignment.actualAlightingVisit?.let {
            card.assignmentNote.visibility = View.VISIBLE
            card.assignmentNote.text = getString(R.string.seat_alighted_at, stopName(journey, it))
        }
        warning?.let {
            card.assignmentWarning.visibility = View.VISIBLE
            card.assignmentWarning.text = warningLabel(it)
        }
        assignment.passengerPhone?.let { phone ->
            addAction(card, getString(R.string.seat_call), R.drawable.ic_phone) { dial(phone) }
        }
        if (!journey.complete) addStatusActions(card, journey, assignment)
        card.assignmentActions.visibility = if (card.assignmentActions.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun addStatusActions(card: ItemSeatAssignmentBinding, journey: SeatJourney, assignment: SeatAssignment) {
        val current = journey.currentVisit
        val booking = assignment.kind == SeatAssignmentKind.BOOKING
        fun action(label: Int, status: SeatAssignmentStatus, needsConfirm: Boolean) =
            addAction(card, getString(label), null) {
                val run = { change(assignment, status) }
                if (needsConfirm) confirm(getString(label), getString(R.string.seat_confirm_status), run) else run()
            }
        when (assignment.status) {
            SeatAssignmentStatus.PENDING -> {
                if (current >= assignment.boardingVisit && current < assignment.alightingVisit) {
                    action(R.string.seat_action_boarded, SeatAssignmentStatus.BOARDED, false)
                }
                if (current >= assignment.boardingVisit) action(R.string.seat_action_no_show, SeatAssignmentStatus.NO_SHOW, true)
                action(R.string.seat_cancel_booking, SeatAssignmentStatus.CANCELLED, true)
                if (assignment.boardingVisit >= current) {
                    addAction(card, getString(R.string.seat_edit), null) {
                        if (ready()) startActivity(
                            Intent(this, SeatBookingActivity::class.java)
                                .putExtra(EXTRA_JOURNEY_ID, journeyId)
                                .putExtra(EXTRA_ASSIGNMENT_ID, assignment.id)
                        )
                    }
                }
            }
            SeatAssignmentStatus.BOARDED -> {
                if (current > assignment.boardingVisit) {
                    action(R.string.seat_action_got_off, SeatAssignmentStatus.ALIGHTED, false)
                }
                if (booking) action(R.string.seat_undo_boarding, SeatAssignmentStatus.PENDING, true)
                else if (current == assignment.boardingVisit) {
                    action(R.string.seat_undo_walk_on, SeatAssignmentStatus.CANCELLED, true)
                }
            }
            SeatAssignmentStatus.NO_SHOW, SeatAssignmentStatus.CANCELLED ->
                if (booking) action(R.string.seat_restore_pending, SeatAssignmentStatus.PENDING, true)
            SeatAssignmentStatus.ALIGHTED -> action(R.string.seat_undo_alighting, SeatAssignmentStatus.BOARDED, true)
        }
    }

    private fun addAction(card: ItemSeatAssignmentBinding, label: String, icon: Int?, onClick: () -> Unit) {
        card.assignmentActions.addView(Chip(this).apply {
            text = label
            icon?.let {
                chipIcon = androidx.appcompat.content.res.AppCompatResources.getDrawable(this@SeatDetailsActivity, it)
                chipIconTint = ColorStateList.valueOf(getColor(R.color.brand_primary))
            }
            setOnClickListener { onClick() }
        })
    }

    private fun change(assignment: SeatAssignment, status: SeatAssignmentStatus) {
        mutate(journeyId, { journey ->
            SeatAvailability.changeStatus(journey, assignment.id, status,
                journey.currentVisit.takeIf { status == SeatAssignmentStatus.ALIGHTED })
        }) { show(it) }
    }

    private fun dial(phone: String) {
        try {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)))
        } catch (e: ActivityNotFoundException) {
            message(getString(R.string.seat_no_dialer))
        }
    }
}
