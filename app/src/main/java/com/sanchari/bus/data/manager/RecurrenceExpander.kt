package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency

/**
 * Expands a record's dates within an inclusive range. Monthly and yearly
 * repeats keep the start day, clamped to shorter months (31 Jan → 28/29 Feb),
 * and are always computed from the start date so clamping does not drift.
 */
object RecurrenceExpander {
    /** Upper bound on occurrences returned for one record and range. */
    const val MAX_OCCURRENCES = 400

    fun occurrences(record: CalendarRecord, from: CalendarDate, to: CalendarDate): List<CalendarDate> =
        occurrences(record.date, record.recurrence, from, to)

    fun occurrences(
        start: CalendarDate,
        recurrence: Recurrence?,
        from: CalendarDate,
        to: CalendarDate,
        limit: Int = MAX_OCCURRENCES
    ): List<CalendarDate> {
        if (to < from) return emptyList()
        if (recurrence == null) return if (start in from..to) listOf(start) else emptyList()
        val last = listOfNotNull(to, recurrence.until).min()
        if (last < from || start > last) return emptyList()
        val interval = recurrence.interval.coerceAtLeast(1).toLong()
        val maxIndex = recurrence.count?.let { it - 1L } ?: Long.MAX_VALUE
        val firstIndex = when (recurrence.frequency) {
            RecurrenceFrequency.DAILY -> ceilDiv(from.toEpochDay() - start.toEpochDay(), interval)
            RecurrenceFrequency.WEEKLY -> ceilDiv(from.toEpochDay() - start.toEpochDay(), interval * 7)
            RecurrenceFrequency.MONTHLY -> (from.monthIndex() - start.monthIndex()) / interval - 1
            RecurrenceFrequency.YEARLY -> (from.year - start.year).toLong() / interval - 1
        }.coerceAtLeast(0)
        val result = ArrayList<CalendarDate>()
        var index = firstIndex
        while (index <= maxIndex && result.size < limit) {
            val date = nth(start, recurrence.frequency, interval, index) ?: break
            if (date > last) break
            if (date >= from) result += date
            index++
        }
        return result
    }

    private fun nth(start: CalendarDate, frequency: RecurrenceFrequency, interval: Long, index: Long): CalendarDate? =
        try {
            when (frequency) {
                RecurrenceFrequency.DAILY -> start.plusDays(index * interval)
                RecurrenceFrequency.WEEKLY -> start.plusDays(index * interval * 7)
                RecurrenceFrequency.MONTHLY -> start.plusMonths(index * interval)
                RecurrenceFrequency.YEARLY -> start.plusMonths(index * interval * 12)
            }
        } catch (e: IllegalArgumentException) {
            null
        }

    private fun ceilDiv(a: Long, b: Long): Long = -Math.floorDiv(-a, b)
}
