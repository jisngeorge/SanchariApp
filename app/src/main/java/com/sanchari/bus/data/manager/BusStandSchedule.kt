package com.sanchari.bus.data.manager

import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.BusStandEvent
import com.sanchari.bus.data.model.BusStandEventKind
import com.sanchari.bus.data.model.RouteSearchStatistics

object BusStandSchedule {
    const val MIN_WINDOW = 1
    const val MAX_WINDOW = 1439

    data class Row(val id: Int, val stopId: Int, val name: String, val time: String?)
    data class Events(val items: List<BusStandEvent>, val excludedTimes: Int)
    data class Upcoming(val event: BusStandEvent, val minutesAway: Int, val tomorrow: Boolean)
    data class Board(
        val departingNow: List<Upcoming>,
        val departingSoon: List<Upcoming>,
        val arrivingSoon: List<Upcoming>
    )

    private data class Visit(val first: Row, var last: Row)

    fun events(service: BusService, rows: List<Row>, stopId: Int): Events {
        if (!service.isRunning) return Events(emptyList(), 0)
        val visits = mutableListOf<Visit>()
        rows.forEach { row ->
            val previous = visits.lastOrNull()
            if (previous?.first?.stopId == row.stopId) previous.last = row
            else visits.add(Visit(row, row))
        }
        val places = mutableListOf<String>()
        val placeIndices = IntArray(visits.size)
        visits.forEachIndexed { index, visit ->
            if (places.lastOrNull() != visit.first.name) places.add(visit.first.name)
            placeIndices[index] = places.lastIndex
        }
        val origins = WildcardLegEndpoints.find(places, incoming = true)
        val destinations = WildcardLegEndpoints.find(places, incoming = false)
        val events = mutableListOf<BusStandEvent>()
        var excluded = 0
        visits.forEachIndexed { index, visit ->
            if (visit.first.stopId != stopId) return@forEachIndexed
            fun add(kind: BusStandEventKind, time: String?, endpoint: String) {
                val minute = time?.let(RouteSearchStatistics::parseMinutes)
                if (minute == null) {
                    excluded++
                } else {
                    events.add(BusStandEvent(service, stopId, visit.first.id, visit.last.id, kind, minute, endpoint))
                }
            }
            val placeIndex = placeIndices[index]
            val destination = places[destinations[placeIndex]]
            if (origins[placeIndex] != placeIndex) {
                add(BusStandEventKind.ARRIVAL, visit.first.time, destination)
            }
            if (destinations[placeIndex] != placeIndex) {
                add(BusStandEventKind.DEPARTURE, visit.last.time, destination)
            }
        }
        return Events(events, excluded)
    }

    fun board(events: List<BusStandEvent>, currentMinute: Int, departureWindow: Int, arrivalWindow: Int): Board {
        require(currentMinute in 0..1439)
        require(departureWindow in MIN_WINDOW..MAX_WINDOW && arrivalWindow in MIN_WINDOW..MAX_WINDOW)
        val now = mutableListOf<Upcoming>()
        val departures = mutableListOf<Upcoming>()
        val arrivals = mutableListOf<Upcoming>()
        events.forEach { event ->
            val delta = (event.minute - currentMinute + 1440) % 1440
            val upcoming = Upcoming(event, delta, event.minute < currentMinute)
            when (event.kind) {
                BusStandEventKind.DEPARTURE -> when (delta) {
                    0 -> now.add(upcoming)
                    in 1..departureWindow -> departures.add(upcoming)
                }
                BusStandEventKind.ARRIVAL -> if (delta <= arrivalWindow) arrivals.add(upcoming)
            }
        }
        val order = compareBy<Upcoming> { it.minutesAway }
            .thenBy { it.event.service.name }
            .thenBy { it.event.service.serviceId }
            .thenBy { it.event.arrivalRowId }
            .thenBy { it.event.departureRowId }
        return Board(now.sortedWith(order), departures.sortedWith(order), arrivals.sortedWith(order))
    }
}
