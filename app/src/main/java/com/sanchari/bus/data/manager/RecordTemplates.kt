package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes

object RecordTemplates {
    const val COLOR_COUNT = 8

    fun colorIndex(record: CalendarRecord): Int =
        record.color ?: Math.floorMod((record.templateId ?: record.id).hashCode(), COLOR_COUNT)

    /** Stable identities mean re-saving a template cannot recreate a deleted or edited day. */
    fun entries(template: CalendarRecord): List<CalendarRecord> {
        require(template.type == RecordTypes.DIARY_TEMPLATE) { "This is not a diary template." }
        val recurrence = requireNotNull(template.recurrence) { "Choose how often the template repeats." }
        val end = requireNotNull(recurrence.until) { "Choose a Repeat until date." }
        require(end >= template.date) { "The end date must be on or after the start date." }
        val dates = RecurrenceExpander.occurrences(
            template.date, recurrence, template.date, end, RecordsFormat.MAX_RECORDS + 1
        )
        require(dates.size < RecordsFormat.MAX_RECORDS) { "This template creates too many entries. Choose an earlier end date." }
        return dates.map { date ->
            template.copy(
                id = RecordsFormat.generatedId("day", template.id, date.toString()),
                type = RecordTypes.DIARY, date = date, recurrence = null,
                templateId = template.id, templateDate = date, color = colorIndex(template)
            )
        }
    }
}
