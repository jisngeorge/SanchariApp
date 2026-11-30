package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatVisit
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class SeatRouteRow(
    val routeStopId: Int,
    val stopId: Int,
    val stopOrder: Int,
    val name: String,
    val scheduledTime: String?
)

data class SeatImportPreview(
    val serviceId: String,
    val operatingDate: String,
    val timetableVersion: Int,
    val journey: SeatJourney,
    val serviceName: String = serviceId,
    val busType: String = "",
    val temporary: Boolean = false
)

data class SeatFileStop(val name: String, val time: String? = null)

/** One passenger booking. Missing stops mean the start or end of the trip. */
data class SeatFileBooking(
    val bookingReference: String,
    val seat: String,
    val boardingStop: String? = null,
    val alightingStop: String? = null,
    val passengerName: String? = null,
    val passengerPhone: String? = null
)

/** Validated, trimmed contents of a booking file. Everything except the bookings is an optional hint. */
data class SeatBookingData(
    val bookings: List<SeatFileBooking>,
    val totalSeats: Int? = null,
    val layout: SeatLayout? = null,
    val date: String? = null,
    val serviceName: String? = null,
    val busType: String? = null,
    val departureTime: String? = null,
    val vehicleNumber: String? = null,
    val stops: List<SeatFileStop>? = null
) {
    /** Distinct stop names in file order: listed trip stops first, then booking stops. */
    val stopNames: List<String> by lazy {
        val names = linkedMapOf<String, String>()
        stops.orEmpty().forEach { names.putIfAbsent(SeatImport.key(it.name), it.name) }
        bookings.forEach { booking ->
            listOfNotNull(booking.boardingStop, booking.alightingStop).forEach { names.putIfAbsent(SeatImport.key(it), it) }
        }
        names.values.toList()
    }

    /** Stop names used by bookings; these must be matched to the chosen route. */
    val bookingStopNames: List<String> by lazy {
        bookings.flatMap { listOfNotNull(it.boardingStop, it.alightingStop) }.distinctBy(SeatImport::key)
    }

    val bookedSeats: List<String> by lazy { bookings.map { it.seat }.distinct() }

    /** Seat count stated by the file, directly or through its seat layout. */
    val statedSeats: Int? get() = totalSeats ?: layout?.let(SeatPlans::seatCount)
}

data class SeatServiceRoute(
    val serviceId: String,
    val name: String,
    val type: String,
    val rows: List<SeatRouteRow>
)

data class SeatServiceMatch(
    val serviceId: String,
    val serviceName: String,
    val busType: String,
    val visits: List<SeatVisit>,
    /** True when every booking fits the route using stop names exactly as written in the file. */
    val fitsBookings: Boolean,
    /** Number of the file's booking stop names found on the route. */
    val matchedStops: Int,
    /** 2 for an exact service-name match, 1 for a partial match, otherwise 0. */
    val nameScore: Int,
    val typeMatches: Boolean,
    /** Scheduled departure at the first boarding stop (or the route start), when known. */
    val referenceTime: String?,
    /** Minutes between the file's departure time and [referenceTime], when both are known. */
    val timeDifference: Int?
)

object SeatImport {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_SEATS = 200
    const val MAX_BOOKINGS = 2000
    private val json = Json { isLenient = false }
    private val timePattern = Regex("""([01]\d|2[0-3]):[0-5]\d""")
    private val whitespace = Regex("""\s+""")

    private val seatKeys = aliases("seat", "seatNumber", "seatNo", "seatLabel")
    private val referenceKeys = aliases("bookingReference", "reference", "bookingId", "bookingNumber", "pnr", "ticketNumber", "ticket")
    private val boardingKeys = aliases("boardingStop", "boarding", "boardingPoint", "from", "fromStop", "origin")
    private val alightingKeys = aliases("alightingStop", "alighting", "alightingPoint", "droppingPoint", "dropStop", "to", "toStop", "destination")
    private val nameKeys = aliases("passengerName", "name", "passenger")
    private val phoneKeys = aliases("passengerPhone", "phone", "phoneNumber", "mobile", "mobileNumber", "contactNumber", "contact")
    private val bookingListKeys = aliases("bookings", "passengers", "reservations")
    private val totalSeatKeys = aliases("totalSeats", "seatCount", "numberOfSeats", "seatsTotal")

