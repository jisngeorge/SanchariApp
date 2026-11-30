package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatLayout
import org.junit.Assert.*
import org.junit.Test

class SeatPlansTest {
    private fun row(layout: SeatLayout, index: Int) =
        layout.cells.subList(index * layout.columns, (index + 1) * layout.columns)

    @Test
    fun default49HasSingleFrontSeatAndTwoPlusThreeRows() {
        val plan = SeatPlans.default49()
        SeatPlans.validate(plan)
        assertEquals(49, SeatPlans.seatCount(plan))
        assertEquals(10, SeatPlans.rows(plan))
        assertEquals(2, SeatPlans.leftSeats(plan))
        assertEquals(3, SeatPlans.rightSeats(plan))
        assertEquals(listOf("1", null, null, "2", "3", "4"), row(plan, 0))
        assertEquals(listOf("5", "6", null, "7", "8", "9"), row(plan, 1))
        val left = (0 until 10).sumOf { r -> row(plan, r).take(2).count { it != null } }
        assertEquals(19, left)
    }

    @Test
    fun default40HasTenRowsOfTwoPlusTwo() {
        val plan = SeatPlans.default40()
        SeatPlans.validate(plan)
        assertEquals(40, SeatPlans.seatCount(plan))
        assertEquals(listOf("37", "38", null, "39", "40"), row(plan, 9))
    }

    @Test
    fun aisleStaysFree() {
        val plan = SeatPlans.default40()
        assertThrows(IllegalArgumentException::class.java) { SeatPlans.toggle(plan, 2) }
        val broken = plan.copy(cells = plan.cells.toMutableList().also { it[2] = "X" })
        assertThrows(IllegalArgumentException::class.java) { SeatPlans.validate(broken) }
    }

    @Test
    fun toggleRenameAndRenumber() {
        var plan = SeatPlans.toggle(SeatPlans.default40(), 0)
        assertNull(plan.cells[0])
        assertEquals(39, SeatPlans.seatCount(plan))
        plan = SeatPlans.toggle(plan, 0)
        assertEquals("1", plan.cells[0])
        plan = SeatPlans.rename(plan, 0, " W1 ")
        assertEquals("W1", plan.cells[0])
        assertThrows(IllegalArgumentException::class.java) { SeatPlans.rename(plan, 1, "W1") }
        assertThrows(IllegalArgumentException::class.java) { SeatPlans.rename(plan, 2, "Z") }
        assertEquals("1", SeatPlans.renumber(plan).cells[0])
    }

    @Test
    fun rowsAndResize() {
        val added = SeatPlans.addRow(SeatPlans.default40())
        assertEquals(44, SeatPlans.seatCount(added))
        assertEquals(listOf("41", "42", null, "43", "44"), row(added, 10))
        assertEquals(40, SeatPlans.seatCount(SeatPlans.removeLastRow(added)))
        val resized = SeatPlans.resize(SeatPlans.default40(), 2, 3)
        SeatPlans.validate(resized)
        assertEquals(50, SeatPlans.seatCount(resized))
        assertEquals(listOf("1", "2", null, "3", "4", "41"), row(resized, 0))
        val narrowed = SeatPlans.resize(SeatPlans.default49(), 2, 2)
        assertEquals(listOf("1", null, null, "2", "3"), row(narrowed, 0))
        assertThrows(IllegalArgumentException::class.java) { SeatPlans.resize(SeatPlans.default40(), 0, 2) }
        assertThrows(IllegalArgumentException::class.java) {
            SeatPlans.removeLastRow(SeatPlans.blank(2, 2, 1))
        }
    }

    @Test
    fun suggestedUsesDefaultsSavedPlansOrGrid() {
        assertEquals(SeatPlans.default49(), SeatPlans.suggested(49))
        assertEquals(SeatPlans.default40(), SeatPlans.suggested(40))
        val saved = SeatPlans.blank(1, 1, 3)
        assertEquals(saved, SeatPlans.suggested(6, listOf(saved)))
        val grid = SeatPlans.suggested(7, required = listOf("A1"))
        assertEquals(7, SeatPlans.seatCount(grid))
        assertTrue("A1" in SeatPlans.seats(grid))
        assertEquals(listOf("Z"), SeatPlans.missingSeats(SeatPlans.default40(), listOf("1", "Z", "Z")))
    }

    @Test
    fun detectsAisleInFileLayouts() {
        val layout = SeatLayout(5, listOf("1", "2", null, "3", "4", "5", "6", null, "7", "8"))
        assertEquals(2, SeatPlans.withDetectedAisle(layout).aisleColumn)
        val noAisle = SeatLayout(3, listOf("1", "2", "3"))
        assertNull(SeatPlans.withDetectedAisle(noAisle).aisleColumn)
    }
}
