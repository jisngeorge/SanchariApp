package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordSubject
import com.sanchari.bus.data.model.RecordsDocument
import com.sanchari.bus.data.model.RecurrenceFrequency
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class RecordsFormatTest {
    private val sample = """
        {
          "format": "sanchari-records",
          "formatVersion": 1,
          "futureEnvelopeKey": true,
          "subjects": [
            { "id": "bus-1", "kind": "vehicle", "label": "KL-07-AB-1234", "updatedAt": "2026-12-01T10:00:00+05:30", "colour": "blue" }
          ],
          "records": [
            {
              "id": "note-1", "type": "diary", "date": "2026-12-07", "time": "09:30",
              "title": " Tyre check ", "notes": "Front left low", "tags": ["tyre", "Tyre", " "],
              "subjectId": "bus-1",
              "createdAt": "2026-12-07T04:00:00Z", "updatedAt": "2026-12-07T04:00:00.5Z",
              "mood": "ok"
            },
            {
              "type": "payment", "date": "2026-01-31",
              "title": "EMI",
              "recurrence": { "freq": "monthly", "interval": 1, "count": 24 },
              "reminder": { "minutesBefore": 1440 },
              "data": { "amountMinor": 1250000, "currency": "INR" }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesAndRoundTripsUnknownFields() {
        val document = RecordsFormat.parse(sample.toByteArray())
        assertEquals(1, document.subjects.size)
        assertEquals("blue", (document.subjects[0].extras["colour"] as JsonPrimitive).content)
        assertEquals(2, document.records.size)
        val note = document.records[0]
        assertEquals("Tyre check", note.title)
        assertEquals(listOf("tyre"), note.tags)
        assertEquals(1_796_616_000_500L, note.updatedAt)
        assertEquals("ok", (note.extras["mood"] as JsonPrimitive).content)
        val emi = document.records[1]
        assertTrue(emi.id.startsWith("r-"))
        assertEquals(RecurrenceFrequency.MONTHLY, emi.recurrence!!.frequency)
        assertEquals(24, emi.recurrence!!.count)
        assertEquals(1440, emi.reminder!!.minutesBefore)
        assertEquals(0L, emi.updatedAt)

        val again = RecordsFormat.parse(RecordsFormat.serialize(document.copy(exportedAt = 5L), versionCode = 15))
        assertEquals(document.records, again.records)
        assertEquals(document.subjects, again.subjects)
        assertEquals(5L, again.exportedAt)
        assertEquals(note, RecordsFormat.recordFromString(RecordsFormat.recordToString(note)))
    }

    @Test
    fun generatedIdsAreStableAndDeduplicated() {
        val first = RecordsFormat.parse(sample).records[1].id
        assertEquals(first, RecordsFormat.parse(sample).records[1].id)
        val twice = """{"format":"sanchari-records","formatVersion":1,"records":[
            {"type":"diary","date":"2026-12-07","title":"Same"},{"type":"diary","date":"2026-12-07","title":"Same"}]}"""
        assertEquals(1, RecordsFormat.parse(twice).records.size)
    }

    @Test
    fun rejectsInvalidFiles() {
        fun bad(json: String) = assertThrows(IllegalArgumentException::class.java) { RecordsFormat.parse(json) }
        bad("not json")
        bad("""{"format":"other","formatVersion":1}""")
        bad("""{"format":"sanchari-records","formatVersion":2}""")
        bad("""{"format":"sanchari-records","formatVersion":"1"}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"diary","date":"2026-02-30"}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"Diary","date":"2026-02-01"}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"diary","date":"2026-02-01","time":"24:00"}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"id":"a","type":"diary","date":"2026-02-01"},{"id":"a","type":"diary","date":"2026-02-02"}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"diary","date":"2026-02-01","recurrence":{"freq":"hourly"}}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"diary","date":"2026-02-01","recurrence":{"freq":"daily","until":"2026-01-01"}}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"diary","date":"2026-02-01","data":[1]}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"records":[{"type":"diary","date":"2026-02-01","updatedAt":"yesterday"}]}""")
        bad("""{"format":"sanchari-records","formatVersion":1,"subjects":[{"kind":"vehicle"}]}""")
        assertThrows(IllegalArgumentException::class.java) { RecordsFormat.parse(byteArrayOf(0xC3.toByte(), 0x28)) }
    }

    @Test
    fun timestamps() {
        assertEquals(0L, RecordsFormat.parseTimestamp("1970-01-01T05:30:00+05:30"))
        assertEquals(60_000L, RecordsFormat.parseTimestamp("1970-01-01T00:01Z"))
        assertNull(RecordsFormat.parseTimestamp("2026-12-07 10:00:00Z"))
        assertNull(RecordsFormat.parseTimestamp("2026-12-07T25:00:00Z"))
        assertEquals("2026-12-07T04:00:00.500Z", RecordsFormat.formatTimestamp(1_796_616_000_500L))
        val now = 1_796_616_123_456L
        assertEquals(now, RecordsFormat.parseTimestamp(RecordsFormat.formatTimestamp(now)))
    }

    @Test
    fun mergeByIdWithNewerUpdatedAt() {
        fun record(id: String, updated: Long, deleted: Boolean = false) = CalendarRecord(
            id, "diary", CalendarDate(2026, 12, 7), createdAt = 0, updatedAt = updated, deleted = deleted
        )
        val incoming = RecordsDocument(
            listOf(RecordSubject("s1", "vehicle", "Bus", updatedAt = 10), RecordSubject("s2", "vehicle", "Old", updatedAt = 1)),
            listOf(
                record("new", 5), record("newer", 20), record("older", 5), record("same", 10),
                record("gone", 20, deleted = true), record("restored", 20), record("ghost", 5, deleted = true)
            )
        )
        val local = mapOf(
            "newer" to RecordStamp(10, false), "older" to RecordStamp(10, false), "same" to RecordStamp(10, false),
            "gone" to RecordStamp(10, false), "restored" to RecordStamp(10, true)
        )
        val plan = RecordsMerge.plan(incoming, local, mapOf("s2" to RecordStamp(5, false)))
        assertEquals(listOf("new", "newer", "gone", "restored", "ghost"), plan.records.map { it.id })
        assertEquals(listOf("s1"), plan.subjects.map { it.id })
        with(plan.summary) {
            assertEquals(2, added)
            assertEquals(1, updated)
            assertEquals(1, deleted)
            assertEquals(3, unchanged)
            assertEquals(1, subjectsAdded)
            assertEquals(0, subjectsUpdated)
        }
    }

    @Test
    fun encodedRecordKeepsDataPayload() {
        val record = RecordsFormat.parse(sample).records[1]
        val data = RecordsFormat.encodeRecord(record)["data"]!!.jsonObject
        assertEquals("1250000", (data["amountMinor"] as JsonPrimitive).content)
    }
}
