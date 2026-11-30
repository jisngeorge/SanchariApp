package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatLayout

/**
 * Pure journey rules. Callers must persist accepted changes atomically and display
 * validation errors to the conductor rather than silently dropping an operation.
 */
object SeatAvailability {
    const val MAX_LAYOUT_COLUMNS = 12

    enum class SeatWarning { OVERDUE_PENDING, OVERDUE_ONBOARD, INCONSISTENT }

    /** Seat colour category for the selected segment, starting at its boarding stop. */
    enum class SeatStatus { FREE, PARTLY_FREE, BOOKED, OCCUPIED, ATTENTION, ENDED }

    data class SeatState(
        val seat: String,
        val status: SeatStatus,
        /** Last stop index the seat stays free until, when free at the segment start. */
        val freeUntil: Int?,
        /** First later stop index from which the seat is expected to be free. */
        val nextFree: Int?,
        /** Assignment holding the seat at the segment start, if any. */
        val holder: SeatAssignment?
    )

    data class SeatProjection(
        val seat: String,
        val available: Boolean,
        val availableUntil: Int?,
        val nextAvailableFrom: Int?
    )

    fun validate(journey: SeatJourney) {
        require(journey.visits.size >= 2) { "A journey must have at least two visits." }
        require(journey.currentVisit in journey.visits.indices) { "Unknown current stop." }
        require(journey.visits.all { it.stopOrders.isNotEmpty() && it.name.isNotBlank() }) {
            "Every visit needs a name and a stop order."
        }
        val orders = journey.visits.flatMap { it.stopOrders }
        require(orders.size == orders.distinct().size && orders.zipWithNext().all { it.first < it.second }) {
            "Stop orders must be unique and increasing."
        }
        require(journey.seats.isNotEmpty() && journey.seats.size <= 200) { "Invalid number of seats." }
        require(journey.seats.all { it.isNotBlank() && it == it.trim() } &&
            journey.seats.size == journey.seats.distinct().size
        ) { "Seat labels must be unique and nonblank." }
        journey.layout?.let { layout ->
            require(layout.columns in 1..MAX_LAYOUT_COLUMNS && layout.cells.isNotEmpty() &&
                layout.cells.size % layout.columns == 0
            ) { "Invalid seat layout." }
            require(layout.cells.filterNotNull() == journey.seats) {
                "The seat layout must contain every seat exactly once."
            }
            layout.aisleColumn?.let { aisle ->
                require(aisle in 0 until layout.columns &&
                    layout.cells.indices.none { it % layout.columns == aisle && layout.cells[it] != null }
                ) { "The aisle must stay free of seats." }
            }
        }
        require(journey.assignments.map { it.id }.distinct().size == journey.assignments.size) {
            "Assignment IDs must be unique."
        }
        journey.assignments.forEach { assignment ->
            require(assignment.id.isNotBlank() && assignment.seat in journey.seats) {
                "Assignment has an invalid ID or seat."
            }
            requireInterval(journey, assignment.boardingVisit, assignment.alightingVisit)
            require(assignment.statusVisit == null || assignment.statusVisit in journey.visits.indices) {
                "Unknown status change stop."
            }
            require(assignment.kind == SeatAssignmentKind.BOOKING ||
                assignment.status != SeatAssignmentStatus.PENDING &&
                assignment.status != SeatAssignmentStatus.NO_SHOW
            ) { "A walk-on cannot be pending or a no-show." }
            if (assignment.status == SeatAssignmentStatus.ALIGHTED) {
                val actual = requireNotNull(assignment.actualAlightingVisit) { "Alighting stop is required." }
                require(actual > assignment.boardingVisit && actual in journey.visits.indices) {
                    "Invalid actual alighting stop."
                }
            } else {
                require(assignment.actualAlightingVisit == null) { "Unexpected actual alighting stop." }
            }
        }
        for ((seat, assignments) in journey.assignments.groupBy { it.seat }) {
            val intervals = assignments.mapNotNull(::committedInterval).sortedBy { it.first }
            for ((first, next) in intervals.zipWithNext()) {
                require(!overlaps(first, next)) { "Overlapping assignments for seat $seat." }
            }
        }
    }

    fun availableSeats(journey: SeatJourney, fromVisit: Int, toVisit: Int): List<String> {
        return project(journey, fromVisit, toVisit).filter { it.available }.map { it.seat }
    }

