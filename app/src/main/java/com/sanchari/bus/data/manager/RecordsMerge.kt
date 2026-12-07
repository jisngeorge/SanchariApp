package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordSubject
import com.sanchari.bus.data.model.RecordsDocument

/** What the app already has for an ID. */
data class RecordStamp(val updatedAt: Long, val deleted: Boolean)

/** Counts shown before an import is applied. Unchanged includes entries where the local copy is the same or newer. */
data class RecordsMergeSummary(
    val added: Int = 0,
    val updated: Int = 0,
    val deleted: Int = 0,
    val unchanged: Int = 0,
    val subjectsAdded: Int = 0,
    val subjectsUpdated: Int = 0
) {
    val changes: Int get() = added + updated + deleted + subjectsAdded + subjectsUpdated
}

data class RecordsMergePlan(
    val records: List<CalendarRecord>,
    val subjects: List<RecordSubject>,
    val summary: RecordsMergeSummary
)

/**
 * Merges by ID: unknown IDs are added, and an incoming entry replaces a local one
 * only when its `updatedAt` is strictly newer. Deletions travel as tombstones.
 */
object RecordsMerge {
    fun plan(
        incoming: RecordsDocument,
        existingRecords: Map<String, RecordStamp>,
        existingSubjects: Map<String, RecordStamp>
    ): RecordsMergePlan {
        var added = 0
        var updated = 0
        var deleted = 0
        var unchanged = 0
        val records = incoming.records.filter { record ->
            val local = existingRecords[record.id]
            val write = local == null || record.updatedAt > local.updatedAt
            when {
                !write -> unchanged++
                record.deleted -> if (local != null && !local.deleted) deleted++ else unchanged++
                local == null || local.deleted -> added++
                else -> updated++
            }
            write
        }
        var subjectsAdded = 0
        var subjectsUpdated = 0
        val subjects = incoming.subjects.filter { subject ->
            val local = existingSubjects[subject.id]
            val write = local == null || subject.updatedAt > local.updatedAt
            if (write && !subject.deleted) {
                if (local == null || local.deleted) subjectsAdded++ else subjectsUpdated++
            } else if (write && local != null && !local.deleted) {
                subjectsUpdated++
            }
            write
        }
        return RecordsMergePlan(
            records, subjects,
            RecordsMergeSummary(added, updated, deleted, unchanged, subjectsAdded, subjectsUpdated)
        )
    }
}
