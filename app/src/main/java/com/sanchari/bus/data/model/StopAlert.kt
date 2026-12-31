package com.sanchari.bus.data.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class StopAlertConfig(
    val sessionId: String,
    val destinationName: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double,
    val stopId: Int? = null
) : Parcelable {
    init {
        require(sessionId.isNotBlank() && destinationName.isNotBlank())
        require(GeoPoint.fromValues(latitude, longitude) != null)
        require(radiusMeters.isFinite() && radiusMeters > 0)
    }

    val point: GeoPoint get() = GeoPoint(latitude, longitude)
}

enum class StopAlertPhase {
    // RINGING is retained only so sessions saved by older versions still parse (as interrupted).
    STARTING, WAITING, MONITORING, DEGRADED, RINGING, TRIGGERED, CANCELLED, INTERRUPTED;

    val active: Boolean get() = this in setOf(STARTING, WAITING, MONITORING, DEGRADED, RINGING)
}

data class StopAlertStatus(
    val config: StopAlertConfig,
    val phase: StopAlertPhase,
    val distanceMeters: Double? = null,
    val accuracyMeters: Double? = null,
    val fixElapsedMillis: Long? = null,
    val error: String? = null,
    val locationIntervalMillis: Long = 60_000L
)
