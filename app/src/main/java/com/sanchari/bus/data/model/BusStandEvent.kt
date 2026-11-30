package com.sanchari.bus.data.model

enum class BusStandEventKind { ARRIVAL, DEPARTURE }

data class BusStandEvent(
    val service: BusService,
    val stopId: Int,
    val arrivalRowId: Int,
    val departureRowId: Int,
    val kind: BusStandEventKind,
    val minute: Int,
    val endpointPlace: String
) {
    data class Identity(
        val serviceId: String,
        val stopId: Int,
        val arrivalRowId: Int,
        val departureRowId: Int,
        val kind: BusStandEventKind
    )

    val identity: Identity
        get() = Identity(service.serviceId, stopId, arrivalRowId, departureRowId, kind)
}
