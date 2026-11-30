package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatVisit
import org.junit.Assert.*
import org.junit.Test

class SeatAvailabilityTest {
    private val visits = listOf("A", "B", "C", "D", "E").mapIndexed { index, name ->
        SeatVisit(listOf(index + 1), index + 1, name)
    }

    private fun booking(
        id: String = "booking",
        from: Int = 1,
        to: Int = 3,
        status: SeatAssignmentStatus = SeatAssignmentStatus.PENDING
    ) = SeatAssignment(id, "1", from, to, SeatAssignmentKind.BOOKING, status)

    private fun journey(vararg assignments: SeatAssignment) =
        SeatJourney(visits, listOf("1", "2"), assignments.toList(), 0)

    @Test
    fun availabilityUsesHalfOpenIntervalsAndFullSegment() {
        val journey = journey(booking())
        assertEquals(listOf("1", "2"), SeatAvailability.availableSeats(journey, 0, 1))
        assertEquals(listOf("2"), SeatAvailability.availableSeats(journey, 0, 2))
        assertEquals(listOf("1", "2"), SeatAvailability.availableSeats(journey, 3, 4))
        assertEquals(1, SeatAvailability.availableUntil(journey, "1", 0))
        val adjacent = booking("next", 3, 4)
        SeatAvailability.validate(journey.copy(assignments = journey.assignments + adjacent))
    }

    @Test
    fun seatStatesDescribeTheSelectedSegment() {
        val journey = journey(booking())
        val open = SeatAvailability.states(journey, 0, 4).associateBy { it.seat }
        assertEquals(SeatAvailability.SeatStatus.PARTLY_FREE, open.getValue("1").status)
        assertEquals(1, open.getValue("1").freeUntil)
        assertEquals(SeatAvailability.SeatStatus.FREE, open.getValue("2").status)
        assertEquals(4, open.getValue("2").freeUntil)
        val booked = SeatAvailability.states(journey, 1, 2).first { it.seat == "1" }
        assertEquals(SeatAvailability.SeatStatus.BOOKED, booked.status)
        assertEquals(3, booked.nextFree)
        assertEquals("booking", booked.holder?.id)
        val boarded = SeatAvailability.changeStatus(
            SeatAvailability.setCurrentVisit(journey, 1), "booking", SeatAssignmentStatus.BOARDED
        )
        assertEquals(SeatAvailability.SeatStatus.OCCUPIED, SeatAvailability.states(boarded, 1, 2)[0].status)
        val overdue = SeatAvailability.setCurrentVisit(journey, 2)
        assertEquals(SeatAvailability.SeatStatus.ATTENTION, SeatAvailability.states(overdue, 2, 3)[0].status)
        val ended = SeatAvailability.states(SeatAvailability.setCurrentVisit(boarded, 3).let {
            SeatAvailability.changeStatus(it, "booking", SeatAssignmentStatus.ALIGHTED, 3)
        }.let { SeatAvailability.setCurrentVisit(it, 4) }, 4, 4)
        assertTrue(ended.all { it.status == SeatAvailability.SeatStatus.ENDED })
    }

    @Test
    fun defaultLayoutUsesTwoPlusTwoRowsWithAisle() {
        val journey = SeatJourney(visits, (1..6).map { "$it" }, emptyList(), 0)
        val layout = SeatAvailability.effectiveLayout(journey)
        assertEquals(5, layout.columns)
        assertEquals(listOf("1", "2", null, "3", "4", "5", "6", null, null, null), layout.cells)
        val custom = com.sanchari.bus.data.model.SeatLayout(2, listOf("1", null))
        assertEquals(custom, SeatAvailability.effectiveLayout(journey.copy(seats = listOf("1"), layout = custom)))
    }

    @Test
    fun overlappingAssignmentsAreRejected() {
        val invalid = journey(booking(), booking("overlap", 2, 4))
        assertThrows(IllegalArgumentException::class.java) { SeatAvailability.validate(invalid) }
    }

    @Test
    fun missedPendingBookingBlocksReuseUntilExplicitNoShow() {
        val current = SeatAvailability.setCurrentVisit(journey(booking()), 2)
        assertEquals(listOf("2"), SeatAvailability.availableSeats(current, 3, 4))
        val released = SeatAvailability.changeStatus(current, "booking", SeatAssignmentStatus.NO_SHOW)
        assertEquals(listOf("1", "2"), SeatAvailability.availableSeats(released, 3, 4))
    }

    @Test
    fun overdueBoardedPassengerBlocksSeatUntilAlighting() {
        val boarded = journey(booking(status = SeatAssignmentStatus.BOARDED))
        val current = SeatAvailability.setCurrentVisit(boarded, 3)
        assertEquals(listOf("2"), SeatAvailability.availableSeats(current, 3, 4))
        val alighted = SeatAvailability.changeStatus(current, "booking", SeatAssignmentStatus.ALIGHTED, 3)
        assertEquals(listOf("1", "2"), SeatAvailability.availableSeats(alighted, 3, 4))
    }

