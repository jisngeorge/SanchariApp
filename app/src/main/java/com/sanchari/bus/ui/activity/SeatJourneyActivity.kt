package com.sanchari.bus.ui.activity

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.local.StoredSeatJourney
import com.sanchari.bus.data.manager.SeatAvailability
import com.sanchari.bus.data.manager.SeatAvailability.SeatStatus
import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.databinding.ActivitySeatJourneyBinding
import com.sanchari.bus.databinding.ItemSeatBoxBinding
import com.sanchari.bus.databinding.ItemSeatDueBinding

/** Conductor dashboard for one journey: current stop, due actions and the colour-coded seat grid. */
class SeatJourneyActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_FROM = "from_visit"
        private const val STATE_TO = "to_visit"
        private const val COMPACT_COLUMNS = 6
    }

    private lateinit var binding: ActivitySeatJourneyBinding
    private lateinit var journeyId: String
    private var stored: StoredSeatJourney? = null
    private var fromVisit = -1
    private var toVisit = -1
    private val seatAdapter = SeatAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatJourneyBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        journeyId = intent.getStringExtra(EXTRA_JOURNEY_ID) ?: return finish()
        fromVisit = savedInstanceState?.getInt(STATE_FROM, -1) ?: -1
        toVisit = savedInstanceState?.getInt(STATE_TO, -1) ?: -1
        binding.actionComplete.setOnClickListener { setComplete(true) }
        binding.actionReopen.setOnClickListener { setComplete(false) }
        binding.actionDelete.setOnClickListener { delete() }
        binding.seatGrid.adapter = seatAdapter
        binding.previousStop.setOnClickListener { stored?.let { moveTo(it.journey.currentVisit - 1) } }
        binding.nextStop.setOnClickListener { stored?.let { moveTo(it.journey.currentVisit + 1) } }
        binding.currentStop.setOnItemClickListener { _, _, position, _ -> moveTo(position) }
        binding.fromStop.setOnItemClickListener { _, _, position, _ ->
            val journey = stored?.journey ?: return@setOnItemClickListener
            fromVisit = journey.currentVisit + position
            if (toVisit <= fromVisit) toVisit = journey.visits.lastIndex
            render()
        }
        binding.toStop.setOnItemClickListener { _, _, position, _ ->
            toVisit = fromVisit + 1 + position
            render()
        }
        binding.addBooking.setOnClickListener {
            if (ready()) startActivity(Intent(this, SeatBookingActivity::class.java).putExtra(EXTRA_JOURNEY_ID, journeyId))
        }
    }

    override fun onStart() {
        super.onStart()
        if (!busy) loadJourney(journeyId) { show(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_FROM, fromVisit)
        outState.putInt(STATE_TO, toVisit)
    }

    private fun show(value: StoredSeatJourney) {
        stored = value
        render()
    }

    private fun render() {
        val value = stored ?: return
        val journey = value.journey
        val last = journey.visits.lastIndex
        if (fromVisit !in journey.currentVisit until last) fromVisit = minOf(journey.currentVisit, last)
        if (toVisit !in fromVisit + 1..last) toVisit = last
        binding.journeyContent.visibility = View.VISIBLE
        binding.toolbar.title = value.serviceName
        binding.toolbar.subtitle = journeySubtitle(value)
        binding.actionComplete.visibility = if (journey.complete) View.GONE else View.VISIBLE
        binding.actionReopen.visibility = if (journey.complete) View.VISIBLE else View.GONE
        binding.completeBanner.visibility = if (journey.complete) View.VISIBLE else View.GONE
        binding.temporaryBanner.visibility = if (value.temporary) View.VISIBLE else View.GONE
        binding.addBooking.visibility = if (journey.complete || journey.currentVisit >= last) View.GONE else View.VISIBLE

        setOptions(binding.currentStop, journey.visits.indices.map { visitLabel(journey, it) }, journey.currentVisit)
        binding.currentStop.isEnabled = !journey.complete
        binding.previousStop.isEnabled = !journey.complete && journey.currentVisit > 0
        binding.nextStop.isEnabled = !journey.complete && journey.currentVisit < last
        renderDue(journey)
        renderGrid(journey)
    }

    private fun setOptions(field: MaterialAutoCompleteTextView, options: List<String>, selected: Int) {
        field.setAdapter(NoFilterAdapter(options))
        field.setText(options.getOrNull(selected).orEmpty(), false)
    }

    private fun renderGrid(journey: SeatJourney) {
        val last = journey.visits.lastIndex
        val atEnd = fromVisit >= last
        binding.segmentControls.visibility = if (atEnd) View.GONE else View.VISIBLE
        if (!atEnd) {
            setOptions(binding.fromStop, (journey.currentVisit until last).map { visitLabel(journey, it) },
                fromVisit - journey.currentVisit)
            setOptions(binding.toStop, (fromVisit + 1..last).map { visitLabel(journey, it) }, toVisit - fromVisit - 1)
        }
        val states = SeatAvailability.states(journey, fromVisit, if (atEnd) last else toVisit)
        val free = states.count { it.status == SeatStatus.FREE }
        binding.freeSummary.text = if (atEnd) getString(R.string.seat_last_stop_summary)
        else getString(R.string.seat_free_summary, free, journey.seats.size,
            stopName(journey, fromVisit), stopName(journey, toVisit))
        renderLegend(states.map { it.status }.toSet())
        val layout = SeatAvailability.effectiveLayout(journey)
        val aisle = layout.aisleColumn
        val spans = if (aisle == null) layout.columns else layout.columns * 2 - 1
        val manager = binding.seatGrid.layoutManager as? GridLayoutManager
            ?: GridLayoutManager(this, spans).also { binding.seatGrid.layoutManager = it }
        manager.spanCount = spans
        // The aisle is half as wide as a seat, like the gangway in a bus.
        manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = when {
                aisle == null -> 1
                position % layout.columns == aisle -> 1
                else -> 2
            }
        }
        val seatColumns = if (aisle == null) layout.columns else layout.columns - 1
        seatAdapter.submit(journey, layout.cells, states.associateBy { it.seat }, seatColumns > COMPACT_COLUMNS)
    }

    private fun renderLegend(present: Set<SeatStatus>) {
        binding.legend.removeAllViews()
        SeatStatus.values().filter { it in present || it != SeatStatus.ENDED && it != SeatStatus.ATTENTION }
            .forEach { status ->
                val (fill, outline) = statusColors(status)
                binding.legend.addView(Chip(this).apply {
                    text = statusName(status)
                    isClickable = false
                    isFocusable = false
                    setEnsureMinTouchTargetSize(false)
                    chipBackgroundColor = ColorStateList.valueOf(getColor(fill))
                    chipStrokeColor = ColorStateList.valueOf(getColor(outline))
                    chipStrokeWidth = resources.displayMetrics.density * 1.5f
                    setTextColor(getColor(R.color.seat_text))
                })
            }
    }

    private fun renderDue(journey: SeatJourney) {
        binding.dueList.removeAllViews()
        val due = journey.assignments.mapNotNull { assignment -> dueItem(journey, assignment) }
            .sortedWith(compareBy({ it.priority }, { it.assignment.seat }))
        binding.nothingDue.visibility = if (due.isEmpty()) View.VISIBLE else View.GONE
        due.forEach { item ->
            val row = ItemSeatDueBinding.inflate(layoutInflater, binding.dueList, true)
            val assignment = item.assignment
            row.dueTitle.text = getString(R.string.seat_due_title, assignment.seat, getString(item.title))
            row.dueDetail.text = listOfNotNull(
                assignmentTitle(assignment), assignment.passengerName,
                getString(R.string.seat_segment, stopName(journey, assignment.boardingVisit),
                    stopName(journey, assignment.alightingVisit))
            ).joinToString(" · ")
            row.root.setOnClickListener { openSeat(assignment.seat) }
            val action = item.action
            if (action == null || journey.complete) {
                row.dueAction.visibility = View.GONE
            } else {
                row.dueAction.text = getString(action.label)
                row.dueAction.contentDescription = getString(R.string.seat_action_for_seat, getString(action.label), assignment.seat)
                row.dueAction.setOnClickListener {
                    val change = { change(assignment, action.status) }
                    if (action.confirm) confirm(getString(action.label), getString(R.string.seat_confirm_status), change)
                    else change()
                }
            }
        }
    }

    private data class DueAction(val label: Int, val status: SeatAssignmentStatus, val confirm: Boolean)
    private data class DueItem(val assignment: SeatAssignment, val title: Int, val priority: Int, val action: DueAction?)

    private fun dueItem(journey: SeatJourney, assignment: SeatAssignment): DueItem? =
        when (SeatAvailability.warning(journey, assignment)) {
            SeatAvailability.SeatWarning.OVERDUE_ONBOARD -> DueItem(
                assignment,
                if (assignment.alightingVisit == journey.currentVisit) R.string.seat_due_gets_off else R.string.seat_due_overdue_off,
                0, DueAction(R.string.seat_action_got_off, SeatAssignmentStatus.ALIGHTED, false)
            )
            SeatAvailability.SeatWarning.OVERDUE_PENDING -> DueItem(
                assignment, R.string.seat_due_not_boarded, 1,
                DueAction(R.string.seat_action_no_show, SeatAssignmentStatus.NO_SHOW, true)
            )
            SeatAvailability.SeatWarning.INCONSISTENT -> DueItem(assignment, R.string.seat_due_review, 1, null)
            null -> if (assignment.status == SeatAssignmentStatus.PENDING && assignment.boardingVisit == journey.currentVisit) {
                DueItem(assignment, R.string.seat_due_boards, 2,
                    DueAction(R.string.seat_action_boarded, SeatAssignmentStatus.BOARDED, false))
            } else null
        }

    private fun change(assignment: SeatAssignment, status: SeatAssignmentStatus) {
        mutate(journeyId, { journey ->
            SeatAvailability.changeStatus(journey, assignment.id, status,
                journey.currentVisit.takeIf { status == SeatAssignmentStatus.ALIGHTED })
        }) { show(it) }
    }

    private fun moveTo(visit: Int) {
        val journey = stored?.journey ?: return
        if (visit == journey.currentVisit || visit !in journey.visits.indices) return
        mutate(journeyId, { SeatAvailability.setCurrentVisit(it, visit) }) {
            fromVisit = it.journey.currentVisit
            toVisit = it.journey.visits.lastIndex
            show(it)
        }
    }

    private fun setComplete(complete: Boolean) {
        val title = getString(if (complete) R.string.seat_complete else R.string.seat_reopen)
        val text = getString(if (complete) R.string.seat_complete_confirm else R.string.seat_reopen_confirm)
        confirm(title, text) { mutate(journeyId, { SeatAvailability.setComplete(it, complete) }) { show(it) } }
    }

    private fun delete() {
        confirm(getString(R.string.seat_delete_journey), getString(R.string.seat_delete_confirm)) {
            runOperation({ SeatJourneyStore(applicationContext).use { it.delete(journeyId) } }) { finish() }
        }
    }

    private fun openSeat(seat: String) {
        if (!ready()) return
        startActivity(
            Intent(this, SeatDetailsActivity::class.java)
                .putExtra(EXTRA_JOURNEY_ID, journeyId)
                .putExtra(EXTRA_SEAT, seat)
                .putExtra(EXTRA_FROM, fromVisit)
                .putExtra(EXTRA_TO, toVisit)
        )
    }

    /** Dropdown adapter that always lists every option, even when the field shows a selection. */
    private inner class NoFilterAdapter(private val options: List<String>) :
        ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, options) {
        override fun getFilter() = object : android.widget.Filter() {
            override fun performFiltering(constraint: CharSequence?) =
                FilterResults().apply { values = options; count = options.size }
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) = notifyDataSetChanged()
        }
    }

    private inner class SeatAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var journey: SeatJourney? = null
        private var cells = emptyList<String?>()
        private var states = emptyMap<String, SeatAvailability.SeatState>()
        private var compact = false

        override fun getItemViewType(position: Int) = if (cells[position] == null) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 0) object : RecyclerView.ViewHolder(View(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }) {}
            else SeatHolder(ItemSeatBoxBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = cells.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder !is SeatHolder) return
            val seat = cells[position] ?: return
            val state = states[seat] ?: return
            val journey = journey ?: return
            val (fill, outline) = statusColors(state.status)
            val box = holder.box
            box.root.setCardBackgroundColor(getColor(fill))
            box.root.strokeColor = getColor(outline)
            box.seatLabel.text = seat
            box.seatStatus.text = statusName(state.status)
            box.seatDetail.visibility = if (compact) View.GONE else View.VISIBLE
            box.seatDetail.text = when (state.status) {
                SeatStatus.FREE, SeatStatus.PARTLY_FREE ->
                    state.freeUntil?.let { getString(R.string.seat_box_until, stopName(journey, it)) }
                SeatStatus.BOOKED, SeatStatus.OCCUPIED ->
                    state.nextFree?.let { getString(R.string.seat_box_free_at, stopName(journey, it)) }
                else -> null
            }.orEmpty()
            box.root.contentDescription = getString(
                R.string.seat_box_description, seat, stateDescription(journey, state, fromVisit, toVisit)
            )
            box.root.setOnClickListener { openSeat(seat) }
        }

        fun submit(journey: SeatJourney, cells: List<String?>, states: Map<String, SeatAvailability.SeatState>, compact: Boolean) {
            this.journey = journey
            this.cells = cells
            this.states = states
            this.compact = compact
            notifyDataSetChanged()
        }
    }

    private class SeatHolder(val box: ItemSeatBoxBinding) : RecyclerView.ViewHolder(box.root)
}
