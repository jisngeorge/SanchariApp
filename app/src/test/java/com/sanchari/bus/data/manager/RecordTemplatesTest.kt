package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency
import com.sanchari.bus.data.model.Reminder
import com.sanchari.bus.data.model.RecordsDocument
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class RecordTemplatesTest {
    private val zone = TimeZone.getTimeZone("Asia/Kolkata")
    private val start = CalendarDate(2026, 12, 10)
    private fun note(id: String = "n", date: CalendarDate = start) = CalendarRecord(
        id, RecordTypes.DIARY, date, time = "10:00", title = "Trip", reminder = Reminder(0),
        createdAt = 0, updatedAt = 0
    )
    private fun at(date: CalendarDate = start, time: String = "10:00") = ReminderSchedule.trigger(date, time, 0, zone)

    @Test
    fun finiteTemplatesCreateIndependentStableDatedEntries() {
        val template = note().copy(
            type = RecordTypes.DIARY_TEMPLATE, color = 4,
            recurrence = Recurrence(RecurrenceFrequency.DAILY, until = start.plusDays(2))
        )
        val entries = RecordTemplates.entries(template)
        assertEquals(listOf(start, start.plusDays(1), start.plusDays(2)), entries.map { it.date })
        assertEquals(3, entries.map { it.id }.distinct().size)
        assertTrue(entries.all { it.recurrence == null && it.type == RecordTypes.DIARY && it.color == 4 })
        assertTrue(entries.all { it.templateId == template.id && it.templateDate == it.date })
        assertEquals(entries.map { it.id }, RecordTemplates.entries(template.copy(notes = "Changed")).map { it.id })
        assertThrows(IllegalArgumentException::class.java) {
            RecordTemplates.entries(template.copy(recurrence = Recurrence(RecurrenceFrequency.DAILY)))
        }
    }

    @Test
    fun templatesUseTheOriginalDayForMonthlyRepeatsAndIncludeTheEndDate() {
        val template = note(date = CalendarDate(2026, 1, 31)).copy(
            type = RecordTypes.DIARY_TEMPLATE,
            recurrence = Recurrence(RecurrenceFrequency.MONTHLY, until = CalendarDate(2026, 3, 31))
        )
        assertEquals(listOf("2026-01-31", "2026-02-28", "2026-03-31"), RecordTemplates.entries(template).map { it.date.toString() })
    }

    @Test
    fun rejectsOversizedRepeatsInsteadOfSilentlyTruncating() {
        assertThrows(IllegalArgumentException::class.java) {
            RecordTemplates.entries(note().copy(
                type = RecordTypes.DIARY_TEMPLATE,
                recurrence = Recurrence(RecurrenceFrequency.DAILY, until = CalendarDate(2200, 1, 1))
            ))
        }
    }

    @Test
    fun versionTwoRoundTripsTemplatesColoursAndReminderTimesAndAcceptsVersionOne() {
        val record = note().copy(time = null, reminder = Reminder(0, "09:15"), color = 3, templateId = "t", templateDate = start)
        val text = RecordsFormat.serialize(RecordsDocument(emptyList(), listOf(record)))
        assertTrue(text.contains("\"formatVersion\": 2"))
        assertEquals(record, RecordsFormat.parse(text).records.single())
        assertTrue(RecordsFormat.parse("""{"format":"sanchari-records","formatVersion":1}""").records.isEmpty())
        listOf(
            """"color":8""", """"color":-1""", """"templateId":"t"""",
            """"reminder":{"minutesBefore":0,"time":"24:00"}"""
        ).forEach { fields ->
            assertThrows(IllegalArgumentException::class.java) {
                RecordsFormat.parse("""{"format":"sanchari-records","formatVersion":2,"records":[
                    {"type":"diary","date":"2026-12-10",$fields}]}""")
            }
        }
    }

    @Test
    fun onlyNextDueNotesAreScheduledAndTiesAreDeliveredTogether() {
        val records = listOf(
            note("a"), note("b"), note("later").copy(time = "11:00"),
            note("deleted").copy(deleted = true), note("off").copy(reminder = null),
            note("template").copy(type = RecordTypes.DIARY_TEMPLATE)
        )
        assertEquals(setOf("a", "b"), ReminderSchedule.next(records, at(time = "09:59"), zone).map { it.recordId }.toSet())
        assertEquals("later", ReminderSchedule.next(records, at(), zone).single().recordId)
        assertTrue(ReminderSchedule.next(records, at(time = "11:00"), zone).isEmpty())
    }

    @Test
    fun allDayRemindersNeedTheirOwnTimeAndRespectLeadTime() {
        val record = note().copy(time = null, reminder = Reminder(60, "10:00"))
        assertEquals(at(time = "09:00"), ReminderSchedule.next(listOf(record), at(time = "08:59"), zone).single().at)
        assertTrue(ReminderSchedule.next(listOf(record.copy(reminder = Reminder(0))), at(time = "08:00"), zone).isEmpty())
    }

    @Test
    fun legacyExceptionsSuppressOnlyTheirOriginalDateIncludingMovedAndDeletedNotes() {
        val parent = note().copy(recurrence = Recurrence(RecurrenceFrequency.DAILY))
        val child = note("override", start.plusDays(5)).copy(
            deleted = true, templateId = parent.id, templateDate = start
        )
        val next = ReminderSchedule.next(listOf(parent, child), at(time = "09:00"), zone).single()
        assertEquals(start.plusDays(1), next.date)
    }

    @Test
    fun largeReminderOffsetsAndTimezoneChangesDoNotLoseRecurringReminders() {
        val record = note().copy(
            recurrence = Recurrence(RecurrenceFrequency.DAILY),
            reminder = Reminder(RecordsFormat.MAX_REMINDER_MINUTES)
        )
        assertEquals(at(time = "10:00"), ReminderSchedule.next(listOf(record), at(time = "09:00"), zone).single().at)
        val utc = TimeZone.getTimeZone("UTC")
        val atUtc = ReminderSchedule.next(listOf(note()), at(time = "09:00"), utc).single().at
        assertEquals(330 * 60_000L, atUtc - at())
    }

    @Test
    fun springDstGapUsesTheNextValidLocalTime() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val date = CalendarDate(2027, 3, 14)
        assertEquals(
            ReminderSchedule.trigger(date, "03:30", 0, zone),
            ReminderSchedule.trigger(date, "02:30", 0, zone)
        )
    }
}
