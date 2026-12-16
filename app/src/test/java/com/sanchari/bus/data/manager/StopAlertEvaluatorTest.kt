package com.sanchari.bus.data.manager

import com.sanchari.bus.data.manager.StopAlertEvaluator.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class StopAlertEvaluatorTest {
    @Test
    fun boundaryIsInclusiveAndEachArmingTriggersOnlyOnce() {
        val gate = StopAlertEvaluator(5_000.0, 1_000)
        assertEquals(Result.OUTSIDE, gate.evaluate(5_000.01, 10.0, 1_001, 1_001))
        assertEquals(Result.TRIGGER, gate.evaluate(5_000.0, 10.0, 1_002, 1_002))
        assertEquals(Result.ALREADY_TRIGGERED, gate.evaluate(10.0, 10.0, 1_003, 1_003))
        assertEquals(Result.TRIGGER, StopAlertEvaluator(5_000.0, 1_004).evaluate(0.0, 10.0, 1_004, 1_004))
    }

    @Test
    fun firstFreshFixAlreadyInsideTriggersWithoutExitAndReentry() {
        assertEquals(Result.TRIGGER, StopAlertEvaluator(5_000.0, 1_000).evaluate(500.0, 100.0, 1_001, 1_002))
    }

    @Test
    fun missingPoorAndNonfiniteAccuracyNeverTrigger() {
        for (accuracy in listOf(null, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 500.01)) {
            assertEquals(Result.REJECTED, StopAlertEvaluator(5_000.0, 0).evaluate(0.0, accuracy, 1, 1))
        }
        assertEquals(Result.TRIGGER, StopAlertEvaluator(5_000.0, 0).evaluate(0.0, 500.0, 1, 1))
        assertEquals(Result.REJECTED, StopAlertEvaluator(100.0, 0).evaluate(0.0, 50.01, 1, 1))
        assertEquals(Result.TRIGGER, StopAlertEvaluator(100.0, 0).evaluate(100.0, 50.0, 1, 1))
    }

    @Test
    fun invalidDistancesDoNotTriggerOrPoisonLaterFixes() {
        val gate = StopAlertEvaluator(5_000.0, 0)
        for (distance in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(Result.REJECTED, gate.evaluate(distance, 10.0, 1, 1))
        }
        assertEquals(Result.TRIGGER, gate.evaluate(0.0, 10.0, 2, 2))
    }

    @Test
    fun fixesBeforeArmingFromFutureOrTooOldAreRejected() {
        val gate = StopAlertEvaluator(5_000.0, 1_000)
        assertEquals(Result.REJECTED, gate.evaluate(0.0, 10.0, 999, 1_001))
        assertEquals(Result.REJECTED, gate.evaluate(0.0, 10.0, 1_002, 1_001))
        assertEquals(Result.REJECTED, gate.evaluate(0.0, 10.0, 1_001, 31_002))
        assertEquals(Result.TRIGGER, gate.evaluate(0.0, 10.0, 1_002, 31_002))
    }

    @Test
    fun duplicateAndOutOfOrderFixesCannotRewindAQualifiedPosition() {
        val gate = StopAlertEvaluator(5_000.0, 0)
        assertEquals(Result.OUTSIDE, gate.evaluate(6_000.0, 20.0, 100, 101))
        assertEquals(Result.REJECTED, gate.evaluate(0.0, 20.0, 100, 101))
        assertEquals(Result.REJECTED, gate.evaluate(0.0, 20.0, 99, 101))
        assertEquals(Result.TRIGGER, gate.evaluate(0.0, 20.0, 101, 102))
    }

    @Test
    fun rejectedPoorFixCanBeFollowedByAnAccurateFix() {
        val gate = StopAlertEvaluator(100.0, 1_000)
        assertEquals(Result.REJECTED, gate.evaluate(10.0, 500.0, 1_001, 1_001))
        assertEquals(Result.OUTSIDE, gate.evaluate(150.0, 5.0, 1_002, 1_002))
        assertEquals(Result.TRIGGER, gate.evaluate(90.0, 5.0, 1_003, 1_003))
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroRadiusIsRejected() { StopAlertEvaluator(0.0, 0) }

    @Test(expected = IllegalArgumentException::class)
    fun nonfiniteRadiusIsRejected() { StopAlertEvaluator(Double.POSITIVE_INFINITY, 0) }
}
