package com.sanchari.bus.data.manager

import kotlin.math.min

/** Monotonic fix validation and a one-shot gate, independent of Android listeners. */
class StopAlertEvaluator(private val radiusMeters: Double, private val startedMillis: Long) {
    init {
        require(radiusMeters.isFinite() && radiusMeters > 0)
        require(startedMillis >= 0)
    }

    private var lastFixMillis = Long.MIN_VALUE
    private var triggered = false

    enum class Result { REJECTED, OUTSIDE, TRIGGER, ALREADY_TRIGGERED }

    fun evaluate(
        distanceMeters: Double,
        accuracyMeters: Double?,
        fixMillis: Long,
        nowMillis: Long
    ): Result {
        if (triggered) return Result.ALREADY_TRIGGERED
        if (!distanceMeters.isFinite() || distanceMeters < 0 ||
            accuracyMeters == null || !accuracyMeters.isFinite() || accuracyMeters < 0 ||
            accuracyMeters > min(500.0, radiusMeters / 2) ||
            fixMillis < startedMillis || fixMillis <= lastFixMillis ||
            fixMillis > nowMillis || nowMillis - fixMillis > MAX_FIX_AGE_MILLIS) {
            return Result.REJECTED
        }
        lastFixMillis = fixMillis
        return if (distanceMeters <= radiusMeters) {
            triggered = true
            Result.TRIGGER
        } else Result.OUTSIDE
    }

    companion object {
        const val MAX_FIX_AGE_MILLIS = 30_000L
    }
}
