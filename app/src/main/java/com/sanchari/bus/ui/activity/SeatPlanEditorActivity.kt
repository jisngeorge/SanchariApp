package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatPlan
import com.sanchari.bus.databinding.ActivitySeatPlanEditorBinding
import com.sanchari.bus.ui.helper.SeatPlanGrid
import java.util.UUID
import kotlinx.serialization.json.Json

/**
 * Grid editor for a seat plan. In the library it saves the plan; when opened from the
 * import page ([EXTRA_PICK]) it returns the edited plan for that journey.
 */
class SeatPlanEditorActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_LAYOUT = "plan_layout"
        private const val STATE_INITIAL = "plan_initial"
    }

    private lateinit var binding: ActivitySeatPlanEditorBinding
    private lateinit var layout: SeatLayout
    private lateinit var initial: SeatLayout
    private lateinit var planId: String
    private var journeyMode = false
    private var savedPlan = false
    private var booked = emptySet<String>()
    private var requiredCount: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatPlanEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        journeyMode = intent.getBooleanExtra(EXTRA_PICK, false)
        savedPlan = intent.getBooleanExtra(EXTRA_PLAN_SAVED, false)
        planId = intent.getStringExtra(EXTRA_PLAN_ID) ?: UUID.randomUUID().toString()
        booked = intent.getStringArrayExtra(EXTRA_BOOKED_SEATS).orEmpty().toSet()
        requiredCount = intent.getIntExtra(EXTRA_SEAT_COUNT, 0).takeIf { it > 0 }
        val start = intent.getStringExtra(EXTRA_PLAN_LAYOUT)?.let(::decode) ?: SeatPlans.default49()
        layout = savedInstanceState?.getString(STATE_LAYOUT)?.let(::decode) ?: start
        initial = savedInstanceState?.getString(STATE_INITIAL)?.let(::decode) ?: start
        if (savedInstanceState == null) binding.planName.setText(intent.getStringExtra(EXTRA_PLAN_NAME).orEmpty())

        binding.toolbar.title = getString(if (savedPlan) R.string.seat_plan_edit_title else R.string.seat_plan_editor_title)
        if (savedPlan && !journeyMode) {
            binding.toolbar.inflateMenu(R.menu.menu_seat_library_item)
            binding.toolbar.setOnMenuItemClickListener { delete(); true }
        }
        binding.saveCopy.visibility = if (journeyMode) View.VISIBLE else View.GONE
        binding.savePlan.setText(if (journeyMode) R.string.seat_plan_use else R.string.seat_plan_save)
        binding.leftLess.setOnClickListener { resize(-1, 0) }
        binding.leftMore.setOnClickListener { resize(1, 0) }
        binding.rightLess.setOnClickListener { resize(0, -1) }
        binding.rightMore.setOnClickListener { resize(0, 1) }
        binding.addRow.setOnClickListener { edit { SeatPlans.addRow(it) } }
        binding.removeRow.setOnClickListener { edit { SeatPlans.removeLastRow(it) } }
        binding.renumber.setOnClickListener {
            confirm(getString(R.string.seat_plan_renumber), getString(R.string.seat_plan_renumber_confirm)) {
                edit { SeatPlans.renumber(it) }
            }
        }
        binding.savePlan.setOnClickListener { save() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (layout == initial || isFinishing) finish()
                else AlertDialog.Builder(this@SeatPlanEditorActivity).setMessage(R.string.seat_plan_discard)
                    .setNegativeButton(R.string.seat_keep_editing, null)
                    .setPositiveButton(R.string.seat_discard) { _, _ -> finish() }.show()
            }
        })
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_LAYOUT, Json.encodeToString(SeatLayout.serializer(), layout))
        outState.putString(STATE_INITIAL, Json.encodeToString(SeatLayout.serializer(), initial))
    }

    private fun decode(text: String): SeatLayout = Json.decodeFromString(SeatLayout.serializer(), text)

    private fun edit(change: (SeatLayout) -> SeatLayout) {
        try {
            layout = change(layout)
            render()
        } catch (e: IllegalArgumentException) {
            message(e.message ?: getString(R.string.seat_error))
        }
    }

    private fun resize(left: Int, right: Int) =
        edit { SeatPlans.resize(it, SeatPlans.leftSeats(it) + left, SeatPlans.rightSeats(it) + right) }

    private fun render() {
        val count = SeatPlans.seatCount(layout)
        val rows = SeatPlans.rows(layout)
        binding.planSummary.text = getString(R.string.seat_plan_summary, count, rows)
        val warnings = mutableListOf<String>()
        requiredCount?.takeIf { it != count }?.let { warnings += getString(R.string.seat_plan_count_mismatch, it, count) }
        SeatPlans.missingSeats(layout, booked).takeIf { it.isNotEmpty() }?.let {
            warnings += getString(R.string.seat_plan_missing_booked, it.joinToString())
        }
        binding.planWarning.text = warnings.joinToString("\n")
        binding.planWarning.visibility = if (warnings.isEmpty()) View.GONE else View.VISIBLE

        val hasAisle = layout.aisleColumn != null
        binding.sidesCard.visibility = if (hasAisle) View.VISIBLE else View.GONE
        if (hasAisle) {
            val left = SeatPlans.leftSeats(layout)
            val right = SeatPlans.rightSeats(layout)
            binding.leftCount.text = left.toString()
            binding.rightCount.text = right.toString()
            setEnabled(binding.leftLess, left > 1)
            setEnabled(binding.leftMore, left < SeatPlans.MAX_SIDE_SEATS)
            setEnabled(binding.rightLess, right > 1)
            setEnabled(binding.rightMore, right < SeatPlans.MAX_SIDE_SEATS)
        }
        binding.addRow.isEnabled = rows < SeatPlans.MAX_ROWS
        binding.removeRow.isEnabled = rows > 1
        SeatPlanGrid.render(binding.planGrid, layout, booked, 48, ::tapCell)
    }

    private fun setEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.3f
    }

    private fun tapCell(index: Int) {
        val seat = layout.cells[index]
        if (seat == null) {
            edit { SeatPlans.toggle(it, index) }
            return
        }
        AlertDialog.Builder(this).setTitle(getString(R.string.seat_label, seat))
            .setItems(arrayOf(getString(R.string.seat_plan_rename), getString(R.string.seat_plan_remove_seat))) { _, which ->
                if (which == 0) rename(index, seat) else edit { SeatPlans.toggle(it, index) }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun rename(index: Int, seat: String) {
        askText(getString(R.string.seat_plan_rename), getString(R.string.seat_number), seat, SeatPlans.MAX_LABEL_LENGTH) { value ->
            try {
                layout = SeatPlans.rename(layout, index, value)
                render()
                null
            } catch (e: IllegalArgumentException) {
                e.message
            }
        }
    }

    private fun save() {
        if (!ready()) return
        val name = binding.planName.text?.toString().orEmpty().trim()
        val needsName = !journeyMode || binding.saveCopy.isChecked
        if (needsName && name.isEmpty()) {
            binding.planNameLayout.error = getString(R.string.seat_plan_enter_name)
            binding.planScroll.smoothScrollTo(0, 0)
            return
        }
        binding.planNameLayout.error = null
        try {
            SeatPlans.validate(layout)
        } catch (e: IllegalArgumentException) {
            message(e.message ?: getString(R.string.seat_error))
            return
        }
        val plan = SeatPlan(if (journeyMode) UUID.randomUUID().toString() else planId, name, layout)
        runOperation({
            if (needsName) SeatJourneyStore(applicationContext).use { it.savePlan(plan) }
        }) {
            setResult(RESULT_OK, Intent()
                .putExtra(EXTRA_PLAN_LAYOUT, Json.encodeToString(SeatLayout.serializer(), layout))
                .putExtra(EXTRA_PLAN_NAME, name.ifEmpty { getString(R.string.seat_plan_custom) }))
            finish()
        }
    }

    private fun delete() {
        confirm(getString(R.string.seat_plan_delete), getString(R.string.seat_plan_delete_confirm)) {
            runOperation({ SeatJourneyStore(applicationContext).use { it.deletePlan(planId) } }) { finish() }
        }
    }
}
