package com.sanchari.bus.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.data.manager.SeatAvailability
import com.sanchari.bus.data.manager.SeatImportPreview
import com.sanchari.bus.data.manager.SeatLocalServices
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatLocalStop
import com.sanchari.bus.data.model.SeatPlan
import com.sanchari.bus.data.model.SeatVisit
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatJourneyStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun journey(vararg assignments: SeatAssignment) = SeatJourney(
        listOf("A", "B", "C").mapIndexed { index, name -> SeatVisit(listOf(index + 1), index + 1, name) },
        listOf("1"), assignments.toList(), 0
    )

    @Test
    fun upgradesOlderJourneysWithoutLosingTheirSnapshots() {
        for (version in 1..3) {
            val name = "seat-migration-${UUID.randomUUID()}.db"
            val journey = journey()
            try {
                SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use {
                    it.execSQL("""CREATE TABLE journeys (id TEXT PRIMARY KEY NOT NULL, service_id TEXT NOT NULL,
                        operating_date TEXT NOT NULL, timetable_version INTEGER NOT NULL, snapshot TEXT NOT NULL)""")
                    it.execSQL("INSERT INTO journeys VALUES (?, ?, ?, ?, ?)",
                        arrayOf("id", "legacy", "2026-01-01", 1, Json.encodeToString(journey)))
                    if (version >= 2) {
                        it.execSQL("ALTER TABLE journeys ADD COLUMN service_name TEXT NOT NULL DEFAULT ''")
                        it.execSQL("UPDATE journeys SET service_name = 'Legacy service'")
                    }
                    if (version == 3) {
                        it.execSQL("ALTER TABLE journeys ADD COLUMN bus_type TEXT NOT NULL DEFAULT ''")
                        it.execSQL("ALTER TABLE journeys ADD COLUMN temporary INTEGER NOT NULL DEFAULT 0")
                    }
                    it.version = version
                }
                SeatJourneyStore(context, name).use {
                    val restored = requireNotNull(it.get("id"))
                    assertEquals(if (version == 1) "legacy" else "Legacy service", restored.serviceName)
                    assertEquals("", restored.busType)
                    assertFalse(restored.temporary)
                    assertEquals(journey, restored.journey)
                    assertTrue(it.listPlans().isEmpty())
                    assertTrue(it.listLocalServices().isEmpty())
                    it.savePlan(SeatPlan("p", "Plan", SeatPlans.default40()))
                    assertEquals(1, it.listPlans().size)
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun persistsIndependentJourneysAndRollsBackInvalidChanges() {
        val name = "seat-test-${UUID.randomUUID()}.db"
        val booking = SeatAssignment(
            "b", "1", 1, 2, SeatAssignmentKind.BOOKING, SeatAssignmentStatus.PENDING, passengerName = "Example"
        )
        val preview = SeatImportPreview(
            "LOCAL-1", "2026-01-01", 0, journey(booking).copy(layout = SeatLayout(2, listOf("1", null))),
            "Temporary", "Ordinary", temporary = true
        )
        try {
            val firstId: String
            val secondId: String
            SeatJourneyStore(context, name).use { store ->
                firstId = store.create(preview).id
                secondId = store.create(preview).id
                assertNotEquals(firstId, secondId)
                store.update(firstId) { SeatAvailability.setCurrentVisit(it, 1) }
                store.update(firstId) { SeatAvailability.changeStatus(it, "b", SeatAssignmentStatus.BOARDED) }
                assertThrows(IllegalArgumentException::class.java) {
                    store.update(firstId) { it.copy(seats = listOf("changed")) }
                }
                assertThrows(IllegalArgumentException::class.java) {
                    store.update(firstId) { it.copy(layout = null) }
                }
            }
            SeatJourneyStore(context, name).use { reopened ->
                assertEquals(2, reopened.list().size)
                val first = reopened.get(firstId)!!
                assertTrue(first.temporary)
                assertEquals("Ordinary", first.busType)
                assertEquals(SeatLayout(2, listOf("1", null)), first.journey.layout)
                assertEquals(SeatAssignmentStatus.BOARDED, first.journey.assignments.single().status)
                assertEquals(SeatAssignmentStatus.PENDING, reopened.get(secondId)!!.journey.assignments.single().status)
                assertTrue(reopened.delete(firstId))
                assertNull(reopened.get(firstId))
                assertNotNull(reopened.get(secondId))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun savesPlansAndLocalServicesSeparatelyFromJourneys() {
        val name = "seat-library-${UUID.randomUUID()}.db"
        try {
            SeatJourneyStore(context, name).use { store ->
                val plan = store.savePlan(SeatPlan("plan", "  Bus 7  ", SeatPlans.default49()))
                assertEquals("Bus 7", plan.name)
                assertThrows(IllegalArgumentException::class.java) {
                    store.savePlan(SeatPlan("other", " ", SeatPlans.default40()))
                }
                assertThrows(IllegalArgumentException::class.java) {
                    store.savePlan(SeatPlan(SeatPlans.BUILT_IN_IDS.first(), "Copy", SeatPlans.default40()))
                }
                store.savePlan(plan.copy(name = "Bus 7 renamed", layout = SeatPlans.default40()))
                val service = store.saveLocalService(
                    SeatLocalServices.cleaned("svc", "Local", "", listOf(SeatLocalStop("A", "07:00"), SeatLocalStop("B")))
                )
                assertThrows(IllegalArgumentException::class.java) {
                    store.saveLocalService(service.copy(id = "bad", stops = listOf(SeatLocalStop("A"))))
                }
                assertTrue(store.list().isEmpty())
            }
            SeatJourneyStore(context, name).use { reopened ->
                val plan = reopened.getPlan("plan")!!
                assertEquals("Bus 7 renamed", plan.name)
                assertEquals(SeatPlans.default40(), plan.layout)
                assertEquals(1, reopened.listPlans().size)
                assertEquals(listOf("A", "B"), reopened.getLocalService("svc")!!.stops.map { it.name })
                assertNull(reopened.getLocalService("bad"))
                assertTrue(reopened.deletePlan("plan"))
                assertTrue(reopened.deleteLocalService("svc"))
                assertTrue(reopened.listPlans().isEmpty())
                assertTrue(reopened.listLocalServices().isEmpty())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}