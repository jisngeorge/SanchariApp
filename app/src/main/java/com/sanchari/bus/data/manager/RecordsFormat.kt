package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordSubject
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.data.model.RecordsDocument
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency
import com.sanchari.bus.data.model.Reminder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Reads and writes the `sanchari-records` file format documented in
 * `docs\calendar-records.md`. Pure and strict: any invalid entry rejects the
 * whole file with an [IllegalArgumentException] describing where it is.
 */
object RecordsFormat {
    const val FORMAT = "sanchari-records"
    const val VERSION = 2
    const val MAX_BYTES = 5 * 1024 * 1024
    const val MAX_RECORDS = 20_000
    const val MAX_SUBJECTS = 500
    const val MAX_TITLE = 200
    const val MAX_NOTES = 10_000
    const val MAX_TAGS = 20
    const val MAX_TAG = 40
    const val MAX_LABEL = 100
    const val MAX_PAYLOAD = 20_000
    const val MAX_INTERVAL = 999
    const val MAX_COUNT = 10_000
    const val MAX_REMINDER_MINUTES = 525_600

    private val ID = Regex("[A-Za-z0-9._:-]{1,64}")
    private val TYPE = Regex("[a-z][a-z0-9_]{0,31}")
    private val TIME = Regex("([01]\\d|2[0-3]):[0-5]\\d")
    private val TIMESTAMP = Regex(
        """(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|[+-]\d{2}:?\d{2})"""
    )
    private val RECORD_KEYS = setOf(
        "id", "type", "date", "time", "title", "notes", "tags", "subjectId",
        "recurrence", "reminder", "data", "createdAt", "updatedAt", "deleted",
        "color", "templateId", "templateDate"
    )
    private val SUBJECT_KEYS = setOf("id", "kind", "label", "serviceId", "updatedAt", "deleted")
    private const val DAY_MILLIS = 86_400_000L

    private val reader = Json
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val writer = Json { prettyPrint = true; prettyPrintIndent = "  " }
    private val compact = Json

    fun isTime(value: String) = TIME.matches(value)

    fun isId(value: String) = ID.matches(value)

    fun isType(value: String) = TYPE.matches(value)

