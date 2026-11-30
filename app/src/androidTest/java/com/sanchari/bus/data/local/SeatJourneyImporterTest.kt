package com.sanchari.bus.data.local

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatLocalServices
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatLocalStop
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatJourneyImporterTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var timetable: File

    @Before
    fun setUp() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(base.cacheDir, "seat-import-${UUID.randomUUID()}").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cache
            override fun getDatabasePath(name: String): File = File(root, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(
                name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?
            ): SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }
        timetable = context.getDatabasePath(DatabaseConstants.TIMETABLE_DATABASE_NAME)
        SQLiteDatabase.openOrCreateDatabase(timetable, null).use { db ->
            db.execSQL(DatabaseConstants.VersionTable.CREATE_TABLE)
            db.execSQL("INSERT INTO DbVersion VALUES (1)")
            db.execSQL(DatabaseConstants.BusServiceTable.CREATE_TABLE)
            db.execSQL(DatabaseConstants.StopTable.CREATE_TABLE)
            db.execSQL(DatabaseConstants.RouteStopTable.CREATE_TABLE)
            db.execSQL("INSERT INTO BusService(serviceId, name, type) VALUES ('service', 'Example', 'Ordinary')")
            db.execSQL("INSERT INTO Stop(stopId, locationName, latitude, longitude) VALUES (1,'Alpha',1,1),(2,'Beta',1,1)")
            db.execSQL("INSERT INTO RouteStop(routeStopId,serviceId,stopId,stopOrder,scheduledTime) VALUES (1,'service',1,10,'08:00'),(2,'service',2,20,'08:30')")
        }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun stage(text: String): SeatJourneyImporter.StagedFile = runBlocking {
        val input = File(root, "${UUID.randomUUID()}.json").apply { writeText(text) }
        SeatJourneyImporter.stage(context, Uri.fromFile(input))
    }

    private val neutral = """{"bookings":[{"seat":"1","boardingStop":"alpha","alightingStop":"Beta",
        "passengerName":"Example passenger"}]}"""

    @Test
    fun linksTimetableServiceAndRejectsSnapshotChange() = runBlocking {
        val staged = stage(neutral)
        val routes = SeatJourneyImporter.timetableRoutes(context)
        val match = SeatImport.rankServices(staged.data, routes.routes).single()
        assertTrue(match.fitsBookings)
        val route = requireNotNull(SeatJourneyImporter.timetableService(context, match.serviceId))
        SQLiteDatabase.openDatabase(timetable.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE RouteStop SET stopOrder = 30 WHERE routeStopId = 2")
        }
        try {
            SeatJourneyImporter.createFromTimetable(context, staged.data, route, emptyMap(), SeatPlans.default40(), "2026-01-01")
            fail("A changed route must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("timetable changed"))
        }
        val refreshed = requireNotNull(SeatJourneyImporter.timetableService(context, "service"))
        val stored = SeatJourneyImporter.createFromTimetable(
            context, staged.data, refreshed, emptyMap(), SeatPlans.default40(), "2026-01-01"
        )
        SeatJourneyStore(context).use {
            val saved = it.get(stored.id)!!
            assertEquals("Example", saved.serviceName)
            assertEquals("Ordinary", saved.busType)
            assertFalse(saved.temporary)
            assertEquals(40, saved.journey.seats.size)
            assertEquals(2, saved.journey.layout?.aisleColumn)
            assertEquals(listOf(30), saved.journey.visits[1].stopOrders)
            assertEquals("Example passenger", saved.journey.assignments.single().passengerName)
        }
        SeatJourneyImporter.discard(context, staged.path)
        assertFalse(File(staged.path).exists())
    }

    @Test
    fun localServiceWithStopMappingStaysOutOfTimetable() = runBlocking {
        val staged = stage(neutral.replace("Beta", "Gamma"))
        val routes = SeatJourneyImporter.timetableRoutes(context)
        assertFalse(SeatImport.rankServices(staged.data, routes.routes).any { it.fitsBookings })
        val service = SeatJourneyStore(context).use {
            it.saveLocalService(
                SeatLocalServices.cleaned(
                    UUID.randomUUID().toString(), " Local bus ", "Ordinary",
                    listOf(SeatLocalStop("Alpha", "07:00"), SeatLocalStop("Gama"))
                )
            )
        }
        try {
            SeatJourneyImporter.createFromLocal(context, staged.data, service, emptyMap(), SeatPlans.default49(), "2026-01-01")
            fail("Unmatched stops must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Gamma"))
        }
        val stored = SeatJourneyImporter.createFromLocal(
            context, staged.data, service, mapOf(SeatImport.key("Gamma") to "Gama"), SeatPlans.default49(), "2026-01-01"
        )
        assertTrue(stored.temporary)
        assertTrue(stored.serviceId.startsWith(SeatJourneyImporter.LOCAL_PREFIX))
        assertEquals("Local bus", stored.serviceName)
        assertEquals(49, stored.journey.seats.size)
        assertEquals(listOf("Alpha", "Gama"), stored.journey.visits.map { it.name })
        SeatJourneyStore(context).use { it.deleteLocalService(service.id) }
        SeatJourneyStore(context).use { assertNotNull(it.get(stored.id)) }
        SQLiteDatabase.openDatabase(timetable.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM BusService", null).use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
            db.rawQuery("SELECT COUNT(*) FROM Stop", null).use { it.moveToFirst(); assertEquals(2, it.getInt(0)) }
        }
    }

    @Test
    fun invalidDateIsRejected() = runBlocking {
        val staged = stage(neutral)
        val route = requireNotNull(SeatJourneyImporter.timetableService(context, "service"))
        try {
            SeatJourneyImporter.createFromTimetable(context, staged.data, route, emptyMap(), SeatPlans.default40(), "2026-13-01")
            fail("Invalid date must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("date"))
        }
    }

    @Test
    fun invalidFileIsRejectedBeforeStaging() {
        try {
            stage("""{"totalSeats":"many","bookings":[{"seat":"1"}]}""")
            fail("Invalid total must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("totalSeats"))
        }
        assertTrue(File(context.cacheDir, "seat_imports").listFiles().orEmpty().isEmpty())
    }
}