package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.overlayqueue.GoStepRecovery.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoStepRecoveryTest {
    @Test fun idempotentStepSettlesThenRetriesOnceThenFailsFast() {
        val recovery = GoStepRecovery(settleFrames = 1, maxRetries = 1, failFastFrames = 2)
        assertEquals(Decision.WAIT, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(Decision.RETRY, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(1, recovery.retryCount)
        assertEquals(Decision.WAIT, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(Decision.FAIL_FAST, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(1, recovery.retryCount)
    }

    @Test fun zeroSettleRetriesImmediatelyOnFirstUnresolvedThenFailsFast() {
        val recovery = GoStepRecovery(settleFrames = 0, maxRetries = 1, failFastFrames = 2)
        assertEquals(Decision.RETRY, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(Decision.WAIT, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(Decision.FAIL_FAST, recovery.observeUnresolved(canRetryNow = true))
    }

    @Test fun nonRetriableStepNeverRetriesAndFailsFastAfterThreshold() {
        val recovery = GoStepRecovery(settleFrames = 0, maxRetries = 0, failFastFrames = 2)
        assertEquals(Decision.WAIT, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(Decision.FAIL_FAST, recovery.observeUnresolved(canRetryNow = true))
        assertEquals(0, recovery.retryCount)
    }

    @Test fun missingRetryTargetStillFailsFastWithoutHanging() {
        val recovery = GoStepRecovery(settleFrames = 1, maxRetries = 1, failFastFrames = 2)
        assertEquals(Decision.WAIT, recovery.observeUnresolved(canRetryNow = false))
        assertEquals(Decision.WAIT, recovery.observeUnresolved(canRetryNow = false))
        assertEquals(Decision.FAIL_FAST, recovery.observeUnresolved(canRetryNow = false))
        assertEquals(0, recovery.retryCount)
    }

    @Test fun foregroundGraceAllowsTransientInterruptionAndExpiresAfterBudget() {
        val grace = GoForegroundGrace(10_000L)
        assertTrue(grace.allow(true, 1_000L))
        assertTrue(grace.allow(false, 2_000L))
        assertTrue(grace.allow(false, 11_999L))
        assertFalse(grace.allow(false, 12_000L))

        // Returning to foreground clears the outage window for any later interruption.
        assertTrue(grace.allow(true, 15_000L))
        assertTrue(grace.allow(false, 16_000L))
    }
}
