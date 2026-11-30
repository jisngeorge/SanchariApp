package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatLayout

/**
 * Seat-plan rules and editing operations. Plans are row-major grids viewed from the
 * front of the bus; the aisle column always stays free.
 */
object SeatPlans {
    const val DEFAULT_49 = "default-49"
    const val DEFAULT_40 = "default-40"
    const val MAX_SIDE_SEATS = 4
    const val MAX_ROWS = 40
    const val MAX_LABEL_LENGTH = 8
    val BUILT_IN_IDS = setOf(DEFAULT_49, DEFAULT_40)

    fun rows(layout: SeatLayout): Int = layout.cells.size / layout.columns

    fun seatCount(layout: SeatLayout): Int = layout.cells.count { it != null }

    fun seats(layout: SeatLayout): List<String> = layout.cells.filterNotNull()

    /** Seats per row left of the aisle (all columns when the plan has no aisle). */
    fun leftSeats(layout: SeatLayout): Int = layout.aisleColumn ?: layout.columns

    fun rightSeats(layout: SeatLayout): Int = layout.aisleColumn?.let { layout.columns - it - 1 } ?: 0

    /**
     * 49 seats: one single seat at the front left, then nine rows of two on the left,
     * and ten rows of three on the right.
     */
    fun default49(): SeatLayout = build(2, 3, 10) { row, column -> !(row == 0 && column == 1) }

    /** 40 seats: ten rows of two seats on each side of the aisle. */
    fun default40(): SeatLayout = build(2, 2, 10) { _, _ -> true }

    fun default(id: String): SeatLayout? = when (id) {
        DEFAULT_49 -> default49()
        DEFAULT_40 -> default40()
        else -> null
    }

    fun blank(left: Int, right: Int, rows: Int): SeatLayout = build(left, right, rows) { _, _ -> true }

    /** Two seats, an aisle and two seats per row, filled front to back with [labels]. */
    fun grid(labels: List<String>): SeatLayout = SeatLayout(
        5,
        labels.chunked(4).flatMap { row ->
            val padded = row + List(4 - row.size) { null }
            listOf(padded[0], padded[1], null, padded[2], padded[3])
        },
        2
    )

    fun grid(count: Int): SeatLayout = grid((1..count).map(Int::toString))

    /**
     * A starting plan for [count] seats: the matching default, otherwise a saved plan
     * with that many seats, otherwise a plain two-and-two grid.
     */
    fun suggested(count: Int, saved: List<SeatLayout> = emptyList(), required: Collection<String> = emptyList()): SeatLayout {
        val candidates = listOfNotNull(
            default49().takeIf { count == 49 }, default40().takeIf { count == 40 }
        ) + saved.filter { seatCount(it) == count }
        return candidates.firstOrNull { missingSeats(it, required).isEmpty() } ?: run {
            val numbers = (1..count).map(Int::toString)
            val extra = required.filter { it !in numbers }.distinct()
            grid(numbers.take((count - extra.size).coerceAtLeast(0)) + extra)
        }
    }

    private fun build(left: Int, right: Int, rows: Int, seat: (row: Int, column: Int) -> Boolean): SeatLayout {
        val columns = left + 1 + right
        var number = 0
        val cells = (0 until rows).flatMap { row ->
            (0 until columns).map { column ->
                if (column != left && seat(row, column)) (++number).toString() else null
            }
        }
        return SeatLayout(columns, cells, left)
    }

    fun validate(layout: SeatLayout) {
        require(layout.columns in 1..SeatAvailability.MAX_LAYOUT_COLUMNS && layout.cells.isNotEmpty() &&
            layout.cells.size % layout.columns == 0 && rows(layout) <= MAX_ROWS
        ) { "A seat plan can have up to $MAX_ROWS rows and ${SeatAvailability.MAX_LAYOUT_COLUMNS} places per row." }
        layout.aisleColumn?.let { aisle ->
            require(aisle in 1 until layout.columns - 1) { "The aisle must have seats on both sides." }
            require(layout.cells.indices.none { isAisle(layout, it) && layout.cells[it] != null }) {
                "The aisle must stay free of seats."
            }
        }
        val seats = seats(layout)
        require(seats.size in 1..SeatImport.MAX_SEATS) { "A seat plan needs between 1 and ${SeatImport.MAX_SEATS} seats." }
        require(seats.all { it.isNotEmpty() && it == it.trim() && it.length <= MAX_LABEL_LENGTH }) {
            "Seat numbers must be 1 to $MAX_LABEL_LENGTH characters."
        }
        require(seats.distinct().size == seats.size) { "Each seat number can be used only once." }
    }

