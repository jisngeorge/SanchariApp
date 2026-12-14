package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import java.util.Calendar
import java.util.TimeZone

data class RecordReminderEvent(val recordId: String, val date: CalendarDate, val at: Long) {
    val key: String get() = RecordsFormat.generatedId("alarm", recordId, date.toString(), at.toString())
}

object ReminderSchedule {
    /** One next wakeup, with all entries due at that instant; no per-note OS alarm limit. */
    fun next(
        records: List<CalendarRecord>,
        after: Long,
        zone: TimeZone = TimeZone.getDefault()
    ): List<RecordReminderEvent> {
        val overridden = records.mapNotNull { record ->
            record.templateId?.let { it to record.templateDate }
        }.toHashSet()
        val events = ArrayList<RecordReminderEvent>()
        var earliest = Long.MAX_VALUE
        records.forEach { record ->
            val reminder = record.reminder ?: return@forEach
            if (record.deleted || record.type == RecordTypes.DIARY_TEMPLATE) return@forEach
            val time = record.time ?: reminder.time ?: return@forEach
            if (!RecordsFormat.isTime(time)) return@forEach
            val firstDate = CalendarDate.of(Calendar.getInstance(zone).apply {
                timeInMillis = after
                add(Calendar.MINUTE, reminder.minutesBefore)
            }).let { if (it > CalendarDate(CalendarDate.MIN_YEAR, 1, 1)) it.plusDays(-1) else it }
            val dates = if (record.recurrence == null) listOf(record.date) else {
                RecurrenceExpander.occurrences(
                    record.date, record.recurrence, firstDate,
                    CalendarDate(CalendarDate.MAX_YEAR, 12, 31), records.size + 4
                )
            }
            for (date in dates) {
                if (record.recurrence != null && (record.id to date) in overridden) continue
                val at = trigger(date, time, reminder.minutesBefore, zone)
                if (at <= after) continue
                if (at < earliest) {
                    earliest = at
                    events.clear()
                }
                if (at == earliest) events.add(RecordReminderEvent(record.id, date, at))
                break
            }
        }
        return events
    }

    fun trigger(date: CalendarDate, time: String, minutesBefore: Int, zone: TimeZone): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(date.year, date.month - 1, date.day, time.take(2).toInt(), time.takeLast(2).toInt())
            add(Calendar.MINUTE, -minutesBefore)
        }.timeInMillis
}
