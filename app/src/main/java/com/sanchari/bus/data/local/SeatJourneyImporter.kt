package com.sanchari.bus.data.local

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import com.sanchari.bus.data.manager.SearchManager
import com.sanchari.bus.data.manager.SeatBookingData
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatImportPreview
import com.sanchari.bus.data.manager.SeatRouteRow
import com.sanchari.bus.data.manager.SeatServiceRoute
import com.sanchari.bus.data.model.EditorStopOption
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatVisit
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads operator booking files, links them to a timetable or local service and creates
 * private journeys. Staged copies live in the app cache and must be discarded after use.
 */
object SeatJourneyImporter {
    private const val STAGING_DIRECTORY = "seat_imports"
    private const val STALE_STAGING_MILLIS = 6 * 60 * 60 * 1000L

    data class StagedFile(val path: String, val data: SeatBookingData)
    data class TimetableOptions(val version: Int, val stops: List<EditorStopOption>, val busTypes: List<String>)
    data class TimetableRoutes(val version: Int, val routes: List<SeatServiceRoute>)
    data class LinkedRoute(
        val timetableVersion: Int,
        val serviceId: String,
        val name: String,
        val busType: String,
        val visits: List<SeatVisit>
    )

    /** Service ID prefix for journeys on Seat Management local services. */
    const val LOCAL_PREFIX = "LOCAL-"

    suspend fun stage(context: Context, uri: Uri): StagedFile = withContext(Dispatchers.IO) {
        stage(context, readFile(context, uri))
    }

