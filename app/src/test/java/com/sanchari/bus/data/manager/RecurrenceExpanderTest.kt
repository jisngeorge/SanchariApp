package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency
import org.junit.Assert.*
import org.junit.Test

class RecurrenceExpanderTest {
    private fun d(text: String) = CalendarDate.parse(text)!!

    @Test
    fun calendarDateArithmetic() {
        assertEquals(0L, d("1970-01-01").toEpochDay())
        assertEquals(4, d("1970-01-01").dayOfWeek())
        assertEquals(1, d("2026-12-07").dayOfWeek())
        var date = d("1999-12-25")
        repeat(1000) {
            assertEquals(date, CalendarDate.ofEpochDay(date.toEpochDay()))
            date = date.plusDays(17)
        }
        assertEquals(d("2024-02-29"), d("2024-01-31").plusMonths(1))
        assertEquals(d("2025-02-28"), d("2025-01-31").plusMonths(1))
        assertEquals(d("2025-12-31"), d("2026-01-31").plusMonths(-1))
        assertNull(CalendarDate.parse("2025-02-29"))
        assertNull(CalendarDate.parse("2025-2-01"))
        assertNotNull(CalendarDate.parse("2024-02-29"))
    }

    @Test
    fun singleDateOnlyWithinRange() {
        assertEquals(listOf(d("2026-12-07")), RecurrenceExpander.occurrences(d("2026-12-07"), null, d("2026-12-01"), d("2026-12-31")))
        assertTrue(RecurrenceExpander.occurrences(d("2026-11-30"), null, d("2026-12-01"), d("2026-12-31")).isEmpty())
    }

    @Test
    fun monthlyClampsWithoutDrift() {
        val emi = Recurrence(RecurrenceFrequency.MONTHLY)
        val start = d("2026-01-31")
        assertEquals(listOf(d("2026-02-28")), RecurrenceExpander.occurrences(start, emi, d("2026-02-01"), d("2026-02-28")))
        assertEquals(listOf(d("2026-03-31")), RecurrenceExpander.occurrences(start, emi, d("2026-03-01"), d("2026-03-31")))
        assertEquals(listOf(d("2028-02-29")), RecurrenceExpander.occurrences(start, emi, d("2028-02-01"), d("2028-02-29")))
        assertTrue(RecurrenceExpander.occurrences(start, emi, d("2025-12-01"), d("2025-12-31")).isEmpty())
    }

    @Test
    fun intervalCountAndUntil() {
        val quarterly = Recurrence(RecurrenceFrequency.MONTHLY, interval = 3, count = 3)
        val start = d("2026-01-15")
        val year = RecurrenceExpander.occurrences(start, quarterly, d("2026-01-01"), d("2026-12-31"))
        assertEquals(listOf(d("2026-01-15"), d("2026-04-15"), d("2026-07-15")), year)

        val weekly = Recurrence(RecurrenceFrequency.WEEKLY, interval = 2, until = d("2026-12-31"))
        val dec = RecurrenceExpander.occurrences(d("2026-11-02"), weekly, d("2026-12-01"), d("2027-01-31"))
        assertEquals(listOf("2026-12-14", "2026-12-28"), dec.map(CalendarDate::toString))

        val daily = Recurrence(RecurrenceFrequency.DAILY, count = 5)
        assertEquals(2, RecurrenceExpander.occurrences(d("2026-12-01"), daily, d("2026-12-04"), d("2026-12-31")).size)
    }

    @Test
    fun yearlyLeapDayFallsBackToFebruary28() {
        val yearly = Recurrence(RecurrenceFrequency.YEARLY)
        assertEquals(
            listOf(d("2025-02-28")),
            RecurrenceExpander.occurrences(d("2024-02-29"), yearly, d("2025-02-01"), d("2025-02-28"))
        )
        assertEquals(
            listOf(d("2028-02-29")),
            RecurrenceExpander.occurrences(d("2024-02-29"), yearly, d("2028-02-01"), d("2028-03-31"))
        )
    }

    @Test
    fun farFutureRangeStaysBounded() {
        val daily = Recurrence(RecurrenceFrequency.DAILY)
        val result = RecurrenceExpander.occurrences(d("1990-01-01"), daily, d("2026-12-01"), d("2026-12-31"))
        assertEquals(31, result.size)
        assertEquals(d("2026-12-01"), result.first())
    }
}
