package com.sanchari.bus.data.manager

object StopAlertSampling {
    const val DEFAULT_INTERVAL_MILLIS = 60_000L

    fun intervalMillis(distanceMeters: Double?, radiusMeters: Double): Long {
        require(radiusMeters.isFinite() && radiusMeters > 0)
        if (distanceMeters == null) return DEFAULT_INTERVAL_MILLIS
        require(distanceMeters.isFinite() && distanceMeters >= 0)
        val remaining = (distanceMeters - radiusMeters).coerceAtLeast(0.0)
        return when {
            remaining > 20_000 -> 120_000L
            remaining > 5_000 -> DEFAULT_INTERVAL_MILLIS
            remaining > 1_000 -> 30_000L
            else -> 15_000L
        }
    }

    fun unavailableAfterMillis(intervalMillis: Long): Long {
        require(intervalMillis in 15_000L..120_000L)
        return maxOf(60_000L, intervalMillis + StopAlertEvaluator.MAX_FIX_AGE_MILLIS)
    }
}