    /** Shares validation and staging between file import and manually entered bookings. */
    suspend fun stage(context: Context, bytes: ByteArray): StagedFile = withContext(Dispatchers.IO) {
        val data = SeatImport.parse(bytes)
        val directory = stagingDirectory(context)
        val cutoff = System.currentTimeMillis() - STALE_STAGING_MILLIS
        directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val target = File(directory, "${UUID.randomUUID()}.json")
        val temporary = File(directory, "${target.name}.tmp")
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("The booking file could not be prepared.")
        }
        StagedFile(target.absolutePath, data)
    }

    suspend fun load(context: Context, path: String): SeatBookingData = withContext(Dispatchers.IO) {
        SeatImport.parse(stagedFile(context, path).readBytes())
    }

    fun discard(context: Context, path: String?) {
        if (path == null) return
        try {
            stagedFile(context, path).delete()
        } catch (e: IOException) {
            // Already removed or outside the staging directory.
        }
    }

    suspend fun timetableOptions(context: Context): TimetableOptions = withContext(Dispatchers.IO) {
        DatabaseManager.withSnapshotLock {
            openTimetable(context).use { db ->
                TimetableOptions(
                    version(db), SearchManager.getEditorStopOptions(db), SearchManager.getEditorBusTypes(db)
                )
            }
        }
    }

    /** All usable timetable routes, for the service picker. */
    suspend fun timetableRoutes(context: Context): TimetableRoutes = withContext(Dispatchers.IO) {
        DatabaseManager.withSnapshotLock {
            openTimetable(context).use { db -> TimetableRoutes(version(db), readRoutes(db, null)) }
        }
    }

    /** One timetable service with its route visits, or null when it is missing or unusable. */
    suspend fun timetableService(context: Context, serviceId: String): LinkedRoute? = withContext(Dispatchers.IO) {
        DatabaseManager.withSnapshotLock {
            openTimetable(context).use { db -> linked(version(db), readRoutes(db, serviceId).singleOrNull()) }
        }
    }

    /**
     * Creates a journey linked to a timetable service. The route is checked again under
     * the snapshot lock so a replaced timetable cannot silently change it.
     */
    suspend fun createFromTimetable(
        context: Context,
        data: SeatBookingData,
        route: LinkedRoute,
        overrides: Map<String, String>,
        layout: SeatLayout,
        date: String
    ): StoredSeatJourney = withContext(Dispatchers.IO) {
        require(SeatImport.validDate(date)) { "Choose the journey date." }
        DatabaseManager.withSnapshotLock {
            val current = openTimetable(context).use { db ->
                require(version(db) == route.timetableVersion) { "The timetable changed. Choose the service again." }
                linked(route.timetableVersion, readRoutes(db, route.serviceId).singleOrNull())
            }
            require(current == route) { "The timetable changed. Choose the service again." }
            val journey = SeatImport.buildJourney(data, route.visits, SeatImport.stopMapping(data, route.visits, overrides), layout)
            SeatJourneyStore(context).use {
                it.create(
                    SeatImportPreview(route.serviceId, date, route.timetableVersion, journey, route.name, route.busType)
                )
            }
        }
    }

    /** Creates a journey on a saved local service. The journey keeps its own copy of the route. */
    suspend fun createFromLocal(
        context: Context,
        data: SeatBookingData,
        service: SeatLocalService,
        overrides: Map<String, String>,
        layout: SeatLayout,
        date: String
    ): StoredSeatJourney = withContext(Dispatchers.IO) {
        require(SeatImport.validDate(date)) { "Choose the journey date." }
        val visits = SeatImport.localVisits(service)
        val journey = SeatImport.buildJourney(data, visits, SeatImport.stopMapping(data, visits, overrides), layout)
        SeatJourneyStore(context).use {
            it.create(
                SeatImportPreview(
                    "$LOCAL_PREFIX${service.id}", date, 0, journey, service.name, service.busType, temporary = true
                )
            )
        }
    }

    private fun linked(version: Int, route: SeatServiceRoute?): LinkedRoute? {
        route ?: return null
        val visits = try {
            SeatImport.routeVisits(route.rows)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return LinkedRoute(version, route.serviceId, route.name, route.type, visits)
    }
    private fun stagingDirectory(context: Context): File =
        File(context.cacheDir, STAGING_DIRECTORY).apply { mkdirs() }

    private fun stagedFile(context: Context, path: String): File {
        val directory = stagingDirectory(context).canonicalFile
        val file = File(path).canonicalFile
        if (file.parentFile != directory || !file.isFile) throw IOException("The booking file is no longer available.")
        return file
    }

    private fun readFile(context: Context, uri: Uri): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("The selected file cannot be opened.")
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > SeatImport.MAX_BYTES) {
                    throw IllegalArgumentException("The file exceeds the 2 MB limit.")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    private fun openTimetable(context: Context): SQLiteDatabase {
        val path = context.getDatabasePath(DatabaseConstants.TIMETABLE_DATABASE_NAME)
        if (!path.isFile) throw SQLiteException("The timetable is not installed.")
        return SQLiteDatabase.openDatabase(path.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
    }

    private fun version(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT version FROM DbVersion LIMIT 1", null).use {
            if (!it.moveToFirst() || it.getType(0) != Cursor.FIELD_TYPE_INTEGER) {
                throw SQLiteException("The timetable content version is unavailable.")
            }
            it.getInt(0)
        }

    /** Reads ordered routes, skipping services with incomplete rows. */
    private fun readRoutes(db: SQLiteDatabase, serviceId: String?): List<SeatServiceRoute> {
        val routes = linkedMapOf<String, Triple<String, String, MutableList<SeatRouteRow>>>()
        val invalid = mutableSetOf<String>()
        db.rawQuery(
            """SELECT b.serviceId, b.name, b.type, r.routeStopId, r.stopId, r.stopOrder, s.locationName, r.scheduledTime
               FROM BusService b JOIN RouteStop r ON r.serviceId = b.serviceId
               LEFT JOIN Stop s ON s.stopId = r.stopId
               ${if (serviceId != null) "WHERE b.serviceId = ?" else ""}
               ORDER BY b.serviceId, r.stopOrder""".trimIndent(),
            serviceId?.let { arrayOf(it) }
        ).use {
            while (it.moveToNext()) {
                val id = it.getString(0) ?: continue
                if (listOf(1, 3, 4, 5, 6).any { index -> it.isNull(index) } || it.getString(1).isBlank()) {
                    invalid += id
                    continue
                }
                routes.getOrPut(id) { Triple(it.getString(1), it.getString(2) ?: "", mutableListOf()) }.third +=
                    SeatRouteRow(
                        it.getInt(3), it.getInt(4), it.getInt(5), it.getString(6),
                        if (it.isNull(7)) null else it.getString(7)
                    )
            }
        }
        return routes.filterKeys { it !in invalid }.map { (id, route) ->
            SeatServiceRoute(id, route.first, route.second, route.third)
        }
    }
}
