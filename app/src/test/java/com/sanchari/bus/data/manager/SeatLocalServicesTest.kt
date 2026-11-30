package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatLocalStop
import org.junit.Assert.*
import org.junit.Test

class SeatLocalServicesTest {
    private val stops = listOf(SeatLocalStop(" Aluva ", "05:45"), SeatLocalStop("Kakkanad", " "), SeatLocalStop("Aluva"))

    @Test
    fun cleanedTrimsAndAllowsLaterRepeats() {
        val service = SeatLocalServices.cleaned("id", "  Loop  bus ", " Ordinary ", stops)
        assertEquals("Loop bus", service.name)
        assertEquals("Ordinary", service.busType)
        assertEquals("Aluva", service.stops[0].name)
        assertNull(service.stops[1].time)
        assertEquals(3, SeatImport.localVisits(service).size)
    }

    @Test
    fun rejectsInvalidServices() {
        assertThrows(IllegalArgumentException::class.java) { SeatLocalServices.cleaned("id", " ", "", stops) }
        assertThrows(IllegalArgumentException::class.java) {
            SeatLocalServices.cleaned("id", "S", "", listOf(SeatLocalStop("A")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SeatLocalServices.cleaned("id", "S", "", listOf(SeatLocalStop("A"), SeatLocalStop(" a ")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SeatLocalServices.cleaned("id", "S", "", listOf(SeatLocalStop("A", "25:00"), SeatLocalStop("B")))
        }
    }

    @Test
    fun exportRoundTripsWithoutIdentifiers() {
        val service = SeatLocalServices.cleaned("secret-id", "Loop", "Ordinary", stops)
        val text = SeatLocalServices.export(service)
        assertFalse(text.contains("secret-id"))
        assertTrue(text.contains(SeatLocalServices.FORMAT))
        val imported = SeatLocalServices.parse(text.toByteArray())
        assertNotEquals(service.id, imported.id)
        assertEquals(service.copy(id = imported.id), imported)
    }

    @Test
    fun rejectsOtherFiles() {
        listOf("""{"bookings":[]}""", "not json", """{"format":"sanchari-seat-local-service","formatVersion":2,
            "name":"S","stops":[{"name":"A"},{"name":"B"}]}""").forEach { text ->
            assertThrows(text, IllegalArgumentException::class.java) { SeatLocalServices.parse(text.toByteArray()) }
        }
    }

    @Test
    fun fileNameIsSafe() {
        val service = SeatLocalServices.cleaned("id", "Aluva / Kakkanad: 2", "", stops)
        assertEquals("Aluva-Kakkanad-2.json", SeatLocalServices.fileName(service))
    }
}
