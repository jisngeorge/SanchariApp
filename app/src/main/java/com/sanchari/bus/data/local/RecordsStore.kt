package com.sanchari.bus.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.sanchari.bus.data.manager.RecordStamp
import com.sanchari.bus.data.manager.RecordsFormat
import com.sanchari.bus.data.manager.RecordsMerge
import com.sanchari.bus.data.manager.RecordsMergeSummary
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordSubject
import com.sanchari.bus.data.model.RecordsDocument
import com.sanchari.bus.data.model.SubjectKinds
import java.util.UUID
import kotlinx.serialization.json.JsonObject

/**
 * User-owned calendar records (diary now; maintenance, revenue and payments later).
 * App-private and never replaced by remote updates. Entries are stored as their
 * `sanchari-records` JSON so unknown fields survive. Call from an IO dispatcher.
 */
class RecordsStore(context: Context, databaseName: String = DATABASE_NAME) :
    SQLiteOpenHelper(context, databaseName, null, 1) {
    companion object {
        const val DATABASE_NAME = "UserRecords.db"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE subjects (
                id TEXT PRIMARY KEY NOT NULL,
                kind TEXT NOT NULL,
                label TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0,
                json TEXT NOT NULL
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE records (
                id TEXT PRIMARY KEY NOT NULL,
                type TEXT NOT NULL,
                date TEXT NOT NULL,
                repeating INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0,
                json TEXT NOT NULL
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX records_date ON records(deleted, date)")
        db.execSQL("CREATE INDEX records_repeating ON records(deleted, repeating, date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Live records whose own date, or any repeat, may fall within [from]..[to]. */
    fun recordsBetween(from: CalendarDate, to: CalendarDate): List<CalendarRecord> =
        readableDatabase.query(
            "records", arrayOf("json"),
            "deleted = 0 AND ((date BETWEEN ? AND ?) OR (repeating = 1 AND date <= ?))",
            arrayOf(from.toString(), to.toString(), to.toString()), null, null, "date, id"
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(RecordsFormat.recordFromString(cursor.getString(0))) }
        }

    fun getRecord(id: String): CalendarRecord? =
        readableDatabase.query("records", arrayOf("json"), "id = ?", arrayOf(id), null, null, null).use {
            if (it.moveToFirst()) RecordsFormat.recordFromString(it.getString(0)) else null
        }

    fun subjects(includeDeleted: Boolean = false): List<RecordSubject> =
        readableDatabase.query(
            "subjects", arrayOf("json"), if (includeDeleted) null else "deleted = 0",
            null, null, null, "label COLLATE NOCASE, id"
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(RecordsFormat.subjectFromString(cursor.getString(0))) }
        }

    fun saveRecord(record: CalendarRecord) = writeRecord(writableDatabase, record)

    /**
     * Saves [record], linking it to the vehicle labelled [vehicleLabel] (matched
     * case-insensitively, created if new) or to no subject when blank.
     */
    fun saveRecordWithVehicle(record: CalendarRecord, vehicleLabel: String, now: Long): CalendarRecord {
        val label = vehicleLabel.trim()
        require(label.length <= RecordsFormat.MAX_LABEL) { "Use up to ${RecordsFormat.MAX_LABEL} characters for the vehicle." }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val subjectId = if (label.isEmpty()) null else {
                val existing = subjects().firstOrNull {
                    it.kind == SubjectKinds.VEHICLE && it.label.equals(label, ignoreCase = true)
                }
                existing?.id ?: RecordSubject(UUID.randomUUID().toString(), SubjectKinds.VEHICLE, label, updatedAt = now)
                    .also { writeSubject(db, it) }.id
            }
            val saved = record.copy(subjectId = subjectId)
            writeRecord(db, saved)
            db.setTransactionSuccessful()
            return saved
        } finally {
            db.endTransaction()
        }
    }

    /** Replaces the record with a tombstone so the deletion also reaches other devices on import. */
    fun deleteRecord(id: String, now: Long): Boolean {
        val record = getRecord(id) ?: return false
        writeRecord(
            writableDatabase,
            record.copy(
                title = "", notes = "", tags = emptyList(), data = JsonObject(emptyMap()),
                reminder = null, deleted = true, updatedAt = maxOf(now, record.updatedAt + 1)
            )
        )
        return true
    }

    /** Everything, including deletions, for export. */
    fun exportDocument(now: Long): RecordsDocument {
        val records = readableDatabase.query("records", arrayOf("json"), null, null, null, null, "date, id").use { cursor ->
            buildList { while (cursor.moveToNext()) add(RecordsFormat.recordFromString(cursor.getString(0))) }
        }
        return RecordsDocument(subjects(includeDeleted = true), records, now)
    }

    fun preview(document: RecordsDocument): RecordsMergeSummary =
        RecordsMerge.plan(document, stamps("records"), stamps("subjects")).summary

    /** Re-plans inside one transaction, so the result reflects the data at the moment of applying. */
    fun import(document: RecordsDocument): RecordsMergeSummary {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val plan = RecordsMerge.plan(document, stamps("records"), stamps("subjects"))
            plan.subjects.forEach { writeSubject(db, it) }
            plan.records.forEach { writeRecord(db, it) }
            db.setTransactionSuccessful()
            return plan.summary
        } finally {
            db.endTransaction()
        }
    }

    private fun stamps(table: String): Map<String, RecordStamp> =
        readableDatabase.query(table, arrayOf("id", "updated_at", "deleted"), null, null, null, null, null).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), RecordStamp(cursor.getLong(1), cursor.getInt(2) == 1)) }
        }

    private fun writeRecord(db: SQLiteDatabase, record: CalendarRecord) {
        val values = ContentValues().apply {
            put("id", record.id)
            put("type", record.type)
            put("date", record.date.toString())
            put("repeating", if (record.recurrence != null) 1 else 0)
            put("updated_at", record.updatedAt)
            put("deleted", if (record.deleted) 1 else 0)
            put("json", RecordsFormat.recordToString(record))
        }
        db.insertWithOnConflict("records", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun writeSubject(db: SQLiteDatabase, subject: RecordSubject) {
        val values = ContentValues().apply {
            put("id", subject.id)
            put("kind", subject.kind)
            put("label", subject.label)
            put("updated_at", subject.updatedAt)
            put("deleted", if (subject.deleted) 1 else 0)
            put("json", RecordsFormat.subjectToString(subject))
        }
        db.insertWithOnConflict("subjects", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }
}