    fun warning(journey: SeatJourney, assignment: SeatAssignment): SeatWarning? = when {
        assignment.status == SeatAssignmentStatus.PENDING && journey.currentVisit > assignment.boardingVisit ->
            SeatWarning.OVERDUE_PENDING
        assignment.status == SeatAssignmentStatus.BOARDED && journey.currentVisit >= assignment.alightingVisit ->
            SeatWarning.OVERDUE_ONBOARD
        assignment.statusVisit?.let { it > journey.currentVisit } == true ||
            assignment.status == SeatAssignmentStatus.BOARDED && journey.currentVisit < assignment.boardingVisit ||
            assignment.status == SeatAssignmentStatus.ALIGHTED &&
            (assignment.actualAlightingVisit ?: 0) > journey.currentVisit -> SeatWarning.INCONSISTENT
        else -> null
    }

    /**
     * Colour categories for a seat grid. At or beyond the final stop, seats without
     * warnings are reported as [SeatStatus.ENDED] because nothing can be allocated.
     */
    fun states(journey: SeatJourney, fromVisit: Int, toVisit: Int): List<SeatState> {
        validate(journey)
        val bySeat = journey.assignments.groupBy { it.seat }
        fun attention(seat: String) = bySeat[seat].orEmpty().any { warning(journey, it) != null }
        if (fromVisit >= journey.visits.lastIndex) {
            return journey.seats.map { seat ->
                SeatState(seat, if (attention(seat)) SeatStatus.ATTENTION else SeatStatus.ENDED, null, null, null)
            }
        }
        return project(journey, fromVisit, toVisit).map { projection ->
            val holder = bySeat[projection.seat].orEmpty().filter { assignment ->
                committedInterval(assignment)?.let { it.first <= fromVisit && fromVisit < it.second } == true
            }.minByOrNull { it.boardingVisit }
            val status = when {
                attention(projection.seat) -> SeatStatus.ATTENTION
                projection.available -> SeatStatus.FREE
                projection.availableUntil != null -> SeatStatus.PARTLY_FREE
                holder?.status == SeatAssignmentStatus.PENDING -> SeatStatus.BOOKED
                else -> SeatStatus.OCCUPIED
            }
            SeatState(projection.seat, status, projection.availableUntil,
                projection.nextAvailableFrom?.takeIf { it > fromVisit }, holder)
        }
    }

    /** The imported plan, or a default two-plus-two layout with a central aisle. */
    fun effectiveLayout(journey: SeatJourney): SeatLayout =
        journey.layout ?: SeatPlans.grid(journey.seats)

    fun project(journey: SeatJourney, fromVisit: Int, toVisit: Int): List<SeatProjection> {
        validate(journey)
        requireInterval(journey, fromVisit, toVisit)
        require(fromVisit >= journey.currentVisit) { "Cannot allocate a past segment." }
        val bySeat = journey.assignments.groupBy { it.seat }
        return journey.seats.map { seat ->
            if (hasPhysicalBlocker(journey, seat, null)) {
                SeatProjection(seat, false, null, null)
            } else {
                val intervals = bySeat[seat].orEmpty().mapNotNull(::committedInterval).sortedBy { it.first }
                val available = intervals.none { overlaps(it, fromVisit to toVisit) }
                var next = fromVisit
                for ((start, end) in intervals) {
                    if (end <= next) continue
                    if (start > next) break
                    next = end
                }
                val nextAvailable = next.takeIf { it < journey.visits.lastIndex }
                val availableUntil = if (nextAvailable == fromVisit) {
                    intervals.firstOrNull { it.first > fromVisit }?.first ?: journey.visits.lastIndex
                } else null
                SeatProjection(seat, available, availableUntil, nextAvailable)
            }
        }
    }

    fun availableUntil(journey: SeatJourney, seat: String, fromVisit: Int): Int? {
        validate(journey)
        require(seat in journey.seats) { "Unknown seat." }
        require(fromVisit in journey.visits.indices && fromVisit >= journey.currentVisit) {
            "Invalid starting stop."
        }
        if (fromVisit == journey.visits.lastIndex) return null
        var end = fromVisit
        while (end < journey.visits.lastIndex && isFree(journey, seat, end, end + 1)) end++
        return end.takeIf { it > fromVisit }
    }