    /** Comparison key for stop and service names: trimmed, collapsed spaces, case-insensitive. */
    fun key(name: String): String = name.trim().replace(whitespace, " ").lowercase(Locale.ROOT)

    fun isTime(value: String): Boolean = timePattern.matches(value)

    /** Parses a JSON object, a JSON array of bookings, or a CSV file with a header row. */
    fun parse(bytes: ByteArray): SeatBookingData {
        require(bytes.size <= MAX_BYTES) { "The file exceeds the 2 MB limit." }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("The file must be valid UTF-8.", e)
        }
        val trimmed = text.trimStart()
        return when {
            trimmed.startsWith("{") || trimmed.startsWith("[") -> parseJson(text)
            trimmed.isEmpty() -> throw IllegalArgumentException("The file is empty.")
            else -> parseCsv(text)
        }
    }

    private fun parseJson(text: String): SeatBookingData {
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Invalid JSON. Check the file format.", e)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid JSON. Check the file format.", e)
        }
        if (root is JsonArray) return validate(bookingRows(root), Hints())
        val file = root as? JsonObject ?: throw IllegalArgumentException("The file must contain a list of bookings.")
        val fields = normalized(file)
        val version = fields["formatversion"]?.let { primitive(it, "formatVersion") }
        require(version == null || version == "1" || version == "2") { "Unsupported booking file format version." }
        val trip = (fields["trip"] as? JsonObject)?.let(::normalized).orEmpty()
        fun hint(name: String) = (fields[name] ?: trip[name])?.let { primitive(it, name) }?.let(::clean)?.takeIf { it.isNotEmpty() }
        val list = bookingListKeys.firstNotNullOfOrNull { fields[it] }
            ?: throw IllegalArgumentException("The file must contain a \"bookings\" list.")
        val bookings = list as? JsonArray ?: throw IllegalArgumentException("\"bookings\" must be a list.")
        val total = totalSeatKeys.firstNotNullOfOrNull { fields[it] ?: trip[it] }?.let { value ->
            primitive(value, "totalSeats")?.toIntOrNull()
                ?: throw IllegalArgumentException("totalSeats must be a whole number.")
        }
        val stops = (fields["stops"] ?: trip["stops"])?.let(::stopHints)
        val hints = Hints(
            total, layout(fields["seats"], fields["seatlayout"]), hint("date"), hint("servicename"),
            hint("bustype"), hint("departuretime"), hint("vehiclenumber"), stops
        )
        return validate(bookingRows(bookings), hints)
    }

    private data class Hints(
        val totalSeats: Int? = null,
        val layout: SeatLayout? = null,
        val date: String? = null,
        val serviceName: String? = null,
        val busType: String? = null,
        val departureTime: String? = null,
        val vehicleNumber: String? = null,
        val stops: List<SeatFileStop>? = null
    )

    /** Raw booking fields keyed by role; null values are missing fields. */
    private data class RawBooking(
        val seat: String?,
        val reference: String?,
        val boarding: String?,
        val alighting: String?,
        val name: String?,
        val phone: String?
    )

    private fun bookingRows(list: JsonArray): List<RawBooking> {
        require(list.size <= MAX_BOOKINGS) { "The file contains more than 2,000 bookings." }
        return list.mapIndexed { index, element ->
            val row = element as? JsonObject ?: throw IllegalArgumentException("Booking ${index + 1} must be an object.")
            val fields = normalized(row)
            fun value(keys: List<String>, label: String) =
                keys.firstNotNullOfOrNull { fields[it] }?.let { primitive(it, "Booking ${index + 1} $label") }
            RawBooking(
                value(seatKeys, "seat"), value(referenceKeys, "reference"), value(boardingKeys, "boarding stop"),
                value(alightingKeys, "alighting stop"), value(nameKeys, "name"), value(phoneKeys, "phone")
            )
        }
    }

    private fun parseCsv(text: String): SeatBookingData {
        val firstLine = text.lineSequence().first()
        val delimiter = listOf(',', ';', '\t').maxByOrNull { d -> firstLine.count { it == d } } ?: ','
        val rows = csvRows(text, delimiter).filter { row -> row.any { it.isNotBlank() } }
        require(rows.isNotEmpty()) { "The file is empty." }
        val header = rows.first().map { normalizeKey(it) }
        fun column(keys: List<String>) = keys.firstNotNullOfOrNull { key -> header.indexOf(key).takeIf { it >= 0 } }
        val seat = column(seatKeys)
            ?: throw IllegalArgumentException("The CSV header must include a seat column, for example: seat,passengerName,passengerPhone,boardingStop,alightingStop.")
        val columns = listOf(seat, column(referenceKeys), column(boardingKeys), column(alightingKeys), column(nameKeys), column(phoneKeys))
        require(rows.size - 1 <= MAX_BOOKINGS) { "The file contains more than 2,000 bookings." }
        val bookings = rows.drop(1).map { row ->
            val values = columns.map { index -> index?.let { row.getOrNull(it) } }
            RawBooking(values[0], values[1], values[2], values[3], values[4], values[5])
        }
        return validate(bookings, Hints())
    }

    private fun validate(raw: List<RawBooking>, hints: Hints): SeatBookingData {
        require(raw.isNotEmpty()) { "The file contains no bookings." }
        require(hints.date == null || validDate(hints.date)) { "The trip date must use the YYYY-MM-DD format." }
        require(hints.departureTime == null || isTime(hints.departureTime)) {
            "The departure time must use the 24-hour HH:mm format."
        }
        val given = raw.mapNotNull { it.reference?.trim()?.takeIf(String::isNotEmpty) }
        require(given.distinct().size == given.size) { "Booking references must be unique." }
        val generated = generateSequence(1) { it + 1 }.map { "B$it" }.filter { it !in given }.iterator()
        val bookings = raw.mapIndexed { index, row ->
            val reference = row.reference?.trim()?.takeIf(String::isNotEmpty) ?: generated.next()
            val label = "Booking ${index + 1}"
            val seat = row.seat?.trim().orEmpty()
            require(seat.isNotEmpty()) { "$label has no seat number." }
            require(seat.length <= SeatPlans.MAX_LABEL_LENGTH) {
                "$label: seat numbers can have at most ${SeatPlans.MAX_LABEL_LENGTH} characters."
            }
            val from = row.boarding?.let(::clean)?.takeIf(String::isNotEmpty)
            val to = row.alighting?.let(::clean)?.takeIf(String::isNotEmpty)
            require(from == null || to == null || key(from) != key(to)) { "$label boards and gets off at the same stop." }
            SeatFileBooking(
                reference, seat, from, to,
                row.name?.trim()?.takeIf(String::isNotEmpty), row.phone?.trim()?.takeIf(String::isNotEmpty)
            )
        }
        val total = hints.totalSeats
        require(total == null || total in 1..MAX_SEATS) { "totalSeats must be between 1 and $MAX_SEATS." }
        val layout = hints.layout
        require(total == null || layout == null || SeatPlans.seatCount(layout) == total) {
            "totalSeats does not match the seat layout."
        }
        val booked = bookings.map { it.seat }.distinct()
        require(total == null || booked.size <= total) { "The bookings use more seats than totalSeats." }
        layout?.let { plan ->
            SeatPlans.missingSeats(plan, booked).firstOrNull()?.let {
                throw IllegalArgumentException("Seat $it is booked but not in the file's seat layout.")
            }
        }
        return SeatBookingData(
            bookings, total, layout, hints.date, hints.serviceName, hints.busType, hints.departureTime,
            hints.vehicleNumber, hints.stops
        )
    }

    private fun stopHints(element: JsonElement): List<SeatFileStop>? {
        val list = element as? JsonArray ?: return null
        val stops = list.mapNotNull { item ->
            val fields = (item as? JsonObject)?.let(::normalized) ?: return@mapNotNull null
            val name = fields["name"]?.let { primitive(it, "stop name") }?.let(::clean)?.takeIf(String::isNotEmpty)
                ?: return@mapNotNull null
            val time = fields["time"]?.let { primitive(it, "stop time") }?.trim()?.takeIf { isTime(it) }
            SeatFileStop(name, time)
        }
        return stops.takeIf { it.size >= 2 }
    }

    /** Optional legacy seat inventory: a label list and/or a row-by-row layout. */
    private fun layout(seatList: JsonElement?, rows: JsonElement?): SeatLayout? {
        val labels = (seatList as? JsonArray)?.map { primitive(it, "seat")?.trim().orEmpty() }
        labels?.let {
            require(it.all(String::isNotEmpty) && it.distinct().size == it.size) { "Seat labels must be unique and nonblank." }
            require(it.size in 1..MAX_SEATS) { "The file must list between 1 and $MAX_SEATS seats." }
        }
        val grid = rows as? JsonArray ?: return labels?.let(SeatPlans::grid)?.also(SeatPlans::validate)
        val parsed = grid.map { row ->
            (row as? JsonArray ?: throw IllegalArgumentException("seatLayout must be a list of rows."))
                .map { cell -> primitive(cell, "seat")?.trim()?.takeIf(String::isNotEmpty) }
        }
        val columns = parsed.maxOfOrNull { it.size } ?: 0
        require(parsed.isNotEmpty() && columns in 1..SeatAvailability.MAX_LAYOUT_COLUMNS) {
            "The seat layout must have rows of at most ${SeatAvailability.MAX_LAYOUT_COLUMNS} places."
        }
        val layout = SeatPlans.withDetectedAisle(
            SeatLayout(columns, parsed.flatMap { row -> row + List(columns - row.size) { null } })
        )
        SeatPlans.validate(layout)
        require(labels == null || labels.toSet() == SeatPlans.seats(layout).toSet()) {
            "The seats list and seatLayout contain different seats."
        }
        return layout
    }

    private fun primitive(element: JsonElement, label: String): String? = when (element) {
        JsonNull -> null
        is JsonPrimitive -> element.content
        else -> throw IllegalArgumentException("$label must be text or a number.")
    }

    private fun normalized(value: JsonObject): Map<String, JsonElement> =
        value.entries.associate { normalizeKey(it.key) to it.value }

    private fun normalizeKey(name: String): String =
        name.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun aliases(vararg names: String): List<String> = names.map(::normalizeKey)

    private fun csvRows(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                quoted && char == '"' && text.getOrNull(index + 1) == '"' -> { field.append('"'); index++ }
                char == '"' && (quoted || field.isEmpty()) -> quoted = !quoted
                quoted -> field.append(char)
                char == delimiter -> { row += field.toString(); field.clear() }
                char == '\n' || char == '\r' -> {
                    if (char == '\r' && text.getOrNull(index + 1) == '\n') index++
                    row += field.toString(); field.clear()
                    rows += row; row = mutableListOf()
                }
                else -> field.append(char)
            }
            index++
        }
        require(!quoted) { "The CSV file has an unclosed quotation mark." }
        if (field.isNotEmpty() || row.isNotEmpty()) { row += field.toString(); rows += row }
        return rows
    }

    /** Maps each booking stop name to the route stop with the same name, when there is one. */
    fun autoStopMapping(data: SeatBookingData, visits: List<SeatVisit>): Map<String, String> {
        val byKey = visits.associateBy({ key(it.name) }, { it.name })
        return data.bookingStopNames.mapNotNull { name -> byKey[key(name)]?.let { key(name) to it } }.toMap()
    }

    /** Automatic mapping overridden by the conductor's choices. Overrides naming unknown route stops are ignored. */
    fun stopMapping(data: SeatBookingData, visits: List<SeatVisit>, overrides: Map<String, String>): Map<String, String> {
        val routeNames = visits.associateBy({ key(it.name) }, { it.name })
        val automatic = autoStopMapping(data, visits)
        return data.bookingStopNames.mapNotNull { name ->
            val fileKey = key(name)
            val chosen = overrides[fileKey]?.let { routeNames[key(it)] } ?: automatic[fileKey]
            chosen?.let { fileKey to it }
        }.toMap()
    }

    fun unmappedStops(data: SeatBookingData, mapping: Map<String, String>): List<String> =
        data.bookingStopNames.filter { key(it) !in mapping }

    /** Booking references whose stops do not fit the route order under [mapping]. */
    fun misfits(data: SeatBookingData, visits: List<SeatVisit>, mapping: Map<String, String>): List<SeatFileBooking> {
        val keys = visits.map { key(it.name) }
        return data.bookings.filter { booking ->
            val from = booking.boardingStop?.let { mapping[key(it)] ?: return@filter false }
            val to = booking.alightingStop?.let { mapping[key(it)] ?: return@filter false }
            segment(keys, from?.let(::key), to?.let(::key)) == null
        }
    }

    /** Builds a journey on [visits] with the conductor's stop [mapping] and seat [layout]. */
    fun buildJourney(
        data: SeatBookingData,
        visits: List<SeatVisit>,
        mapping: Map<String, String>,
        layout: SeatLayout
    ): SeatJourney {
        SeatPlans.validate(layout)
        val unmapped = unmappedStops(data, mapping)
        require(unmapped.isEmpty()) { "Match these booking stops to the route: ${unmapped.joinToString()}." }
        SeatPlans.missingSeats(layout, data.bookedSeats).takeIf { it.isNotEmpty() }?.let {
            throw IllegalArgumentException("The seat plan has no seat ${it.joinToString()}. Edit the plan or choose another.")
        }
        val keys = visits.map { key(it.name) }
        val assignments = data.bookings.map { booking ->
            val from = booking.boardingStop?.let { key(mapping.getValue(key(it))) }
            val to = booking.alightingStop?.let { key(mapping.getValue(key(it))) }
            val (start, end) = segment(keys, from, to) ?: throw IllegalArgumentException(
                "Booking ${booking.bookingReference} (seat ${booking.seat}) does not fit this route: " +
                    "${booking.boardingStop ?: "start"} must come before ${booking.alightingStop ?: "the end"}."
            )
            SeatAssignment(
                booking.bookingReference, booking.seat, start, end, SeatAssignmentKind.BOOKING,
                SeatAssignmentStatus.PENDING, passengerName = booking.passengerName,
                passengerPhone = booking.passengerPhone
            )
        }
        assignments.groupBy { it.seat }.forEach { (seat, list) ->
            list.sortedBy { it.boardingVisit }.zipWithNext().firstOrNull { (a, b) -> b.boardingVisit < a.alightingVisit }
                ?.let { (a, b) ->
                    throw IllegalArgumentException(
                        "Seat $seat is booked twice for overlapping stops (${a.id} and ${b.id})."
                    )
                }
        }
        return SeatJourney(visits, SeatPlans.seats(layout), assignments, 0, layout = layout)
            .also(SeatAvailability::validate)
    }

    /**
     * Boards at the first visit of [from] (or the start) that has a later visit of [to]
     * (or the end), and gets off at the first such visit.
     */
    private fun segment(keys: List<String>, from: String?, to: String?): Pair<Int, Int>? {
        val starts = if (from == null) listOf(0) else keys.indices.filter { keys[it] == from }
        for (start in starts) {
            val end = if (to == null) keys.lastIndex.takeIf { it > start }
            else (start + 1 until keys.size).firstOrNull { keys[it] == to }
            if (end != null) return start to end
        }
        return null
    }

    /**
     * Ranks timetable services for the file. Services whose stops fit every booking come
     * first. [query] filters by service or stop name; without one, services sharing no
     * booking stop or name are omitted unless the bookings name no stops.
     */
    fun rankServices(data: SeatBookingData, routes: List<SeatServiceRoute>, query: String = ""): List<SeatServiceMatch> {
        val search = key(query)
        val fileStops = data.bookingStopNames.map(::key).toSet()
        val reference = data.departureTime ?: data.stops?.firstOrNull()?.time
        return routes.mapNotNull { route ->
            val visits = try {
                routeVisits(route.rows)
            } catch (e: IllegalArgumentException) {
                return@mapNotNull null
            }
            val keys = visits.map { key(it.name) }
            if (search.isNotEmpty() && !key(route.name).contains(search) && keys.none { it.contains(search) }) {
                return@mapNotNull null
            }
            val matched = fileStops.count { it in keys }
            val identity = visits.associateBy({ key(it.name) }, { it.name })
            val fits = matched == fileStops.size && misfits(data, visits, identity.filterKeys { it in fileStops }).isEmpty()
            val nameScore = nameScore(data.serviceName, route.name)
            if (search.isEmpty() && fileStops.isNotEmpty() && matched == 0 && nameScore == 0) return@mapNotNull null
            val firstBoarding = data.bookings.mapNotNull { it.boardingStop?.let(::key) }
                .mapNotNull { name -> keys.indexOf(name).takeIf { it >= 0 } }.minOrNull() ?: 0
            val time = visits[firstBoarding].departureTime?.takeIf(::isTime)
            SeatServiceMatch(
                route.serviceId, route.name, route.type, visits, fits, matched, nameScore,
                data.busType != null && key(data.busType) == key(route.type), time,
                if (reference != null && time != null) clockDifference(reference, time) else null
            )
        }.sortedWith(
            compareByDescending<SeatServiceMatch> { it.fitsBookings }
                .thenByDescending { it.matchedStops }
                .thenByDescending { it.nameScore }
                .thenByDescending { it.typeMatches }
                .thenBy(nullsLast()) { it.timeDifference }
                .thenBy { it.serviceName }
                .thenBy { it.serviceId }
        )
    }

    /** Suggested stops for a new local service: listed trip stops, otherwise an order consistent with bookings. */
    fun suggestedStops(data: SeatBookingData): List<SeatFileStop> {
        data.stops?.let { return it }
        val names = data.stopNames
        val index = names.withIndex().associate { key(it.value) to it.index }
        val edges = data.bookings.mapNotNull { booking ->
            val from = booking.boardingStop?.let { index.getValue(key(it)) } ?: return@mapNotNull null
            val to = booking.alightingStop?.let { index.getValue(key(it)) } ?: return@mapNotNull null
            from to to
        }.distinct()
        val incoming = IntArray(names.size)
        edges.forEach { incoming[it.second]++ }
        val ordered = mutableListOf<Int>()
        val remaining = names.indices.toMutableSet()
        while (remaining.isNotEmpty()) {
            val next = remaining.filter { incoming[it] == 0 }.minOrNull() ?: break
            remaining -= next
            ordered += next
            edges.filter { it.first == next }.forEach { incoming[it.second]-- }
        }
        ordered += remaining.sorted()
        return ordered.map { SeatFileStop(names[it]) }
    }

    /** Visits for a local service; consecutive stops with the same name are not allowed. */
    fun localVisits(service: SeatLocalService): List<SeatVisit> {
        SeatLocalServices.validate(service)
        return service.stops.mapIndexed { index, stop ->
            SeatVisit(listOf(index + 1), -(index + 1), stop.name, emptyList(), stop.time, stop.time)
        }
    }

    internal fun routeVisits(rows: List<SeatRouteRow>): List<SeatVisit> {
        require(rows.size >= 2 && rows.all { it.name.isNotBlank() }) { "The service has no usable route." }
        require(rows.map { it.routeStopId }.distinct().size == rows.size &&
            rows.zipWithNext().all { (first, next) -> first.stopOrder < next.stopOrder }
        ) { "Route stop IDs and stop orders must be unique and ordered." }
        val visits = mutableListOf<SeatVisit>()
        for (row in rows) {
            val previous = visits.lastOrNull()
            if (previous != null && previous.stopId == row.stopId) {
                visits[visits.lastIndex] = previous.copy(
                    stopOrders = previous.stopOrders + row.stopOrder,
                    routeStopIds = previous.routeStopIds + row.routeStopId,
                    departureTime = row.scheduledTime
                )
            } else {
                visits += SeatVisit(
                    listOf(row.stopOrder), row.stopId, row.name, listOf(row.routeStopId),
                    row.scheduledTime, row.scheduledTime
                )
            }
        }
        require(visits.size >= 2) { "The service needs at least two distinct route visits." }
        return visits
    }

    private fun nameScore(fileName: String?, serviceName: String): Int {
        val wanted = fileName?.let(::key)?.takeIf { it.isNotEmpty() } ?: return 0
        val actual = key(serviceName)
        return when {
            wanted == actual -> 2
            actual.contains(wanted) || wanted.contains(actual) -> 1
            else -> 0
        }
    }

    private fun clockDifference(first: String, second: String): Int {
        fun minutes(time: String) = time.substring(0, 2).toInt() * 60 + time.substring(3, 5).toInt()
        val difference = kotlin.math.abs(minutes(first) - minutes(second))
        return minOf(difference, 1440 - difference)
    }

    fun clean(text: String): String = text.trim().replace(whitespace, " ")

    fun validDate(date: String): Boolean {
        if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(date)) return false
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val position = ParsePosition(0)
        return format.parse(date, position) != null && position.index == date.length
    }
}
