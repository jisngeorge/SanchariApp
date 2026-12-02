package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.BusStandEventKind
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class BusStandScheduleTest {
    private val service = BusService("bus", "Example", "Ordinary", true, 0, "--:--", "--:--")
    private fun row(id: Int, stop: Int, time: String?, name: String = "Stop $stop") =
        BusStandSchedule.Row(id, stop, name, time)

    @Test
    fun haltUsesFirstArrivalLastDepartureAndCorrectDirection() {
        val result = BusStandSchedule.events(service, listOf(
            row(1, 1, "09:00"), row(2, 2, "09:30"), row(3, 2, "09:35"), row(4, 3, "10:00")
        ), 2)
        assertEquals(0, result.excludedTimes)
        assertEquals(listOf(570, 575), result.items.map { it.minute })
        assertEquals(listOf(BusStandEventKind.ARRIVAL, BusStandEventKind.DEPARTURE), result.items.map { it.kind })
        assertEquals(listOf("Stop 3", "Stop 3"), result.items.map { it.endpointPlace })
        assertTrue(result.items.all { it.arrivalRowId == 2 && it.departureRowId == 3 })
    }

    @Test
    fun intermediateSingleRowCreatesBothButTerminalsOnlyTheirValidMovement() {
        val rows = listOf(row(1, 1, "09:00"), row(2, 2, "09:30"), row(3, 3, "10:00"))
        assertEquals(listOf(BusStandEventKind.DEPARTURE), BusStandSchedule.events(service, rows, 1).items.map { it.kind })
        assertEquals(2, BusStandSchedule.events(service, rows, 2).items.size)
        assertEquals(listOf(BusStandEventKind.ARRIVAL), BusStandSchedule.events(service, rows, 3).items.map { it.kind })
        assertTrue(BusStandSchedule.events(service, listOf(row(1, 1, "09:00"), row(2, 1, "10:00")), 1).items.isEmpty())
    }

    @Test
    fun equalTimeReturnVisitsStaySeparateAndSameNameIdsNeverMerge() {
        val events = BusStandSchedule.events(service, listOf(
            row(0, 0, "09:00"),
            row(1, 2, "09:30", "Stand"), row(2, 9, "09:30", "Stand"),
            row(3, 2, "09:30", "Stand"), row(4, 1, "10:00")
        ), 2).items
        assertEquals(4, events.size)
        assertEquals(4, events.map { it.identity }.toSet().size)
        assertEquals(listOf(1, 1, 3, 3), events.map { it.arrivalRowId })
        assertTrue(events.all { it.endpointPlace == "Stop 1" })
    }

    @Test
    fun towardsStopsAtFirstNonConsecutiveReturnNotNextStopOrFinalTerminus() {
        fun destinations(names: List<String>): List<String> {
            val rows = names.mapIndexed { index, name ->
                row(index, if (name == "A") 1 else name.first().code, "09:30", name)
            }
            return BusStandSchedule.events(service, rows, 1).items
                .filter { it.kind == BusStandEventKind.DEPARTURE }.map { it.endpointPlace }
        }
        assertEquals(listOf("M"), destinations(listOf("A", "K", "L", "M", "M", "L", "K")))
        assertEquals(listOf("F"), destinations(listOf("C", "A", "D", "F", "F", "D", "C")))
        assertEquals(listOf("D"), destinations(listOf("A", "B", "C", "C", "D")))
        assertEquals(listOf("Origin"), destinations(listOf("Origin", "A", "B", "Origin")))
        assertEquals(listOf("D", "K"), destinations(listOf("A", "B", "C", "D", "D", "C", "B", "A", "K", "A")))
    }

    @Test
    fun repeatedLegsResetHistoryIndependentlyInBothDirections() {
        val names = listOf("A", "B", "C", "C", "B", "A", "A", "D", "E", "E", "D", "A", "A", "B", "C", "C", "B", "A")
        val rows = names.mapIndexed { index, name -> row(index + 1, name.first().code, "09:30", name) }
        val events = BusStandSchedule.events(service, rows, 'A'.code).items
        val departures = events.filter { it.kind == BusStandEventKind.DEPARTURE }
        val arrivals = events.filter { it.kind == BusStandEventKind.ARRIVAL }
        assertEquals(listOf("C", "E", "C"), departures.map { it.endpointPlace })
        assertEquals(listOf(1, 7, 13), departures.map { it.departureRowId })
        assertEquals(listOf("E", "C", "A"), arrivals.map { it.endpointPlace })
        assertEquals(listOf(6, 12, 18), arrivals.map { it.arrivalRowId })
    }

    @Test
    fun terminatingArrivalShowsTheStandItselfAsDestination() {
        val arrival = BusStandSchedule.events(service, listOf(
            row(1, 1, "09:00"), row(2, 2, "09:30")
        ), 2).items.single()
        assertEquals(BusStandEventKind.ARRIVAL, arrival.kind)
        assertEquals("Stop 2", arrival.endpointPlace)
        assertEquals(570, arrival.minute)
    }

    @Test
    fun invalidEventDoesNotEraseIndependentlyValidOppositeTime() {
        listOf(null, "", "--:--", "9:30", "24:00", "12:60", " 09:30").forEach { invalid ->
            val result = BusStandSchedule.events(service, listOf(
                row(1, 1, "09:00"), row(2, 2, invalid), row(3, 2, "09:35"), row(4, 3, "10:00")
            ), 2)
            assertEquals(1, result.excludedTimes)
            assertEquals(BusStandEventKind.DEPARTURE, result.items.single().kind)
        }
    }

    @Test
    fun nonRunningAndOtherPhysicalStopsAreExcluded() {
        val rows = listOf(row(1, 1, "09:00"), row(2, 2, "09:30"), row(3, 3, "10:00"))
        assertTrue(BusStandSchedule.events(service.copy(isRunning = false), rows, 2).items.isEmpty())
        assertTrue(BusStandSchedule.events(service, rows, 4).items.isEmpty())
    }

    private fun departure(minute: Int, name: String = "Example", id: String = name) =
        BusStandSchedule.events(service.copy(name = name, serviceId = id),
            listOf(row(1, 2, String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)),
                row(2, 3, "10:00")), 2).items.single()

    @Test
    fun windowsAreInclusiveNowDoesNotDuplicateAndPassedMinuteExpires() {
        val events = listOf(departure(600), departure(601), departure(605), departure(606), departure(599))
        val board = BusStandSchedule.board(events, 600, 5, 30)
        assertEquals(listOf(0), board.departingNow.map { it.minutesAway })
        assertEquals(listOf(1, 5), board.departingSoon.map { it.minutesAway })
        assertTrue(BusStandSchedule.board(listOf(events.first()), 601, 5, 30).departingNow.isEmpty())
        assertTrue(BusStandSchedule.board(listOf(events.first()), 601, 5, 30).departingSoon.isEmpty())
    }

    @Test
    fun arrivalsIncludeCurrentMinuteAndThirtiethButNotThirtyFirst() {
        val events = listOf(600, 630, 631).map {
            departure(it).copy(kind = BusStandEventKind.ARRIVAL)
        }
        assertEquals(listOf(0, 30), BusStandSchedule.board(events, 600, 5, 30).arrivingSoon.map { it.minutesAway })
    }

    @Test
    fun midnightWrapsAndTomorrowLabelChangesAtMidnight() {
        val events = listOf(departure(0), departure(3), departure(1439))
        val before = BusStandSchedule.board(events, 1438, 5, 30)
        assertEquals(listOf(1, 2, 5), before.departingSoon.map { it.minutesAway })
        assertEquals(listOf(false, true, true), before.departingSoon.map { it.tomorrow })
        assertFalse(BusStandSchedule.board(events, 0, 5, 30).departingNow.single().tomorrow)
    }

    @Test
    fun maximumWindowShowsEachEventOnceWithDeterministicTies() {
        val a = departure(601, "Alpha", "2")
        val b = departure(601, "Alpha", "1")
        val c = departure(601, "Beta", "0")
        val board = BusStandSchedule.board(listOf(c, a, b, departure(599), departure(660), departure(661)),
            600, 60, 1)
        assertEquals(listOf("1", "2", "0", "Example"), board.departingSoon.map { it.event.service.serviceId })
        assertEquals(listOf(1, 1, 1, 60), board.departingSoon.map { it.minutesAway })
        assertEquals(4, board.departingSoon.map { it.event.identity }.toSet().size)
        assertEquals(1, BusStandSchedule.board(listOf(a), 600, 1, 1).departingSoon.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroWindow() {
        BusStandSchedule.board(emptyList(), 0, 0, 30)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsWindowOverSixtyMinutes() {
        BusStandSchedule.board(emptyList(), 0, 5, 61)
    }
}
