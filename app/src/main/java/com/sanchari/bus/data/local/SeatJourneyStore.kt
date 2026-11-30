package com.sanchari.bus.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.sanchari.bus.data.manager.SeatAvailability
import com.sanchari.bus.data.manager.SeatImportPreview
import com.sanchari.bus.data.manager.SeatLocalServices
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatLocalStop
import com.sanchari.bus.data.model.SeatPlan
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class StoredSeatJourney(
    val id: String,
    val serviceId: String,
    val operatingDate: String,
    val timetableVersion: Int,
    val journey: SeatJourney,
    val serviceName: String,
    val busType: String = "",
    /** True when the route comes from a Seat Management local service rather than the timetable. */
    val temporary: Boolean = false
)

/**
 * Private journey snapshots, independent of remotely replaced databases.
 * Call from an IO dispatcher; errors are propagated to the caller.
 */
class SeatJourneyStore(context: Context, databaseName: String = DATABASE_NAME) :
    SQLiteOpenHelper(context, databaseName, null, 4) {
    companion object {
        const val DATABASE_NAME = "SeatJourneys.db"
        private val COLUMNS = arrayOf(
            "id", "service_id", "operating_date", "timetable_version", "snapshot", "service_name", "bus_type", "temporary"
        )
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE journeys (
                id TEXT PRIMARY KEY NOT NULL,
                service_id TEXT NOT NULL,
                service_name TEXT NOT NULL,
                operating_date TEXT NOT NULL,
                timetable_version INTEGER NOT NULL,
                snapshot TEXT NOT NULL,
                bus_type TEXT NOT NULL DEFAULT '',
                temporary INTEGER NOT NULL DEFAULT 0
            )""".trimIndent()
        )
        createLibraryTables(db)
    }

    private fun createLibraryTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE seat_plans (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                layout TEXT NOT NULL,
                updated INTEGER NOT NULL
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE local_services (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                bus_type TEXT NOT NULL DEFAULT '',
                stops TEXT NOT NULL,
                updated INTEGER NOT NULL
            )""".trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE journeys ADD COLUMN service_name TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE journeys SET service_name = service_id")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE journeys ADD COLUMN bus_type TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE journeys ADD COLUMN temporary INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) createLibraryTables(db)
    }

    fun create(preview: SeatImportPreview): StoredSeatJourney {
        SeatAvailability.validate(preview.journey)
        val result = StoredSeatJourney(
            UUID.randomUUID().toString(), preview.serviceId, preview.operatingDate,
            preview.timetableVersion, preview.journey, preview.serviceName,
            preview.busType, preview.temporary
        )
        val values = ContentValues().apply {
            put("id", result.id)
            put("service_id", result.serviceId)
            put("service_name", result.serviceName)
            put("operating_date", result.operatingDate)
            put("timetable_version", result.timetableVersion)
            put("snapshot", Json.encodeToString(result.journey))
            put("bus_type", result.busType)
            put("temporary", if (result.temporary) 1 else 0)
        }
        writableDatabase.insertOrThrow("journeys", null, values)
        return result
    }

    fun get(id: String): StoredSeatJourney? =
        readableDatabase.query(
            "journeys", COLUMNS,
            "id = ?", arrayOf(id), null, null, null
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else readJourney(cursor)
        }

    fun list(): List<StoredSeatJourney> =
        readableDatabase.query(
            "journeys", COLUMNS,
            null, null, null, null, "operating_date DESC, service_id, id"
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(readJourney(cursor))
            }
        }

    fun update(id: String, transform: (SeatJourney) -> SeatJourney): StoredSeatJourney {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val stored = get(id) ?: throw IllegalArgumentException("Journey not found.")
            val updated = transform(stored.journey)
            require(updated.visits == stored.journey.visits && updated.seats == stored.journey.seats &&
                updated.layout == stored.journey.layout
            ) {
                "The route and seat inventory cannot change after import."
            }
            SeatAvailability.validate(updated)
            val values = ContentValues().apply { put("snapshot", Json.encodeToString(updated)) }
            check(db.update("journeys", values, "id = ?", arrayOf(id)) == 1) { "Journey could not be saved." }
            db.setTransactionSuccessful()
            return stored.copy(journey = updated)
        } finally {
            db.endTransaction()
        }
    }

    fun delete(id: String): Boolean =
        writableDatabase.delete("journeys", "id = ?", arrayOf(id)) == 1

    /** Saved seat plans by name. Built-in defaults are not stored. */
    fun listPlans(): List<SeatPlan> =
        readableDatabase.query("seat_plans", arrayOf("id", "name", "layout"), null, null, null, null, "name COLLATE NOCASE, id")
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val layout = Json.decodeFromString<SeatLayout>(cursor.getString(2))
                        SeatPlans.validate(layout)
                        add(SeatPlan(cursor.getString(0), cursor.getString(1), layout))
                    }
                }
            }

    fun getPlan(id: String): SeatPlan? = listPlans().firstOrNull { it.id == id }

    fun savePlan(plan: SeatPlan): SeatPlan {
        require(plan.name.isNotBlank()) { "Enter a plan name." }
        require(plan.id !in SeatPlans.BUILT_IN_IDS) { "Built-in plans cannot be changed." }
        SeatPlans.validate(plan.layout)
        val values = ContentValues().apply {
            put("id", plan.id)
            put("name", plan.name.trim())
            put("layout", Json.encodeToString(plan.layout))
            put("updated", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("seat_plans", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return plan.copy(name = plan.name.trim())
    }

    fun deletePlan(id: String): Boolean = writableDatabase.delete("seat_plans", "id = ?", arrayOf(id)) == 1

    fun listLocalServices(): List<SeatLocalService> =
        readableDatabase.query(
            "local_services", arrayOf("id", "name", "bus_type", "stops"), null, null, null, null, "name COLLATE NOCASE, id"
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val service = SeatLocalService(
                        cursor.getString(0), cursor.getString(1), cursor.getString(2),
                        Json.decodeFromString<List<SeatLocalStop>>(cursor.getString(3))
                    )
                    SeatLocalServices.validate(service)
                    add(service)
                }
            }
        }

    fun getLocalService(id: String): SeatLocalService? = listLocalServices().firstOrNull { it.id == id }

    fun saveLocalService(service: SeatLocalService): SeatLocalService {
        SeatLocalServices.validate(service)
        val values = ContentValues().apply {
            put("id", service.id)
            put("name", service.name)
            put("bus_type", service.busType)
            put("stops", Json.encodeToString(service.stops))
            put("updated", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("local_services", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return service
    }

    fun deleteLocalService(id: String): Boolean =
        writableDatabase.delete("local_services", "id = ?", arrayOf(id)) == 1

    private fun readJourney(cursor: android.database.Cursor): StoredSeatJourney {
        val journey = Json.decodeFromString<SeatJourney>(cursor.getString(4))
        SeatAvailability.validate(journey)
        return StoredSeatJourney(
            cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getInt(3), journey, cursor.getString(5),
            cursor.getString(6), cursor.getInt(7) == 1
        )
    }
}
