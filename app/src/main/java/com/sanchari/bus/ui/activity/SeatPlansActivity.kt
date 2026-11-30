package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatPlan
import com.sanchari.bus.databinding.ActivitySeatLibraryBinding
import com.sanchari.bus.databinding.ItemSeatLibraryBinding
import kotlinx.serialization.json.Json

/**
 * Seat plan library: the two default plans and the conductor's saved plans. With
 * [EXTRA_PICK] it returns the chosen plan to the import page.
 */
class SeatPlansActivity : SeatBaseActivity() {
    private lateinit var binding: ActivitySeatLibraryBinding
    private var pick = false
    private var requiredCount: Int? = null
    private var booked = emptyArray<String>()

    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (pick && result.resultCode == RESULT_OK && data != null) {
            setResult(RESULT_OK, data)
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        pick = intent.getBooleanExtra(EXTRA_PICK, false)
        requiredCount = intent.getIntExtra(EXTRA_SEAT_COUNT, 0).takeIf { it > 0 }
        booked = intent.getStringArrayExtra(EXTRA_BOOKED_SEATS)?.filterNotNull()?.toTypedArray() ?: emptyArray()
        binding.toolbar.setTitle(if (pick) R.string.seat_plans_choose_title else R.string.seat_plans_title)
        binding.libraryIntro.setText(if (pick) R.string.seat_plans_pick_intro else R.string.seat_plans_intro)
        binding.libraryNew.setText(R.string.seat_plan_new)
        binding.libraryNew.setOnClickListener { newPlan() }
        binding.firstHeading.visibility = View.VISIBLE
        binding.firstHeading.setText(R.string.seat_plans_defaults)
        binding.secondHeading.setText(R.string.seat_plans_saved)
        binding.emptyList.setText(R.string.seat_plans_empty)
    }

    override fun onStart() {
        super.onStart()
        if (busy || isFinishing) return
        runOperation({ SeatJourneyStore(applicationContext).use { it.listPlans() } }) { saved ->
            render(binding.firstList, builtIns(), saved = false)
            render(binding.secondList, saved, saved = true)
            binding.emptyList.visibility = if (saved.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun builtIns() = listOf(
        SeatPlan(SeatPlans.DEFAULT_49, getString(R.string.seat_plan_default_49), SeatPlans.default49()),
        SeatPlan(SeatPlans.DEFAULT_40, getString(R.string.seat_plan_default_40), SeatPlans.default40())
    )

    private fun render(container: LinearLayout, plans: List<SeatPlan>, saved: Boolean) {
        container.removeAllViews()
        plans.forEach { plan ->
            val item = ItemSeatLibraryBinding.inflate(layoutInflater, container, true)
            val count = SeatPlans.seatCount(plan.layout)
            item.itemTitle.text = plan.name
            item.itemSubtitle.text = describe(plan.layout)
            val warning = when {
                !pick -> null
                requiredCount != null && requiredCount != count -> getString(R.string.seat_plan_other_count, requiredCount)
                SeatPlans.missingSeats(plan.layout, booked.toList()).isNotEmpty() -> getString(R.string.seat_plan_lacks_booked)
                else -> null
            }
            item.itemStatus.visibility = if (warning == null) View.GONE else View.VISIBLE
            item.itemStatus.text = warning
            item.itemStatus.setTextColor(getColor(R.color.service_not_running))
            item.itemActions.visibility = if (pick) View.VISIBLE else View.GONE
            item.itemExport.visibility = View.GONE
            item.itemDelete.visibility = View.GONE
            item.itemEdit.contentDescription = getString(R.string.seat_edit_named, plan.name)
            item.itemEdit.setOnClickListener { openEditor(plan, saved, copy = false) }
            item.root.contentDescription = listOfNotNull(plan.name, item.itemSubtitle.text, warning).joinToString(". ")
            item.root.setOnClickListener {
                if (!ready()) return@setOnClickListener
                if (pick) choose(plan) else openEditor(plan, saved, copy = !saved)
            }
        }
    }

    private fun describe(layout: SeatLayout): String {
        val base = getString(R.string.seat_plan_summary, SeatPlans.seatCount(layout), SeatPlans.rows(layout))
        return if (layout.aisleColumn == null) base
        else getString(R.string.seat_plan_sides, base, SeatPlans.leftSeats(layout), SeatPlans.rightSeats(layout))
    }

    private fun choose(plan: SeatPlan) {
        setResult(RESULT_OK, Intent()
            .putExtra(EXTRA_PLAN_LAYOUT, Json.encodeToString(SeatLayout.serializer(), plan.layout))
            .putExtra(EXTRA_PLAN_NAME, plan.name))
        finish()
    }

    private fun newPlan() {
        if (!ready()) return
        val starts = builtIns()
        val labels = starts.map { getString(R.string.seat_plan_start_from, it.name) } +
            getString(R.string.seat_plan_start_blank)
        AlertDialog.Builder(this).setTitle(R.string.seat_plan_new)
            .setItems(labels.toTypedArray()) { _, which ->
                val layout = starts.getOrNull(which)?.layout ?: SeatPlans.blank(2, 2, 10)
                openEditor(SeatPlan("", "", layout), saved = false, copy = true)
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Built-in plans are opened as copies, so the defaults never change. */
    private fun openEditor(plan: SeatPlan, saved: Boolean, copy: Boolean) {
        if (!ready()) return
        val intent = Intent(this, SeatPlanEditorActivity::class.java)
            .putExtra(EXTRA_PLAN_LAYOUT, Json.encodeToString(SeatLayout.serializer(), plan.layout))
            .putExtra(EXTRA_PLAN_NAME, if (copy && plan.name.isNotEmpty()) getString(R.string.seat_plan_copy_name, plan.name) else plan.name)
            .putExtra(EXTRA_PICK, pick)
            .putExtra(EXTRA_BOOKED_SEATS, booked)
        requiredCount?.let { intent.putExtra(EXTRA_SEAT_COUNT, it) }
        if (saved && !copy) intent.putExtra(EXTRA_PLAN_ID, plan.id).putExtra(EXTRA_PLAN_SAVED, true)
        editor.launch(intent)
    }
}
