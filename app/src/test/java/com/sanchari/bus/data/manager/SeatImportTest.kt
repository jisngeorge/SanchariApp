package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatLocalStop
import org.junit.Assert.*
import org.junit.Test

class SeatImportTest {
    private val loop = SeatServiceRoute(
        "LOOP", "Example Loop", "Ordinary", listOf(
            SeatRouteRow(1, 1, 10, "A", "08:00"),
            SeatRouteRow(2, 2, 20, "B", "08:10"),
            SeatRouteRow(3, 2, 30, "B", "08:15"),
            SeatRouteRow(4, 3, 40, "C", "08:20"),
            SeatRouteRow(5, 1, 50, "A", "08:30")
        )
    )
    private val express = SeatServiceRoute(
        "EXP", "Example Express", "Fast Passenger", listOf(
            SeatRouteRow(11, 1, 1, "A", "09:00"),
            SeatRouteRow(12, 3, 2, "C", "09:20")
        )
    )

    private fun parse(text: String) = SeatImport.parse(text.toByteArray(Charsets.UTF_8))

    private fun local(vararg names: String) =
        SeatImport.localVisits(SeatLocalService("L", "Local", "", names.map { SeatLocalStop(it) }))

    private fun booking(seat: String, from: String? = null, to: String? = null) = buildString {
        append("""{"seat":"$seat"""")
        from?.let { append(""","boardingStop":"$it"""") }
        to?.let { append(""","alightingStop":"$it"""") }
        append("}")
    }

    private fun docsFile(name: String) = listOf("../docs/$name", "docs/$name")
        .map { java.io.File(it) }.first { it.exists() }

    @Test
    fun documentedSampleCreatesFortySeatOvernightJourney() {
        val data = SeatImport.parse(docsFile("sample-seat-journey.json").readBytes())
        assertEquals(40, data.statedSeats)
        assertEquals(SeatPlans.default40(), data.layout)
        assertEquals("KSRTC TVM Sulthan Bathery 1", data.serviceName)
        assertEquals(10, data.bookings.size)
        val visits = local("Thiruvananthapuram", "Kottarakkara", "Kottayam", "Muvattupuzha", "Thrissur",
            "Perinthalmanna", "Thamarassery", "Kalpetta", "Sulthan Bathery")
        val mapping = SeatImport.autoStopMapping(data, visits)
        assertTrue(SeatImport.unmappedStops(data, mapping).isEmpty())
        val journey = SeatImport.buildJourney(data, visits, mapping, SeatPlans.default40())
        assertEquals(40, journey.seats.size)
        val wholeTrip = journey.assignments.single { it.seat == "12" }
        assertEquals(0, wholeTrip.boardingVisit)
        assertEquals(8, wholeTrip.alightingVisit)
    }

    @Test
    fun documentedLocalServiceSampleImports() {
        val service = SeatLocalServices.parse(docsFile("sample-seat-local-service.json").readBytes())
        assertEquals(5, service.stops.size)
        assertEquals("05:45", service.stops.first().time)
    }

    @Test
    fun parsesPassengerOnlyJsonWithAliasesAndGeneratedReferences() {
        val data = parse(
            """{"passengers":[{"seatNo":" 3 ","name":" Asha ","mobile":"999","from":" a ","to":"B","fare":12},
               {"seat":"4"}]}"""
        )
        assertNull(data.statedSeats)
        assertEquals(listOf("3", "4"), data.bookedSeats)
        val first = data.bookings[0]
        assertEquals("Asha", first.passengerName)
        assertEquals("999", first.passengerPhone)
        assertEquals("a", first.boardingStop)
        assertEquals("B1", first.bookingReference)
        assertEquals("B2", data.bookings[1].bookingReference)
        assertNull(data.bookings[1].boardingStop)
    }

    @Test
    fun parsesBareArrayAndCsv() {
        assertEquals(2, parse("""[${booking("1", "A", "B")},${booking("2")}]""").bookings.size)
        val csv = parse("Seat;Passenger Name;Phone;Boarding Stop;Alighting Stop\n1;\"Doe; J\";123;A;C\n2;;;;\n")
        assertEquals("Doe; J", csv.bookings[0].passengerName)
        assertEquals("C", csv.bookings[0].alightingStop)
        assertNull(csv.bookings[1].boardingStop)
    }

    @Test
    fun totalSeatsIsValidated() {
        assertEquals(40, parse("""{"totalSeats":40,"bookings":[${booking("1")}]}""").statedSeats)
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"totalSeats":1,"bookings":[${booking("1")},${booking("2")}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"totalSeats":0,"bookings":[${booking("1")}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"totalSeats":"many","bookings":[]}""") }
    }

    @Test
    fun rejectsInvalidFiles() {
        listOf(
            "", "{", """{"bookings":[]}""", """{"bookings":[{"name":"No seat"}]}""",
            """{"bookings":[${booking("1", "A", " a ")}]}""",
            """[{"seat":"1","reference":"R"},{"seat":"2","reference":"R"}]""",
            """{"bookings":[{"seat":"123456789"}]}""",
            "name,phone\nA,1\n"
        ).forEach { text ->
            assertThrows(text, IllegalArgumentException::class.java) { parse(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { SeatImport.parse(byteArrayOf(0xC3.toByte(), 0x28)) }
    }

    @Test
    fun stopsMapByNameAndOverridesReplaceThem() {
        val data = parse("""[${booking("1", "a", "Kalur")}]""")
        val visits = local("A", "B", "Kaloor")
        val auto = SeatImport.autoStopMapping(data, visits)
        assertEquals(mapOf("a" to "A"), auto)
        assertEquals(listOf("Kalur"), SeatImport.unmappedStops(data, auto))
        val mapping = SeatImport.stopMapping(data, visits, mapOf(SeatImport.key("Kalur") to "kaloor", "a" to "Missing"))
        assertEquals("Kaloor", mapping["kalur"])
        assertEquals("A", mapping["a"])
        assertThrows(IllegalArgumentException::class.java) {
            SeatImport.buildJourney(data, visits, auto, SeatPlans.default40())
        }
        val journey = SeatImport.buildJourney(data, visits, mapping, SeatPlans.default40())
        assertEquals(2, journey.assignments.single().alightingVisit)
        assertEquals(SeatAssignmentKind.BOOKING, journey.assignments.single().kind)
    }

    @Test
    fun misfitsAndOverlapsAreReported() {
        val reverse = parse("""[${booking("1", "C", "A")}]""")
        val visits = local("A", "B", "C")
        val mapping = SeatImport.autoStopMapping(reverse, visits)
        assertEquals(1, SeatImport.misfits(reverse, visits, mapping).size)
        assertThrows(IllegalArgumentException::class.java) {
            SeatImport.buildJourney(reverse, visits, mapping, SeatPlans.default40())
        }
        val overlap = parse("""[${booking("1", "A", "C")},${booking("1", "B", "C")}]""")
        assertThrows(IllegalArgumentException::class.java) {
            SeatImport.buildJourney(overlap, visits, SeatImport.autoStopMapping(overlap, visits), SeatPlans.default40())
        }
        val sequential = parse("""[${booking("1", "A", "B")},${booking("1", "B", "C")}]""")
        assertEquals(2, SeatImport.buildJourney(sequential, visits,
            SeatImport.autoStopMapping(sequential, visits), SeatPlans.default40()).assignments.size)
    }

    @Test
    fun bookedSeatsMustExistInThePlan() {
        val data = parse("""[${booking("A1")}]""")
        val visits = local("A", "B")
        assertThrows(IllegalArgumentException::class.java) {
            SeatImport.buildJourney(data, visits, emptyMap(), SeatPlans.default40())
        }
        val plan = SeatPlans.suggested(40, required = data.bookedSeats)
        assertEquals(40, SeatPlans.seatCount(plan))
        assertEquals(1, SeatImport.buildJourney(data, visits, emptyMap(), plan).assignments.size)
    }

    @Test
    fun repeatedStopsOnLoopUseFirstFittingVisit() {
        val data = parse("""[${booking("1", "C", "A")},${booking("2", "A", "B")}]""")
        val visits = SeatImport.routeVisits(loop.rows)
        assertEquals(4, visits.size)
        val journey = SeatImport.buildJourney(data, visits, SeatImport.autoStopMapping(data, visits), SeatPlans.default40())
        val loopBack = journey.assignments.single { it.seat == "1" }
        assertEquals(2 to 3, loopBack.boardingVisit to loopBack.alightingVisit)
        val outbound = journey.assignments.single { it.seat == "2" }
        assertEquals(0 to 1, outbound.boardingVisit to outbound.alightingVisit)
    }

    @Test
    fun rankServicesPrefersFittingRoutesAndFiltersByQuery() {
        val data = parse("""[${booking("1", "A", "B")}]""")
        val ranked = SeatImport.rankServices(data, listOf(express, loop))
        assertEquals("LOOP", ranked.first().serviceId)
        assertTrue(ranked.first().fitsBookings)
        assertFalse(ranked.single { it.serviceId == "EXP" }.fitsBookings)
        assertEquals(listOf("EXP"), SeatImport.rankServices(data, listOf(express, loop), "express").map { it.serviceId })
        val noStops = parse("""[${booking("1")}]""")
        assertEquals(2, SeatImport.rankServices(noStops, listOf(express, loop)).size)
        val unrelated = parse("""[${booking("1", "X", "Y")}]""")
        assertTrue(SeatImport.rankServices(unrelated, listOf(express, loop)).isEmpty())
    }

    @Test
    fun suggestedStopsFollowBookingOrder() {
        val data = parse("""[${booking("1", "B", "C")},${booking("2", "A", "B")}]""")
        assertEquals(listOf("A", "B", "C"), SeatImport.suggestedStops(data).map { it.name })
    }

    @Test
    fun validDateRejectsImpossibleDates() {
        assertTrue(SeatImport.validDate("2026-02-28"))
        assertFalse(SeatImport.validDate("2026-02-30"))
        assertFalse(SeatImport.validDate("15-01-2026"))
    }
}