    fun isAisle(layout: SeatLayout, index: Int): Boolean =
        layout.aisleColumn != null && index % layout.columns == layout.aisleColumn

    /** Interprets an interior column with no seats as the aisle of a plan supplied without one. */
    fun withDetectedAisle(layout: SeatLayout): SeatLayout {
        if (layout.aisleColumn != null || layout.columns < 3) return layout
        val rows = rows(layout)
        val middle = (layout.columns - 1) / 2.0
        val aisle = (1 until layout.columns - 1)
            .filter { column -> (0 until rows).all { layout.cells[it * layout.columns + column] == null } }
            .minByOrNull { kotlin.math.abs(it - middle) }
        return if (aisle == null) layout else layout.copy(aisleColumn = aisle)
    }

    /** Booked seat labels missing from [layout]. */
    fun missingSeats(layout: SeatLayout, required: Collection<String>): List<String> {
        val present = seats(layout).toSet()
        return required.filter { it !in present }.distinct()
    }

    /** The smallest positive number not already used as a seat label. */
    fun nextLabel(layout: SeatLayout, extra: Set<String> = emptySet()): String {
        val used = seats(layout).toSet() + extra
        return generateSequence(1) { it + 1 }.map(Int::toString).first { it !in used }
    }

    /** Adds a seat at an empty place, or removes the seat there. */
    fun toggle(layout: SeatLayout, index: Int): SeatLayout {
        require(index in layout.cells.indices && !isAisle(layout, index)) { "The aisle must stay free of seats." }
        val cells = layout.cells.toMutableList()
        cells[index] = if (cells[index] == null) nextLabel(layout) else null
        return layout.copy(cells = cells)
    }

    fun rename(layout: SeatLayout, index: Int, label: String): SeatLayout {
        val value = label.trim()
        require(layout.cells.getOrNull(index) != null) { "Choose a seat to rename." }
        require(value.isNotEmpty() && value.length <= MAX_LABEL_LENGTH) {
            "Seat numbers must be 1 to $MAX_LABEL_LENGTH characters."
        }
        require(layout.cells.withIndex().none { it.index != index && it.value == value }) {
            "Seat $value is already in this plan."
        }
        return layout.copy(cells = layout.cells.toMutableList().also { it[index] = value })
    }

    /** Numbers every seat 1, 2, 3… from the front row, left to right. */
    fun renumber(layout: SeatLayout): SeatLayout {
        var number = 0
        return layout.copy(cells = layout.cells.map { cell -> cell?.let { (++number).toString() } })
    }

    /** Adds a full row of seats at the back. */
    fun addRow(layout: SeatLayout): SeatLayout {
        require(rows(layout) < MAX_ROWS) { "A seat plan can have up to $MAX_ROWS rows." }
        val added = mutableSetOf<String>()
        val row = (0 until layout.columns).map { column ->
            if (layout.aisleColumn == column) null
            else nextLabel(layout, added).also { added += it }
        }
        return layout.copy(cells = layout.cells + row)
    }

    fun removeLastRow(layout: SeatLayout): SeatLayout {
        require(rows(layout) > 1) { "A seat plan needs at least one row." }
        return layout.copy(cells = layout.cells.dropLast(layout.columns))
    }

    /**
     * Changes the number of places on each side of the aisle. Left places keep their
     * position from the window; right places keep their position from the aisle.
     * New places become seats with unused numbers.
     */
    fun resize(layout: SeatLayout, left: Int, right: Int): SeatLayout {
        val oldLeft = layout.aisleColumn ?: throw IllegalArgumentException("This plan has no aisle.")
        require(left in 1..MAX_SIDE_SEATS && right in 1..MAX_SIDE_SEATS) {
            "Each side can have 1 to $MAX_SIDE_SEATS seats per row."
        }
        val oldRight = rightSeats(layout)
        val columns = left + 1 + right
        val kept = (0 until rows(layout)).map { row ->
            val start = row * layout.columns
            (0 until columns).map { column ->
                when {
                    column < left -> if (column < oldLeft) Keep(layout.cells[start + column]) else New
                    column == left -> Keep(null)
                    else -> {
                        val offset = column - left - 1
                        if (offset < oldRight) Keep(layout.cells[start + oldLeft + 1 + offset]) else New
                    }
                }
            }
        }.flatten()
        val used = kept.mapNotNull { (it as? Keep)?.label }.toMutableSet()
        val cells = kept.map { cell ->
            when (cell) {
                is Keep -> cell.label
                New -> generateSequence(1) { it + 1 }.map(Int::toString).first { it !in used }.also { used += it }
            }
        }
        return SeatLayout(columns, cells, left)
    }

    private sealed interface Cell
    private data class Keep(val label: String?) : Cell
    private object New : Cell
}
