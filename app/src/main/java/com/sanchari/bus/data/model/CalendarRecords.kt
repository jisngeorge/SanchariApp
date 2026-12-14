package com.sanchari.bus.data.model

import java.util.Calendar
import kotlinx.serialization.json.JsonObject

/** A local calendar date without time zone, written as `yyyy-MM-dd`. */
data class CalendarDate(val year: Int, val month: Int, val day: Int) : Comparable<CalendarDate> {
    init {
        require(year in MIN_YEAR..MAX_YEAR && month in 1..12 && day in 1..daysInMonth(year, month)) {
            "Invalid date."
        }
    }

    /** Days since 1970-01-01 (proleptic Gregorian). */
    fun toEpochDay(): Long {
        val y = if (month <= 2) year - 1L else year.toLong()
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    fun plusDays(days: Long): CalendarDate = ofEpochDay(toEpochDay() + days)

    /** Adds whole months, clamping the day to the target month's length (31 Jan + 1 month = 28/29 Feb). */
    fun plusMonths(months: Long): CalendarDate {
        val index = year * 12L + (month - 1) + months
        val newYear = Math.floorDiv(index, 12L).toInt()
        val newMonth = Math.floorMod(index, 12L).toInt() + 1
        return CalendarDate(newYear, newMonth, minOf(day, daysInMonth(newYear, newMonth)))
    }

    /** 0 = Sunday ... 6 = Saturday. */
    fun dayOfWeek(): Int = Math.floorMod(toEpochDay() + 4, 7L).toInt()

    fun monthIndex(): Long = year * 12L + (month - 1)

    fun firstOfMonth(): CalendarDate = CalendarDate(year, month, 1)

    fun lastOfMonth(): CalendarDate = CalendarDate(year, month, daysInMonth(year, month))

    override fun compareTo(other: CalendarDate): Int = toEpochDay().compareTo(other.toEpochDay())

    override fun toString(): String = "%04d-%02d-%02d".format(year, month, day)

    companion object {
        const val MIN_YEAR = 1900
        const val MAX_YEAR = 2999
        private val PATTERN = Regex("""(\d{4})-(\d{2})-(\d{2})""")

        fun isLeapYear(year: Int) = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

        fun daysInMonth(year: Int, month: Int): Int = when (month) {
            2 -> if (isLeapYear(year)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        fun parse(text: String): CalendarDate? {
            val match = PATTERN.matchEntire(text) ?: return null
            val (y, m, d) = match.destructured
            val year = y.toInt()
            val month = m.toInt()
            val day = d.toInt()
            if (year !in MIN_YEAR..MAX_YEAR || month !in 1..12 || day !in 1..daysInMonth(year, month)) return null
            return CalendarDate(year, month, day)
        }

        fun ofEpochDay(epochDay: Long): CalendarDate {
            val z = epochDay + 719468
            val era = Math.floorDiv(z, 146097L)
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val day = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val year = (yoe + era * 400 + if (month <= 2) 1 else 0).toInt()
            return CalendarDate(year, month, day)
        }

        fun of(calendar: Calendar): CalendarDate = CalendarDate(
            calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH)
        )

        fun today(): CalendarDate = of(Calendar.getInstance())
    }
}

enum class RecurrenceFrequency(val key: String) {
    DAILY("daily"), WEEKLY("weekly"), MONTHLY("monthly"), YEARLY("yearly");

    companion object {
        fun fromKey(key: String): RecurrenceFrequency? = entries.firstOrNull { it.key == key }
    }
}

/** Repeats a record from its own date. [count] includes the first occurrence. */
data class Recurrence(
    val frequency: RecurrenceFrequency,
    val interval: Int = 1,
    val until: CalendarDate? = null,
    val count: Int? = null
)

/** An optional separate wall-clock time is used for all-day notes. */
data class Reminder(val minutesBefore: Int, val time: String? = null)

/** Known record types. Other valid type strings are kept and shown as generic entries. */
object RecordTypes {
    const val DIARY = "diary"
    const val DIARY_TEMPLATE = "diary_template"
    const val MAINTENANCE = "maintenance"
    const val REVENUE = "revenue"
    const val PAYMENT = "payment"
}

object SubjectKinds {
    const val VEHICLE = "vehicle"
}

/** Something records may refer to, such as a vehicle. [extras] keeps unknown fields for round trips. */
data class RecordSubject(
    val id: String,
    val kind: String,
    val label: String,
    val serviceId: String? = null,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val extras: JsonObject = JsonObject(emptyMap())
)

/**
 * One dated entry. [data] is the type-specific payload and [extras] keeps unknown
 * top-level fields so newer files survive an import/export round trip.
 */
data class CalendarRecord(
    val id: String,
    val type: String,
    val date: CalendarDate,
    val time: String? = null,
    val title: String = "",
    val notes: String = "",
    val tags: List<String> = emptyList(),
    val subjectId: String? = null,
    val recurrence: Recurrence? = null,
    val reminder: Reminder? = null,
    val data: JsonObject = JsonObject(emptyMap()),
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val extras: JsonObject = JsonObject(emptyMap()),
    val color: Int? = null,
    val templateId: String? = null,
    val templateDate: CalendarDate? = null
)

data class RecordsDocument(
    val subjects: List<RecordSubject>,
    val records: List<CalendarRecord>,
    val exportedAt: Long? = null
)
