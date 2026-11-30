package com.sanchari.bus.data.manager

import android.database.sqlite.SQLiteDatabase
import android.content.ContextWrapper
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.data.local.DatabaseConstants
import com.sanchari.bus.data.model.BusStandEventKind
import com.sanchari.bus.data.model.EditorStopOption
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import java.io.File

@RunWith(AndroidJUnit4::class)
class BusStandManagerTest {
    private lateinit var db: SQLiteDatabase

    @Before
    fun setUp() {
        db = SQLiteDatabase.create(null)
        db.execSQL(DatabaseConstants.BusServiceTable.CREATE_TABLE)
        db.execSQL(DatabaseConstants.RouteStopTable.CREATE_TABLE)
        db.execSQL(DatabaseConstants.StopTable.CREATE_TABLE)
        db.execSQL(DatabaseConstants.VersionTable.CREATE_TABLE)
        db.execSQL("INSERT INTO DbVersion VALUES (7)")
        db.execSQL("INSERT INTO Stop VALUES (1,'Origin',0,0),(2,'Stand',0,0),(3,'End',0,0),(9,'Stand',0,0)")
        db.execSQL("INSERT INTO BusService(serviceId,name,type,isRunning) VALUES ('bus','Example','Ordinary',1),('off','Not running','Ordinary',0),('other','Other platform','Ordinary',1)")
        db.execSQL("""INSERT INTO RouteStop VALUES
            (40,'bus',3,'00:30',90),
            (20,'bus',2,'23:55',20),
            (10,'bus',1,'23:30',10),
            (30,'bus',2,'00:05',30),
            (50,'bus',2,'01:00',100),
            (60,'off',2,'00:05',1),(61,'off',3,'00:30',2),
            (70,'other',9,'00:05',1),(71,'other',3,'00:30',2)""")
    }

    @After
    fun close() { db.close() }

    @Test
    fun queriesExactIdInRouteOrderAndRetainsHaltAndReturnIdentities() {
        val snapshot = BusStandManager.read(db, EditorStopOption(2, "Stand"))
        assertEquals(7, snapshot.version)
        assertEquals(0, snapshot.excludedTimes)
        assertEquals(listOf(1435, 5, 60), snapshot.events.map { it.minute })
        assertEquals(listOf(BusStandEventKind.ARRIVAL, BusStandEventKind.DEPARTURE, BusStandEventKind.ARRIVAL),
            snapshot.events.map { it.kind })
        assertTrue(snapshot.events.all { it.service.serviceId == "bus" && it.stopId == 2 })
        assertEquals(20, snapshot.events.first().arrivalRowId)
        assertEquals(30, snapshot.events.first().departureRowId)
        assertEquals("Stand", snapshot.events.last().endpointPlace)
        assertEquals("other", BusStandManager.read(db, EditorStopOption(9, "Stand")).events.single().service.serviceId)
    }

    @Test
    fun refreshReadsNewVersionRowsAndInvalidTimeExclusions() {
        db.execSQL("UPDATE DbVersion SET version = 8")
        db.execSQL("UPDATE RouteStop SET scheduledTime = '--:--' WHERE routeStopId = 20")
        db.execSQL("UPDATE RouteStop SET scheduledTime = '00:10' WHERE routeStopId = 30")
        val snapshot = BusStandManager.read(db, EditorStopOption(2, "Stand"))
        assertEquals(8, snapshot.version)
        assertEquals(1, snapshot.excludedTimes)
        assertEquals(listOf(10, 60), snapshot.events.map { it.minute })
    }

    @Test
    fun directionEndpointsMatchWildcardSearchForEveryHaltAndReturnVisit() {
        db.execSQL("INSERT INTO Stop VALUES (4,'D',0,0),(5,'E',0,0)")
        db.execSQL("INSERT INTO BusService(serviceId,name,type,isRunning) VALUES ('loop','Loop','Ordinary',1)")
        val stops = listOf(2, 3, 1, 1, 3, 2, 2, 4, 5, 5, 4, 2, 2, 3, 1, 1, 3, 2)
        stops.forEachIndexed { index, stop ->
            db.execSQL("INSERT INTO RouteStop VALUES (?, 'loop', ?, ?, ?)",
                arrayOf(100 + index, stop, "09:${index.toString().padStart(2, '0')}", index + 1))
        }
        val events = BusStandManager.read(db, EditorStopOption(2, "Stand")).events.filter { it.service.serviceId == "loop" }
        val departures = SearchManager.findRouteResults(db, "Stand", "*").filter { it.service.serviceId == "loop" }
        val arrivals = SearchManager.findRouteResults(db, "*", "Stand").filter { it.service.serviceId == "loop" }
        assertEquals(departures.associate { it.fromRouteStopId to it.toPlace },
            events.filter { it.kind == BusStandEventKind.DEPARTURE }.associate { it.departureRowId to it.endpointPlace })
        val arrivalEvents = events.filter { it.kind == BusStandEventKind.ARRIVAL }
        assertEquals(arrivals.map { it.toRouteStopId }.toSet(), arrivalEvents.map { it.arrivalRowId }.toSet())
        arrivalEvents.forEach { event ->
            val onward = departures.singleOrNull { it.fromRouteStopId == event.departureRowId }
            assertEquals(onward?.toPlace ?: "Stand", event.endpointPlace)
        }
        assertEquals(listOf("E", "Origin", "Stand"), arrivalEvents.map { it.endpointPlace })
        assertEquals(listOf("Origin", "E", "Origin"), departures.map { it.toPlace })
    }

    @Test
    fun stopOptionsIncludeStopsWithoutCoordinatesAndSeparateDuplicateNames() {
        val options = SearchManager.getEditorStopOptions(db)
        assertEquals(4, options.size)
        assertEquals(listOf("Stand (#2)", "Stand (#9)"), options.filter { it.name == "Stand" }.map { it.label })
    }

    @Test(expected = BusStandManager.StandChangedException::class)
    fun removedStopIsNotSubstitutedByAnotherSameNameStop() {
        db.execSQL("DELETE FROM Stop WHERE stopId = 2")
        BusStandManager.read(db, EditorStopOption(2, "Stand"))
    }

    @Test(expected = BusStandManager.StandChangedException::class)
    fun renamedStopRequiresReselection() {
        BusStandManager.read(db, EditorStopOption(2, "Old name"))
    }

    @Test(expected = SQLiteException::class)
    fun missingInstalledDatabaseIsNotSilentlyCreated() {
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getDatabasePath(name: String) = File(cacheDir, "missing-bus-stand-${java.util.UUID.randomUUID()}.db")
        }
        runBlocking { BusStandManager.stops(context) }
    }
}
