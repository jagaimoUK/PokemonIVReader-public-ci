package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattlePcmContinuityTest {
    @Test fun observedAudioHeadMayStayStillButCannotSkipBeyondTheBuffer() {
        val test = BattlePcmContinuity(9_600)
        assertTrue(test.record(2_400, 4_800))
        assertTrue(test.record(2_400, 4_800))
        assertTrue(test.record(2_400, 7_200))
        assertFalse(test.record(2_400, 22_000))
        assertFalse(test.record(2_400, 12_000))
    }

    @Test fun anyClockRollbackOrReadFailureSticks() {
        val a = BattlePcmContinuity(9_600)
        assertTrue(a.record(2_400, 2_400))
        assertFalse(a.record(2_400, 2_399))
        assertFalse(a.record(2_400, 7_200))
        val b = BattlePcmContinuity(9_600)
        assertFalse(b.record(-3, 0))
        assertFalse(b.record(2_400, 2_400))
    }
}
