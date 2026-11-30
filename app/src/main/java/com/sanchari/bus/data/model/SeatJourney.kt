package com.sanchari.bus.data.model

import kotlinx.serialization.Serializable

@Serializable
data class SeatVisit(
    val stopOrders: List<Int>,
    val stopId: Int,
    val name: String,
    val routeStopIds: List<Int> = emptyList(),
    val arrivalTime: String? = null,
    val departureTime: String? = null
)

@Serializable
enum class SeatAssignmentKind { BOOKING, WALK_ON }

@Serializable
enum class SeatAssignmentStatus { PENDING, BOARDED, ALIGHTED, NO_SHOW, CANCELLED }

@Serializable
data class SeatAssignment(
    val id: String,
    val seat: String,
    val boardingVisit: Int,
    val alightingVisit: Int,
    val kind: SeatAssignmentKind,
    val status: SeatAssignmentStatus,
    val actualAlightingVisit: Int? = null,
    val passengerName: String? = null,
    val passengerPhone: String? = null,
    val statusVisit: Int? = null
)

/**
 * Row-major seat plan; null cells are aisles or gaps. When [aisleColumn] is set,
 * that column is the walkway and never holds a seat.
 */
@Serializable
data class SeatLayout(val columns: Int, val cells: List<String?>, val aisleColumn: Int? = null)

/** A named, reusable seat arrangement. Journeys keep their own copy of the layout. */
@Serializable
data class SeatPlan(val id: String, val name: String, val layout: SeatLayout)

@Serializable
data class SeatLocalStop(val name: String, val time: String? = null)

/**
 * A route defined on this device for Seat Management only. It never enters the
 * timetable, search or contributions.
 */
@Serializable
data class SeatLocalService(
    val id: String,
    val name: String,
    val busType: String = "",
    val stops: List<SeatLocalStop>
)

@Serializable
data class SeatJourney(
    val visits: List<SeatVisit>,
    val seats: List<String>,
    val assignments: List<SeatAssignment>,
    val currentVisit: Int,
    val complete: Boolean = false,
    val layout: SeatLayout? = null
)
