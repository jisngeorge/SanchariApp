package com.sanchari.bus.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.data.manager.RecordsFormat
import com.sanchari.bus.data.manager.RecordTemplates
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecordsStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "records-test-${UUID.randomUUID()}.db"

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    private fun note(id: String, date: String, updatedAt: Long = 1_000L, recurrence: Recurrence? = null) =
        CalendarRecord(
            id = id, type = RecordTypes.DIARY, date = CalendarDate.parse(date)!!, title = "Note $id",
            recurrence = recurrence, createdAt = updatedAt, updatedAt = updatedAt
        )

    @Test
    fun returnsDatedAndRepeatingRecordsForARange() {
        RecordsStore(context, name).use { store ->
            store.saveRecord(note("a", "2026-03-05"))
            store.saveRecord(note("b", "2026-04-05"))
            store.saveRecord(note("c", "2025-01-10", recurrence = Recurrence(RecurrenceFrequency.MONTHLY)))
            val ids = store.recordsBetween(CalendarDate(2026, 3, 1), CalendarDate(2026, 3, 31)).map { it.id }.toSet()
            assertEquals(setOf("a", "c"), ids)
        }
    }

    @Test
    fun linksVehiclesCaseInsensitivelyAndDeletesWithTombstones() {
        RecordsStore(context, name).use { store ->
            val first = store.saveRecordWithVehicle(note("a", "2026-03-05"), "KL 01 A 1", 5L)
            val second = store.saveRecordWithVehicle(note("b", "2026-03-06"), "kl 01 a 1", 6L)
            assertNotNull(first.subjectId)
            assertEquals(first.subjectId, second.subjectId)
            assertEquals(1, store.subjects().size)

            assertTrue(store.deleteRecord("a", 0L))
            val tombstone = store.getRecord("a")!!
            assertTrue(tombstone.deleted)
            assertEquals("", tombstone.title)
            assertTrue(tombstone.updatedAt > 1_000L)
            assertTrue(store.recordsBetween(CalendarDate(2026, 3, 1), CalendarDate(2026, 3, 31)).none { it.id == "a" })
        }
    }

    @Test
    fun exportImportRoundTripMergesByUpdatedAt() {
        val exported = RecordsStore(context, name).use { store ->
            store.saveRecordWithVehicle(note("a", "2026-03-05", 2_000L), "Bus 1", 2_000L)
            store.saveRecord(note("b", "2026-03-06", 2_000L))
            store.deleteRecord("b", 3_000L)
            RecordsFormat.serialize(store.exportDocument(4_000L))
        }
        val other = "records-test-${UUID.randomUUID()}.db"
        try {
            RecordsStore(context, other).use { store ->
                store.saveRecord(note("a", "2026-03-05", 9_000L).copy(title = "Newer local"))
                store.saveRecord(note("b", "2026-03-06", 1_000L))
                val document = RecordsFormat.parse(exported)
                val preview = store.preview(document)
                assertEquals(0, preview.added)
                assertEquals(1, preview.deleted)
                assertEquals(1, preview.unchanged)
                assertEquals(1, preview.subjectsAdded)
                val applied = store.import(document)
                assertEquals(preview, applied)
                assertEquals("Newer local", store.getRecord("a")!!.title)
                assertTrue(store.getRecord("b")!!.deleted)
                assertEquals(0, store.import(document).changes)
            }
        } finally {
            context.deleteDatabase(other)
        }
        RecordsStore(context, name).use { assertNull(it.getRecord("missing")) }
    }

    @Test
    fun templateResavesPreserveIndividualEditsDeletionsAndColoursAcrossImport() {
        val from = CalendarDate(2026, 3, 1)
        val to = CalendarDate(2026, 3, 3)
        val template = note("template", from.toString()).copy(
            type = RecordTypes.DIARY_TEMPLATE, color = 4,
            recurrence = Recurrence(RecurrenceFrequency.DAILY, until = to)
        )
        val exported = RecordsStore(context, name).use { store ->
            store.saveDiary(template, null, 2_000)
            assertEquals(1, store.templates().size)
            assertEquals(3, store.calendarEntries(from, to).size)
            val days = RecordTemplates.entries(template)
            store.saveDiary(days[0].copy(notes = "Only this day", color = 2, updatedAt = 3_000), null, 3_000)
            store.deleteRecord(days[1].id, 4_000)
            store.saveDiary(template.copy(notes = "Changed template", updatedAt = 5_000), null, 5_000)
            assertEquals("Only this day", store.getRecord(days[0].id)!!.notes)
            assertEquals(2, store.getRecord(days[0].id)!!.color)
            assertTrue(store.getRecord(days[1].id)!!.deleted)
            assertEquals("", store.getRecord(days[2].id)!!.notes)
            assertEquals(2, store.calendarEntries(from, to).size)
            RecordsFormat.serialize(store.exportDocument(6_000))
        }
        RecordsStore(context, name).use { store ->
            store.import(RecordsFormat.parse(exported))
            assertEquals(2, store.calendarEntries(from, to).size)
            assertEquals(4, store.exportDocument(7_000).records.size)
        }
    }

    @Test
    fun legacyRepeatingNoteSupportsOneDayDeletionAndMovedOverrides() {
        RecordsStore(context, name).use { store ->
            val from = CalendarDate(2026, 3, 1)
            val parent = note("legacy", from.toString(), recurrence = Recurrence(RecurrenceFrequency.DAILY))
            store.saveRecord(parent)
            val child = parent.copy(
                id = "day", recurrence = null, templateId = parent.id, templateDate = from,
                date = from.plusDays(2), title = "Moved"
            )
            store.saveRecord(child)
            assertEquals(0, store.calendarEntries(from, from).size)
            assertEquals(2, store.calendarEntries(from.plusDays(2), from.plusDays(2)).size)
            store.deleteRecord(child.id, 5_000)
            assertEquals(0, store.calendarEntries(from, from).size)
            assertEquals(1, store.calendarEntries(from.plusDays(2), from.plusDays(2)).size)
        }
    }

    @Test
    fun migrationFromVersionOnePreservesRecordsAndAddsOverrideIndexes() {
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            db.execSQL("CREATE TABLE records (id TEXT PRIMARY KEY NOT NULL, type TEXT NOT NULL, date TEXT NOT NULL, repeating INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, json TEXT NOT NULL)")
            db.execSQL("CREATE TABLE subjects (id TEXT PRIMARY KEY NOT NULL, kind TEXT NOT NULL, label TEXT NOT NULL, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, json TEXT NOT NULL)")
            val record = note("old", "2026-03-05")
            db.execSQL("INSERT INTO records VALUES (?,?,?,?,?,?,?)", arrayOf(record.id, record.type, record.date.toString(), 0, record.updatedAt, 0, RecordsFormat.recordToString(record)))
            db.version = 1
        }
        RecordsStore(context, name).use { store ->
            assertEquals("Note old", store.getRecord("old")!!.title)
            store.saveRecord(note("child", "2026-03-06").copy(templateId = "old", templateDate = CalendarDate(2026, 3, 5)))
            assertEquals(2, store.readableDatabase.version)
            assertEquals(2, store.calendarEntries(CalendarDate(2026, 3, 5), CalendarDate(2026, 3, 6)).size)
        }
    }

    @Test
    fun invalidTemplateSaveRollsBackTheWholeTransaction() {
        RecordsStore(context, name).use { store ->
            try {
                store.saveDiary(note("bad", "2026-03-01").copy(
                    type = RecordTypes.DIARY_TEMPLATE, recurrence = Recurrence(RecurrenceFrequency.DAILY)
                ), "New vehicle", 1_000)
                throw AssertionError("Expected missing end date to fail")
            } catch (_: IllegalArgumentException) {
                assertNull(store.getRecord("bad"))
                assertTrue(store.subjects().isEmpty())
            }
        }
    }
}
