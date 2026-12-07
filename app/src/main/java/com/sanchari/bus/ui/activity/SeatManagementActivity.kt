package com.sanchari.bus.ui.activity

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.local.StoredSeatJourney
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.databinding.ActivitySeatManagementBinding
import com.sanchari.bus.databinding.ItemSeatJourneyBinding
import com.sanchari.bus.ui.helper.AppNavigation

/** Seat Management home: saved journeys, manual entry and booking-file import. */
class SeatManagementActivity : SeatBaseActivity() {
    private lateinit var binding: ActivitySeatManagementBinding
    private val adapter = JourneyAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatManagementBinding.inflate(layoutInflater)
        AppNavigation.install(this, binding.root, binding.toolbar)
        binding.toolbar.inflateMenu(R.menu.menu_seat_management)
        binding.toolbar.overflowIcon = binding.toolbar.overflowIcon?.mutate()?.apply {
            setTint(Color.WHITE)
        }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_booking_file_guide -> {
                    startActivity(Intent(this, SeatBookingFileGuideActivity::class.java))
                    true
                }
                else -> false
            }
        }
        binding.journeys.layoutManager = LinearLayoutManager(this)
        binding.journeys.adapter = adapter
        binding.importJourney.setOnClickListener {
            if (ready()) startActivity(Intent(this, SeatImportActivity::class.java))
        }
        binding.manualJourney.setOnClickListener {
            if (ready()) startActivity(Intent(this, SeatManualEntryActivity::class.java))
        }
        binding.openPlans.setOnClickListener {
            if (ready()) startActivity(Intent(this, SeatPlansActivity::class.java))
        }
        binding.openLocalServices.setOnClickListener {
            if (ready()) startActivity(Intent(this, SeatLocalServicesActivity::class.java))
        }
    }

    override fun onStart() {
        super.onStart()
        if (busy) return
        runOperation({ SeatJourneyStore(applicationContext).use { it.list() } }) { journeys ->
            adapter.submit(journeys.sortedWith(compareBy<StoredSeatJourney> { it.journey.complete }
                .thenByDescending { it.operatingDate }.thenBy { it.serviceName }))
            binding.emptyJourneys.visibility = if (journeys.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun open(journey: StoredSeatJourney) {
        if (!ready()) return
        startActivity(Intent(this, SeatJourneyActivity::class.java).putExtra(EXTRA_JOURNEY_ID, journey.id))
    }

    private inner class JourneyAdapter : RecyclerView.Adapter<JourneyAdapter.Holder>() {
        private var rows = emptyList<StoredSeatJourney>()

        inner class Holder(val item: ItemSeatJourneyBinding) : RecyclerView.ViewHolder(item.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemSeatJourneyBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val stored = rows[position]
            val journey = stored.journey
            val bookings = journey.assignments.count { it.kind == SeatAssignmentKind.BOOKING }
            val aboard = journey.assignments.count { it.status == SeatAssignmentStatus.BOARDED }
            holder.item.journeyName.text = stored.serviceName
            holder.item.journeyMeta.text = getString(
                R.string.seat_journey_meta, journeySubtitle(stored),
                journey.visits.first().name, journey.visits.last().name
            )
            holder.item.journeyProgress.text = getString(
                R.string.seat_journey_progress, journey.seats.size, bookings, aboard,
                stopName(journey, journey.currentVisit)
            )
            val badges = listOfNotNull(
                getString(R.string.seat_temporary_badge).takeIf { stored.temporary },
                getString(R.string.seat_finished).takeIf { journey.complete }
            )
            holder.item.journeyBadges.visibility = if (badges.isEmpty()) View.GONE else View.VISIBLE
            holder.item.journeyBadges.text = badges.joinToString(" · ")
            holder.item.root.setOnClickListener { open(stored) }
        }

        fun submit(values: List<StoredSeatJourney>) {
            rows = values
            notifyDataSetChanged()
        }
    }
}