    fun nextAvailableFrom(journey: SeatJourney, seat: String, fromVisit: Int): Int? {
        validate(journey)
        require(seat in journey.seats) { "Unknown seat." }
        require(fromVisit in journey.visits.indices && fromVisit >= journey.currentVisit) {
            "Invalid starting stop."
        }
        return (fromVisit until journey.visits.lastIndex).firstOrNull {
            isFree(journey, seat, it, it + 1)
        }
    }

    fun addAssignment(journey: SeatJourney, assignment: SeatAssignment): SeatJourney {
        validate(journey)
        require(!journey.complete) { "Reopen the journey before making changes." }
        require(assignment.boardingVisit >= journey.currentVisit) { "Cannot add a past assignment." }
        require(assignment.status == SeatAssignmentStatus.PENDING &&
            assignment.kind == SeatAssignmentKind.BOOKING ||
            assignment.status == SeatAssignmentStatus.BOARDED &&
            assignment.kind == SeatAssignmentKind.WALK_ON &&
            assignment.boardingVisit == journey.currentVisit
        ) { "Invalid initial assignment status." }
        require(isFree(journey, assignment.seat, assignment.boardingVisit, assignment.alightingVisit)) {
            "Seat ${assignment.seat} is unavailable for that segment."
        }
        val recorded = if (assignment.kind == SeatAssignmentKind.WALK_ON) {
            assignment.copy(statusVisit = journey.currentVisit)
        } else assignment
        return journey.copy(assignments = journey.assignments + recorded).also(::validate)
    }

    fun editPendingBooking(journey: SeatJourney, edited: SeatAssignment): SeatJourney {
        validate(journey)
        require(!journey.complete) { "Reopen the journey before making changes." }
        val existing = journey.assignments.singleOrNull { it.id == edited.id }
            ?: throw IllegalArgumentException("Unknown booking.")
        require(existing.kind == SeatAssignmentKind.BOOKING &&
            existing.status == SeatAssignmentStatus.PENDING &&
            edited.kind == existing.kind && edited.status == existing.status
        ) { "Only pending bookings can be edited." }
        require(existing.boardingVisit >= journey.currentVisit) {
            "Resolve the overdue booking before changing it."
        }
        require(edited.boardingVisit >= journey.currentVisit) { "Cannot add a past assignment." }
        val withoutOriginal = journey.copy(assignments = journey.assignments.filterNot { it.id == edited.id })
        require(isFree(withoutOriginal, edited.seat, edited.boardingVisit, edited.alightingVisit)) {
            "Seat ${edited.seat} is unavailable for that segment."
        }
        return journey.copy(assignments = journey.assignments.map {
            if (it.id == edited.id) edited else it
        }).also(::validate)
    }

    fun changeStatus(
        journey: SeatJourney,
        assignmentId: String,
        status: SeatAssignmentStatus,
        actualAlightingVisit: Int? = null
    ): SeatJourney {
        validate(journey)
        require(!journey.complete) { "Reopen the journey before making changes." }
        val existing = journey.assignments.singleOrNull { it.id == assignmentId }
            ?: throw IllegalArgumentException("Unknown assignment.")
        val validTransition = when (existing.status) {
            SeatAssignmentStatus.PENDING -> status == SeatAssignmentStatus.BOARDED ||
                status == SeatAssignmentStatus.NO_SHOW || status == SeatAssignmentStatus.CANCELLED
            SeatAssignmentStatus.BOARDED -> status == SeatAssignmentStatus.ALIGHTED ||
                status == SeatAssignmentStatus.PENDING && existing.kind == SeatAssignmentKind.BOOKING ||
                status == SeatAssignmentStatus.CANCELLED && existing.kind == SeatAssignmentKind.WALK_ON &&
                journey.currentVisit == existing.boardingVisit
            SeatAssignmentStatus.NO_SHOW, SeatAssignmentStatus.CANCELLED ->
                status == SeatAssignmentStatus.PENDING && existing.kind == SeatAssignmentKind.BOOKING
            SeatAssignmentStatus.ALIGHTED -> status == SeatAssignmentStatus.BOARDED
        }
        require(validTransition) { "Invalid assignment status change." }
        if (status == SeatAssignmentStatus.NO_SHOW) {
            require(journey.currentVisit >= existing.boardingVisit) {
                "A booking cannot be marked as a no-show before its boarding stop."
            }
        }
        if (status == SeatAssignmentStatus.BOARDED) {
            if (existing.status == SeatAssignmentStatus.PENDING) {
                require(journey.currentVisit >= existing.boardingVisit &&
                    journey.currentVisit < existing.alightingVisit
                ) { "Booking cannot be boarded at this stop." }
            }
            require(!hasPhysicalBlocker(journey, existing.seat, existing.id)) {
                "Seat ${existing.seat} is still occupied or has an unresolved booking."
            }
            require(journey.assignments.none {
                it.id != existing.id && it.seat == existing.seat && it.status == SeatAssignmentStatus.BOARDED
            }) { "Seat ${existing.seat} is still occupied." }
        }
        if (status == SeatAssignmentStatus.ALIGHTED) {
            require(actualAlightingVisit == journey.currentVisit) {
                "Confirm alighting at the current stop."
            }
        } else {
            require(actualAlightingVisit == null) { "Unexpected alighting stop." }
        }
        val changed = existing.copy(status = status, actualAlightingVisit = actualAlightingVisit,
            statusVisit = if (status == SeatAssignmentStatus.PENDING) null else journey.currentVisit)
        val updated = journey.copy(assignments = journey.assignments.map {
            if (it.id == assignmentId) changed else it
        })
        validate(updated)
        return updated
    }

