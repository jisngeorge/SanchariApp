package com.sanchari.bus.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.data.manager.RecordsFormat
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
}
