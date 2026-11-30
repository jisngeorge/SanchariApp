package com.sanchari.bus.ui.helper

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatLayout

/**
 * Draws a seat plan as rows of boxes, front of the bus at the top. The aisle is a
 * narrow free lane. Used by the plan editor and plan previews.
 */
object SeatPlanGrid {
    /**
     * @param highlighted seats drawn in the booked colour (for example, seats in the booking file).
     * @param onCell when set, every non-aisle place is tappable, including empty places.
     */
    fun render(
        container: LinearLayout,
        layout: SeatLayout,
        highlighted: Set<String> = emptySet(),
        cellHeightDp: Int = 40,
        onCell: ((Int) -> Unit)? = null
    ) {
        val context = container.context
        container.removeAllViews()
        container.orientation = LinearLayout.VERTICAL
        container.addView(frontRow(context))
        val density = context.resources.displayMetrics.density
        val margin = (3 * density).toInt()
        val rows = SeatPlans.rows(layout)
        for (row in 0 until rows) {
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            for (column in 0 until layout.columns) {
                val index = row * layout.columns + column
                val aisle = SeatPlans.isAisle(layout, index)
                val seat = layout.cells[index]
                val cell = if (aisle || (seat == null && onCell == null)) {
                    View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                } else {
                    seatView(context, seat, seat in highlighted, row, column, layout, onCell?.let { { it(index) } })
                }
                line.addView(cell, LinearLayout.LayoutParams(0, (cellHeightDp * density).toInt(), if (aisle) 1f else 2f)
                    .apply { setMargins(margin, margin, margin, margin) })
            }
            container.addView(line)
        }
    }

    private fun frontRow(context: Context): View = TextView(context).apply {
        text = context.getString(R.string.seat_plan_front)
        gravity = Gravity.CENTER
        TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_MaterialComponents_Caption)
        setTextColor(ContextCompat.getColor(context, R.color.brand_primary))
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_steering_wheel, 0)
        TextViewCompat.setCompoundDrawableTintList(this, ContextCompat.getColorStateList(context, R.color.brand_primary))
        compoundDrawablePadding = (8 * context.resources.displayMetrics.density).toInt()
        val padding = (4 * context.resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
    }

    private fun seatView(
        context: Context,
        seat: String?,
        highlighted: Boolean,
        row: Int,
        column: Int,
        layout: SeatLayout,
        click: (() -> Unit)?
    ): View = TextView(context).apply {
        val density = resources.displayMetrics.density
        gravity = Gravity.CENTER
        maxLines = 1
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 8, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        background = GradientDrawable().apply {
            cornerRadius = 8 * density
            if (seat == null) {
                setColor(android.graphics.Color.TRANSPARENT)
                setStroke((1.5f * density).toInt(), ContextCompat.getColor(context, R.color.seat_ended_outline), 6 * density, 4 * density)
            } else {
                setColor(ContextCompat.getColor(context, if (highlighted) R.color.seat_booked else R.color.seat_free))
                setStroke((1.5f * density).toInt(),
                    ContextCompat.getColor(context, if (highlighted) R.color.seat_booked_outline else R.color.seat_free_outline))
            }
        }
        setTextColor(ContextCompat.getColor(context, if (seat == null) R.color.seat_ended_outline else R.color.seat_text))
        text = seat ?: "+"
        val side = context.getString(
            if (layout.aisleColumn == null || column < layout.aisleColumn) R.string.seat_plan_left_side
            else R.string.seat_plan_right_side
        )
        contentDescription = if (seat == null) context.getString(R.string.seat_plan_empty_place, row + 1, side)
        else context.getString(R.string.seat_plan_seat_place, seat, row + 1, side)
        if (click != null) {
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        } else {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
    }
}