    @Test
    fun noShowReversalCannotOverwriteNewAssignment() {
        val noShow = journey(booking(status = SeatAssignmentStatus.NO_SHOW))
        val walkOn = SeatAssignment("walk", "1", 0, 2, SeatAssignmentKind.WALK_ON, SeatAssignmentStatus.BOARDED)
        val updated = SeatAvailability.addAssignment(noShow, walkOn)
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.changeStatus(updated, "booking", SeatAssignmentStatus.PENDING)
        }
    }

    @Test
    fun stopCorrectionsDoNotChangeOccupancyAndCompletionNeedsResolution() {
        val boarded = journey(booking(status = SeatAssignmentStatus.BOARDED)).copy(currentVisit = 3)
        val corrected = SeatAvailability.setCurrentVisit(boarded, 0)
        assertEquals(SeatAssignmentStatus.BOARDED, corrected.assignments.single().status)
        assertEquals(listOf("2"), SeatAvailability.availableSeats(corrected, 0, 1))
        assertThrows(IllegalArgumentException::class.java) { SeatAvailability.setComplete(corrected, true) }
    }

    @Test
    fun noShowCannotBeMarkedBeforeBoardingStop() {
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.changeStatus(journey(booking()), "booking", SeatAssignmentStatus.NO_SHOW)
        }
    }

    @Test
    fun reversingAlightingRejectsConflictingLaterBookings() {
        val alighted = booking(status = SeatAssignmentStatus.ALIGHTED).copy(actualAlightingVisit = 2)
        val next = booking("next", 2, 4)
        val current = journey(alighted, next).copy(currentVisit = 2)
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.changeStatus(current, "booking", SeatAssignmentStatus.BOARDED)
        }
    }

    @Test
    fun editingPendingBookingRejectsConflictsWithoutChangingOriginal() {
        val original = journey(booking(), booking("next", 3, 4))
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.editPendingBooking(original, booking(to = 4))
        }

        assertEquals(3, original.assignments.first().alightingVisit)
        val edited = SeatAvailability.editPendingBooking(original, booking(to = 2))
        assertEquals(2, edited.assignments.first().alightingVisit)
    }

    @Test
    fun cannotRestoreAlightingWhenAnotherPassengerIsAlreadyAboard() {
        val previous = booking(status = SeatAssignmentStatus.ALIGHTED).copy(actualAlightingVisit = 3)
        val next = booking("next", 3, 4, SeatAssignmentStatus.BOARDED)
        val current = journey(previous, next).copy(currentVisit = 3)
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.changeStatus(current, "booking", SeatAssignmentStatus.BOARDED)
        }
    }

    @Test
    fun overdueBookingCannotBeMovedToEvadeResolution() {
        val current = journey(booking()).copy(currentVisit = 2)
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.editPendingBooking(current, booking(from = 3, to = 4))
        }
    }

    @Test
    fun malformedVisitsAndZeroLengthAssignmentsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.validate(journey(booking(from = 2, to = 2)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.validate(journey().copy(visits = visits + visits.first()))
        }

    }

    @Test
    fun nextFreeStopAndWalkOnUndoRespectPhysicalState() {
        val reserved = journey(booking())
        assertEquals(3, SeatAvailability.nextAvailableFrom(reserved, "1", 1))
        val overdue = reserved.copy(currentVisit = 2)
        assertNull(SeatAvailability.nextAvailableFrom(overdue, "1", 2))
        val walk = SeatAssignment("walk", "2", 0, 1, SeatAssignmentKind.WALK_ON, SeatAssignmentStatus.BOARDED)
        val withWalk = SeatAvailability.addAssignment(reserved, walk)
        val undone = SeatAvailability.changeStatus(withWalk, "walk", SeatAssignmentStatus.CANCELLED)
        assertEquals(SeatAssignmentStatus.CANCELLED, undone.assignments.last().status)
        val later = SeatAvailability.setCurrentVisit(withWalk, 1)
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.changeStatus(later, "walk", SeatAssignmentStatus.CANCELLED)
        }
    }

    @Test
    fun projectionMatchesIndividualSeatQueriesAcrossSegments() {
        val entries = listOf(booking("a", 0, 1), booking("b", 1, 2), booking("c", 3, 4))
        val state = journey(*entries.toTypedArray())
        for (start in 0 until visits.lastIndex) {
            for (end in start + 1..visits.lastIndex) {
                val projections = SeatAvailability.project(state, start, end)
                for (projection in projections) {
                    assertEquals(SeatAvailability.availableUntil(state, projection.seat, start),
                        projection.availableUntil)
                    assertEquals(SeatAvailability.nextAvailableFrom(state, projection.seat, start),
                        projection.nextAvailableFrom)
                    val expected = (start until end).all { segment ->
                        SeatAvailability.nextAvailableFrom(state, projection.seat, segment) == segment
                    }
                    assertEquals(expected, projection.available)
                }
            }

        }
    }

    @Test
    fun correctingStopBeforeRecordedNoShowBlocksReuseUntilResolved() {
        val current = journey(booking()).copy(currentVisit = 2)
        val noShow = SeatAvailability.changeStatus(current, "booking", SeatAssignmentStatus.NO_SHOW)
        val corrected = SeatAvailability.setCurrentVisit(noShow, 1)
        assertEquals(listOf("2"), SeatAvailability.availableSeats(corrected, 3, 4))
        assertThrows(IllegalArgumentException::class.java) {
            SeatAvailability.setComplete(corrected, true)
        }
        val restored = SeatAvailability.changeStatus(corrected, "booking", SeatAssignmentStatus.PENDING)
        assertEquals(listOf("1", "2"), SeatAvailability.availableSeats(restored, 3, 4))
    }
}
