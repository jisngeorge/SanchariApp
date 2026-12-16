package com.sanchari.bus.data.manager

import org.junit.Assert.assertEquals
import org.junit.Test

class StopAlertSamplingTest {
    @Test
    fun startsWithOneMinuteUntilDistanceIsKnown() {
        assertEquals(60_000L, StopAlertSampling.intervalMillis(null, 5_000.0))
    }

    @Test
    fun intervalsUseDistanceOutsideTheSelectedRadiusWithInclusiveBoundaries() {
        val cases = listOf(
            25_000.01 to 120_000L, 25_000.0 to 60_000L,
            10_000.01 to 60_000L, 10_000.0 to 30_000L,
            6_000.01 to 30_000L, 6_000.0 to 15_000L,
            5_000.0 to 15_000L, 0.0 to 15_000L
        )
        for ((distance, expected) in cases) {
            assertEquals("Distance $distance", expected, StopAlertSampling.intervalMillis(distance, 5_000.0))
        }
    }

    @Test
    fun radiusChangesShiftTheApproachBoundaryNotTheDistanceBands() {
        assertEquals(15_000L, StopAlertSampling.intervalMillis(20_500.0, 20_000.0))
        assertEquals(60_000L, StopAlertSampling.intervalMillis(20_500.0, 5_000.0))
        assertEquals(30_000L, StopAlertSampling.intervalMillis(1_100.01, 100.0))
    }

    @Test
    fun approachingSpeedsUpAndMovingAwaySlowsDown() {
        val distances = listOf(40_000.0, 20_000.0, 9_000.0, 5_500.0, 9_000.0, 40_000.0)
        assertEquals(listOf(120_000L, 60_000L, 30_000L, 15_000L, 30_000L, 120_000L),
            distances.map { StopAlertSampling.intervalMillis(it, 5_000.0) })
    }

    @Test
    fun locationLossWaitsForExpectedIntervalAndFreshFixGrace() {
        assertEquals(60_000L, StopAlertSampling.unavailableAfterMillis(15_000L))
        assertEquals(60_000L, StopAlertSampling.unavailableAfterMillis(30_000L))
        assertEquals(90_000L, StopAlertSampling.unavailableAfterMillis(60_000L))
        assertEquals(150_000L, StopAlertSampling.unavailableAfterMillis(120_000L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidDistanceIsNotSilentlyTreatedAsFarAway() {
        StopAlertSampling.intervalMillis(Double.NaN, 5_000.0)
    }
}