    fun parse(bytes: ByteArray): RecordsDocument {
        require(bytes.size <= MAX_BYTES) { "The file exceeds the 5 MB limit." }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("The file must be valid UTF-8.", e)
        }
        return parse(text)
    }

    fun parse(text: String): RecordsDocument {
        val root = try {
            reader.parseToJsonElement(text.removePrefix("\uFEFF"))
        } catch (e: SerializationException) {
            throw IllegalArgumentException("This is not a valid JSON file.", e)
        }
        require(root is JsonObject && root.string("format") == FORMAT) { "This is not a Sanchari records file." }
        val version = (root["formatVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: throw IllegalArgumentException("The file has no valid formatVersion.")
        require(version <= VERSION) { "This file needs a newer version of Sanchari." }
        require(version >= 1) { "Unsupported records file version." }

        val subjectsJson = root.array("subjects", "subjects")
        val recordsJson = root.array("records", "records")
        require(subjectsJson.size <= MAX_SUBJECTS) { "The file has more than $MAX_SUBJECTS subjects." }
        require(recordsJson.size <= MAX_RECORDS) { "The file has more than $MAX_RECORDS records." }

        val subjects = LinkedHashMap<String, RecordSubject>()
        subjectsJson.forEachIndexed { index, element ->
            val where = "Subject ${index + 1}"
            val obj = element as? JsonObject ?: throw IllegalArgumentException("$where must be an object.")
            val explicit = obj.containsKey("id")
            val subject = decodeSubject(obj, where)
            if (subjects.containsKey(subject.id)) require(!explicit) { "$where repeats the id ${subject.id}." }
            else subjects[subject.id] = subject
        }
        val records = LinkedHashMap<String, CalendarRecord>()
        recordsJson.forEachIndexed { index, element ->
            val where = "Record ${index + 1}"
            val obj = element as? JsonObject ?: throw IllegalArgumentException("$where must be an object.")
            val explicit = obj.containsKey("id")
            val record = decodeRecord(obj, where)
            if (records.containsKey(record.id)) require(!explicit) { "$where repeats the id ${record.id}." }
            else records[record.id] = record
        }
        val exportedAt = root.string("exportedAt")?.let(::parseTimestamp)
        return RecordsDocument(subjects.values.toList(), records.values.toList(), exportedAt)
    }

    fun serialize(document: RecordsDocument, versionCode: Int? = null): String {
        val root = LinkedHashMap<String, JsonElement>()
        root["format"] = JsonPrimitive(FORMAT)
        root["formatVersion"] = JsonPrimitive(VERSION)
        document.exportedAt?.let { root["exportedAt"] = JsonPrimitive(formatTimestamp(it)) }
        versionCode?.let { root["app"] = JsonObject(mapOf("versionCode" to JsonPrimitive(it))) }
        root["subjects"] = JsonArray(document.subjects.map(::encodeSubject))
        root["records"] = JsonArray(document.records.map(::encodeRecord))
        return writer.encodeToString(JsonElement.serializer(), JsonObject(root))
    }

    /** Compact single-record JSON used for local storage. */
    fun recordToString(record: CalendarRecord): String =
        compact.encodeToString(JsonElement.serializer(), encodeRecord(record))

    fun recordFromString(text: String): CalendarRecord =
        decodeRecord(reader.parseToJsonElement(text) as JsonObject, "Stored record")

    fun subjectToString(subject: RecordSubject): String =
        compact.encodeToString(JsonElement.serializer(), encodeSubject(subject))

    fun subjectFromString(text: String): RecordSubject =
        decodeSubject(reader.parseToJsonElement(text) as JsonObject, "Stored subject")

    fun encodeRecord(record: CalendarRecord): JsonObject {
        val map = LinkedHashMap<String, JsonElement>()
        map["id"] = JsonPrimitive(record.id)
        map["type"] = JsonPrimitive(record.type)
        map["date"] = JsonPrimitive(record.date.toString())
        record.time?.let { map["time"] = JsonPrimitive(it) }
        map["title"] = JsonPrimitive(record.title)
        map["notes"] = JsonPrimitive(record.notes)
        if (record.tags.isNotEmpty()) map["tags"] = JsonArray(record.tags.map(::JsonPrimitive))
        record.subjectId?.let { map["subjectId"] = JsonPrimitive(it) }
        record.recurrence?.let { recurrence ->
            map["recurrence"] = JsonObject(buildMap {
                put("freq", JsonPrimitive(recurrence.frequency.key))
                put("interval", JsonPrimitive(recurrence.interval))
                recurrence.until?.let { put("until", JsonPrimitive(it.toString())) }
                recurrence.count?.let { put("count", JsonPrimitive(it)) }
            })
        }
        record.reminder?.let { reminder ->
            map["reminder"] = JsonObject(buildMap {
                put("minutesBefore", JsonPrimitive(reminder.minutesBefore))
                reminder.time?.let { put("time", JsonPrimitive(it)) }
            })
        }
        record.color?.let { map["color"] = JsonPrimitive(it) }
        record.templateId?.let { map["templateId"] = JsonPrimitive(it) }
        record.templateDate?.let { map["templateDate"] = JsonPrimitive(it.toString()) }
        if (record.data.isNotEmpty()) map["data"] = record.data
        map["createdAt"] = JsonPrimitive(formatTimestamp(record.createdAt))
        map["updatedAt"] = JsonPrimitive(formatTimestamp(record.updatedAt))
        if (record.deleted) map["deleted"] = JsonPrimitive(true)
        record.extras.forEach { (key, value) -> if (key !in RECORD_KEYS) map[key] = value }
        return JsonObject(map)
    }

    fun encodeSubject(subject: RecordSubject): JsonObject {
        val map = LinkedHashMap<String, JsonElement>()
        map["id"] = JsonPrimitive(subject.id)
        map["kind"] = JsonPrimitive(subject.kind)
        map["label"] = JsonPrimitive(subject.label)
        subject.serviceId?.let { map["serviceId"] = JsonPrimitive(it) }
        map["updatedAt"] = JsonPrimitive(formatTimestamp(subject.updatedAt))
        if (subject.deleted) map["deleted"] = JsonPrimitive(true)
        subject.extras.forEach { (key, value) -> if (key !in SUBJECT_KEYS) map[key] = value }
        return JsonObject(map)
    }

    fun decodeRecord(obj: JsonObject, where: String): CalendarRecord {
        val type = obj.string("type", where)?.trim()
            ?: throw IllegalArgumentException("$where needs a type.")
        require(isType(type)) { "$where has an invalid type \"$type\"." }
        val dateText = obj.string("date", where) ?: throw IllegalArgumentException("$where needs a date.")
        val date = CalendarDate.parse(dateText.trim())
            ?: throw IllegalArgumentException("$where has an invalid date; use yyyy-MM-dd.")
        val time = obj.string("time", where)?.trim()?.takeIf(String::isNotEmpty)
        require(time == null || isTime(time)) { "$where has an invalid time; use 24-hour HH:mm." }
        val title = obj.string("title", where)?.trim().orEmpty()
        require(title.length <= MAX_TITLE) { "$where has a title longer than $MAX_TITLE characters." }
        val notes = obj.string("notes", where).orEmpty().trimEnd()
        require(notes.length <= MAX_NOTES) { "$where has notes longer than $MAX_NOTES characters." }
        val tags = decodeTags(obj["tags"], where)
        val subjectId = obj.string("subjectId", where)?.trim()?.takeIf(String::isNotEmpty)
        require(subjectId == null || isId(subjectId)) { "$where has an invalid subjectId." }
        val recurrence = decodeRecurrence(obj["recurrence"], date, where)
        val reminder = decodeReminder(obj["reminder"], where)
        val data = when (val value = obj["data"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> throw IllegalArgumentException("$where has data that is not an object.")
        }
        require(compact.encodeToString(JsonElement.serializer(), data).length <= MAX_PAYLOAD) {
            "$where has data larger than $MAX_PAYLOAD characters."
        }
        val updatedAt = obj.timestamp("updatedAt", where) ?: 0L
        val createdAt = obj.timestamp("createdAt", where) ?: updatedAt
        val deleted = obj.boolean("deleted", where)
        require(type != RecordTypes.DIARY_TEMPLATE || deleted || recurrence?.until != null) {
            "$where needs a Repeat until date for its template."
        }
        val color = obj.int("color", where)
        require(color == null || color in 0 until RecordTemplates.COLOR_COUNT) { "$where has an invalid color." }
        val templateId = obj.string("templateId", where)
        require(templateId == null || isId(templateId)) { "$where has an invalid templateId." }
        val templateDate = obj.string("templateDate", where)?.let {
            CalendarDate.parse(it) ?: throw IllegalArgumentException("$where has an invalid templateDate.")
        }
        require((templateId == null) == (templateDate == null)) { "$where needs both templateId and templateDate." }
        val id = obj.string("id", where)?.trim()?.also {
            require(isId(it)) { "$where has an invalid id; use up to 64 letters, digits, '.', '_', ':' or '-'." }
        } ?: generatedId("r", type, date.toString(), time.orEmpty(), title, notes)
        val extras = JsonObject(obj.filterKeys { it !in RECORD_KEYS })
        return CalendarRecord(
            id, type, date, time, title, notes, tags, subjectId, recurrence, reminder,
            data, createdAt, updatedAt, deleted, extras, color, templateId, templateDate
        )
    }

    fun decodeSubject(obj: JsonObject, where: String): RecordSubject {
        val kind = obj.string("kind", where)?.trim() ?: throw IllegalArgumentException("$where needs a kind.")
        require(isType(kind)) { "$where has an invalid kind \"$kind\"." }
        val label = obj.string("label", where)?.trim().orEmpty()
        require(label.isNotEmpty() && label.length <= MAX_LABEL) {
            "$where needs a label of up to $MAX_LABEL characters."
        }
        val serviceId = obj.string("serviceId", where)?.trim()?.takeIf(String::isNotEmpty)
        val id = obj.string("id", where)?.trim()?.also {
            require(isId(it)) { "$where has an invalid id." }
        } ?: generatedId("s", kind, label.lowercase())
        return RecordSubject(
            id, kind, label, serviceId, obj.timestamp("updatedAt", where) ?: 0L,
            obj.boolean("deleted", where), JsonObject(obj.filterKeys { it !in SUBJECT_KEYS })
        )
    }

    /** Stable ID for entries written by hand without one, so re-importing the same file does not duplicate them. */
    fun generatedId(prefix: String, vararg parts: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(parts.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        return "$prefix-" + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    fun formatTimestamp(millis: Long): String {
        val day = Math.floorDiv(millis, DAY_MILLIS)
        val rest = Math.floorMod(millis, DAY_MILLIS)
        val date = CalendarDate.ofEpochDay(day)
        return "%sT%02d:%02d:%02d.%03dZ".format(
            date, rest / 3_600_000, rest / 60_000 % 60, rest / 1000 % 60, rest % 1000
        )
    }

    /** ISO-8601 date-time with `Z` or a numeric offset, as epoch milliseconds; null if invalid. */
    fun parseTimestamp(text: String): Long? {
        val match = TIMESTAMP.matchEntire(text.trim()) ?: return null
        val groups = match.groupValues
        val date = CalendarDate.parse("${groups[1]}-${groups[2]}-${groups[3]}") ?: return null
        val hour = groups[4].toInt()
        val minute = groups[5].toInt()
        val second = groups[6].ifEmpty { "0" }.toInt()
        if (hour > 23 || minute > 59 || second > 59) return null
        val millis = groups[7].padEnd(3, '0').take(3).ifEmpty { "0" }.toInt()
        val zone = groups[8]
        val offsetMinutes = if (zone == "Z") 0 else {
            val digits = zone.substring(1).replace(":", "")
            val oh = digits.take(2).toInt()
            val om = digits.drop(2).toInt()
            if (oh > 18 || om > 59) return null
            (oh * 60 + om) * if (zone[0] == '-') -1 else 1
        }
        val result = date.toEpochDay() * DAY_MILLIS + hour * 3_600_000L + minute * 60_000L +
            second * 1000L + millis - offsetMinutes * 60_000L
        return result.takeIf { it >= 0 }
    }

    private fun decodeTags(element: JsonElement?, where: String): List<String> {
        if (element == null || element == JsonNull) return emptyList()
        val array = element as? JsonArray ?: throw IllegalArgumentException("$where has tags that are not a list.")
        val tags = array.map {
            val tag = (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content?.trim()
                ?: throw IllegalArgumentException("$where has a tag that is not text.")
            require(tag.length <= MAX_TAG) { "$where has a tag longer than $MAX_TAG characters." }
            tag
        }.filter(String::isNotEmpty).distinctBy(String::lowercase)
        require(tags.size <= MAX_TAGS) { "$where has more than $MAX_TAGS tags." }
        return tags
    }

    private fun decodeRecurrence(element: JsonElement?, date: CalendarDate, where: String): Recurrence? {
        if (element == null || element == JsonNull) return null
        val obj = element as? JsonObject ?: throw IllegalArgumentException("$where has an invalid recurrence.")
        val frequency = obj.string("freq", where)?.let(RecurrenceFrequency::fromKey)
            ?: throw IllegalArgumentException("$where needs recurrence freq daily, weekly, monthly or yearly.")
        val interval = obj.int("interval", where) ?: 1
        require(interval in 1..MAX_INTERVAL) { "$where needs a recurrence interval from 1 to $MAX_INTERVAL." }
        val until = obj.string("until", where)?.let {
            CalendarDate.parse(it.trim()) ?: throw IllegalArgumentException("$where has an invalid recurrence until date.")
        }
        require(until == null || until >= date) { "$where repeats until a date before it starts." }
        val count = obj.int("count", where)
        require(count == null || count in 1..MAX_COUNT) { "$where needs a recurrence count from 1 to $MAX_COUNT." }
        return Recurrence(frequency, interval, until, count)
    }

    private fun decodeReminder(element: JsonElement?, where: String): Reminder? {
        if (element == null || element == JsonNull) return null
        val obj = element as? JsonObject ?: throw IllegalArgumentException("$where has an invalid reminder.")
        val minutes = obj.int("minutesBefore", where)
            ?: throw IllegalArgumentException("$where needs reminder minutesBefore.")
        require(minutes in 0..MAX_REMINDER_MINUTES) { "$where has an invalid reminder minutesBefore." }
        val time = obj.string("time", where)
        require(time == null || isTime(time)) { "$where has an invalid reminder time." }
        return Reminder(minutes, time)
    }

    private fun JsonObject.string(key: String, where: String = "The file"): String? = when (val value = this[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (value.isString) value.content else throw IllegalArgumentException("$where: $key must be text.")
        else -> throw IllegalArgumentException("$where: $key must be text.")
    }

    private fun JsonObject.int(key: String, where: String): Int? = when (val value = this[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> value.takeUnless { it.isString }?.intOrNull
            ?: throw IllegalArgumentException("$where: $key must be a whole number.")
        else -> throw IllegalArgumentException("$where: $key must be a whole number.")
    }

    private fun JsonObject.boolean(key: String, where: String): Boolean = when (val value = this[key]) {
        null, JsonNull -> false
        is JsonPrimitive -> value.takeUnless { it.isString }?.booleanOrNull
            ?: throw IllegalArgumentException("$where: $key must be true or false.")
        else -> throw IllegalArgumentException("$where: $key must be true or false.")
    }

    private fun JsonObject.timestamp(key: String, where: String): Long? = string(key, where)?.let {
        parseTimestamp(it) ?: throw IllegalArgumentException("$where: $key must be an ISO-8601 date-time.")
    }

    private fun JsonObject.array(key: String, where: String): JsonArray = when (val value = this[key]) {
        null, JsonNull -> JsonArray(emptyList())
        is JsonArray -> value
        else -> throw IllegalArgumentException("$where must be a list.")
    }
}
