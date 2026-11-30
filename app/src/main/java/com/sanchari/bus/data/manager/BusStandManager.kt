package com.sanchari.bus.data.manager

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import com.sanchari.bus.data.local.DatabaseConstants
import com.sanchari.bus.data.local.DatabaseManager
import com.sanchari.bus.data.local.TimetableDatabaseHelper
import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.BusStandEvent
import com.sanchari.bus.data.model.EditorStopOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object BusStandManager {
    class StandChangedException : IllegalStateException("The selected stand is missing or has changed")
    data class Snapshot(val version: Int, val events: List<BusStandEvent>, val excludedTimes: Int)

    private fun installedDatabase(context: Context): SQLiteDatabase {
        if (!context.getDatabasePath(DatabaseConstants.TIMETABLE_DATABASE_NAME).isFile) {
            throw SQLiteException("Timetable database has not been installed")
        }
        return TimetableDatabaseHelper.getInstance(context).readableDatabase
    }

    suspend fun stops(context: Context): List<EditorStopOption> = withContext(Dispatchers.IO) {
        DatabaseManager.withSnapshotLock {
            SearchManager.getEditorStopOptions(installedDatabase(context))
        }
    }

    suspend fun load(context: Context, stand: EditorStopOption): Snapshot = withContext(Dispatchers.IO) {
        DatabaseManager.withSnapshotLock { read(installedDatabase(context), stand) }
    }

    internal fun read(db: SQLiteDatabase, stand: EditorStopOption): Snapshot {
        val stop = DatabaseConstants.StopTable
        db.rawQuery(
            "SELECT ${stop.COLUMN_LOCATION_NAME} FROM ${stop.TABLE_NAME} WHERE ${stop.COLUMN_STOP_ID} = ?",
            arrayOf(stand.id.toString())
        ).use {
            if (!it.moveToFirst() || it.getString(0) != stand.name) throw StandChangedException()
        }
        val version = DatabaseConstants.VersionTable
        val contentVersion = db.rawQuery(
            "SELECT ${version.COLUMN_VERSION} FROM ${version.TABLE_NAME} LIMIT 1", null
        ).use {
            if (!it.moveToFirst() || it.getType(0) != android.database.Cursor.FIELD_TYPE_INTEGER) {
                throw SQLiteException("Missing timetable content version")
            }
            it.getInt(0)
        }
        val route = DatabaseConstants.RouteStopTable
        val bus = DatabaseConstants.BusServiceTable
        val sql = """
            SELECT b.${bus.COLUMN_SERVICE_ID}, b.${bus.COLUMN_NAME}, b.${bus.COLUMN_TYPE},
                   b.${bus.COLUMN_IS_RUNNING}, b.${bus.COLUMN_LAST_REPORTED_TIME},
                   r.${route.COLUMN_ROUTE_STOP_ID}, r.${route.COLUMN_STOP_ID},
                   s.${stop.COLUMN_LOCATION_NAME}, r.${route.COLUMN_SCHEDULED_TIME}
            FROM ${route.TABLE_NAME} r
            JOIN ${stop.TABLE_NAME} s ON s.${stop.COLUMN_STOP_ID} = r.${route.COLUMN_STOP_ID}
            JOIN ${bus.TABLE_NAME} b ON b.${bus.COLUMN_SERVICE_ID} = r.${route.COLUMN_SERVICE_ID}
            WHERE b.${bus.COLUMN_IS_RUNNING} = 1 AND r.${route.COLUMN_SERVICE_ID} IN (
                SELECT ${route.COLUMN_SERVICE_ID} FROM ${route.TABLE_NAME}
                WHERE ${route.COLUMN_STOP_ID} = ?
            )
            ORDER BY r.${route.COLUMN_SERVICE_ID}, r.${route.COLUMN_STOP_ORDER}, r.${route.COLUMN_ROUTE_STOP_ID}
        """.trimIndent()
        val events = mutableListOf<BusStandEvent>()
        var excluded = 0
        var service: BusService? = null
        val rows = mutableListOf<BusStandSchedule.Row>()
        fun collect() {
            val current = service ?: return
            val result = BusStandSchedule.events(current, rows, stand.id)
            events.addAll(result.items)
            excluded += result.excludedTimes
            rows.clear()
        }
        db.rawQuery(sql, arrayOf(stand.id.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                if (service?.serviceId != cursor.getString(0)) {
                    collect()
                    service = BusService(cursor.getString(0), cursor.getString(1), cursor.getString(2).orEmpty(),
                        cursor.getInt(3) == 1, cursor.getLong(4), "--:--", "--:--")
                }
                rows.add(BusStandSchedule.Row(cursor.getInt(5), cursor.getInt(6), cursor.getString(7),
                    if (cursor.isNull(8)) null else cursor.getString(8)))
            }
            collect()
        }
        return Snapshot(contentVersion, events, excluded)
    }
}
