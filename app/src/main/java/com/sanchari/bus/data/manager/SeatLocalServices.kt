package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatLocalStop
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Rules and file format for Seat Management local services. Export files contain
 * only the route (name, type, stops and times), never passenger data or app IDs.
 */
object SeatLocalServices {
    const val FORMAT = "sanchari-seat-local-service"
    const val MAX_STOPS = 100
    const val MAX_NAME_LENGTH = 80
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; prettyPrintIndent = "  "; encodeDefaults = true }

    @Serializable
    private data class ExportFile(
        val format: String = FORMAT,
        val formatVersion: Int = 1,
        val name: String,
        val busType: String = "",
        val stops: List<SeatLocalStop>
    )

    fun validate(service: SeatLocalService) {
        require(service.name.isNotBlank() && service.name.length <= MAX_NAME_LENGTH) {
            "Enter a service name of up to $MAX_NAME_LENGTH characters."
        }
        require(service.stops.size in 2..MAX_STOPS) { "A service needs 2 to $MAX_STOPS stops." }
        service.stops.forEachIndexed { index, stop ->
            require(stop.name.isNotBlank() && stop.name.length <= MAX_NAME_LENGTH) { "Stop ${index + 1} needs a name." }
            require(stop.time == null || SeatImport.isTime(stop.time)) {
                "The time at ${stop.name} must use the 24-hour HH:mm format."
            }
        }
        service.stops.zipWithNext().firstOrNull { (a, b) -> SeatImport.key(a.name) == SeatImport.key(b.name) }?.let {
            throw IllegalArgumentException("${it.first.name} is listed twice in a row.")
        }
    }

    /** Trims names and blank times, then validates. */
    fun cleaned(id: String, name: String, busType: String, stops: List<SeatLocalStop>): SeatLocalService =
        SeatLocalService(
            id, SeatImport.clean(name), SeatImport.clean(busType),
            stops.map { SeatLocalStop(SeatImport.clean(it.name), it.time?.trim()?.takeIf(String::isNotEmpty)) }
        ).also(::validate)

    fun export(service: SeatLocalService): String =
        json.encodeToString(ExportFile.serializer(), ExportFile(name = service.name, busType = service.busType, stops = service.stops))

    /** Reads an exported service as a new local service with a fresh ID. */
    fun parse(bytes: ByteArray): SeatLocalService {
        require(bytes.size <= SeatImport.MAX_BYTES) { "The file exceeds the 2 MB limit." }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("The file must be valid UTF-8.", e)
        }
        val file = try {
            json.decodeFromString(ExportFile.serializer(), text)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("This is not a Seat Management service file.", e)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("This is not a Seat Management service file.", e)
        }
        require(file.format == FORMAT) { "This is not a Seat Management service file." }
        require(file.formatVersion == 1) { "Unsupported service file version." }
        return cleaned(UUID.randomUUID().toString(), file.name, file.busType, file.stops)
    }

    /** A file name such as `Aluva-Thrippunithura.json`, without characters that file pickers reject. */
    fun fileName(service: SeatLocalService): String =
        service.name.replace(Regex("""[^\p{L}\p{N}]+"""), "-").trim('-').take(60).ifEmpty { "service" } + ".json"
}