    fun setCurrentVisit(journey: SeatJourney, visit: Int): SeatJourney {
        validate(journey)
        require(!journey.complete) { "Reopen the journey before making changes." }
        require(visit in journey.visits.indices) { "Unknown current stop." }
        return journey.copy(currentVisit = visit)
    }

    fun setComplete(journey: SeatJourney, complete: Boolean): SeatJourney {
        validate(journey)
        if (complete) {
            require(journey.assignments.none {
                it.status == SeatAssignmentStatus.PENDING || it.status == SeatAssignmentStatus.BOARDED ||
                    it.statusVisit?.let { recorded -> recorded > journey.currentVisit } == true ||
                    it.actualAlightingVisit?.let { actual -> actual > journey.currentVisit } == true
            }) { "Resolve all pending bookings and onboard passengers first." }
        }
        return journey.copy(complete = complete)
    }

    private fun isFree(journey: SeatJourney, seat: String, from: Int, to: Int): Boolean {
        require(seat in journey.seats) { "Unknown seat." }
        requireInterval(journey, from, to)
        if (hasPhysicalBlocker(journey, seat, null)) return false
        return journey.assignments.none { assignment ->
            assignment.seat == seat && committedInterval(assignment)?.let {
                overlaps(it, from to to)
            } == true
        }
    }

    private fun hasPhysicalBlocker(journey: SeatJourney, seat: String, ignoredId: String?): Boolean =
        journey.assignments.any {
            it.id != ignoredId && it.seat == seat &&
                (it.statusVisit?.let { recorded -> recorded > journey.currentVisit } == true ||
                    it.status == SeatAssignmentStatus.BOARDED &&
                    (journey.currentVisit < it.boardingVisit || journey.currentVisit >= it.alightingVisit) ||
                    it.status == SeatAssignmentStatus.ALIGHTED &&
                    requireNotNull(it.actualAlightingVisit) > journey.currentVisit ||
                    it.status == SeatAssignmentStatus.PENDING && journey.currentVisit > it.boardingVisit)
        }

    private fun committedInterval(assignment: SeatAssignment): Pair<Int, Int>? =
        when (assignment.status) {
            SeatAssignmentStatus.PENDING, SeatAssignmentStatus.BOARDED ->
                assignment.boardingVisit to assignment.alightingVisit
            SeatAssignmentStatus.ALIGHTED ->
                assignment.boardingVisit to requireNotNull(assignment.actualAlightingVisit)
            SeatAssignmentStatus.NO_SHOW, SeatAssignmentStatus.CANCELLED -> null
        }

    private fun overlaps(first: Pair<Int, Int>, second: Pair<Int, Int>): Boolean =
        first.first < second.second && second.first < first.second

    private fun requireInterval(journey: SeatJourney, from: Int, to: Int) {
        require(from in journey.visits.indices && to in journey.visits.indices && from < to) {
            "Boarding must precede alighting."
        }
    }
}
