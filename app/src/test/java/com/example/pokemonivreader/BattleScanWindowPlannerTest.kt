package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattleScanWindowPlannerTest {
    @Test fun fullLengthInputOnlyOcrsBoundaryWindows() {
        val hints = (0L..147_000L step 1_000L).map { t ->
            BattleScanWindowPlanner.Hint(t, t in 3_000L..5_000L, t == 144_000L, t in 145_000L..147_000L)
        }
        val times = BattleScanWindowPlanner.denseTimes(147_250L, hints)
        assertTrue(3_000L in times && 4_000L in times && 5_000L in times)
        assertTrue(143_500L in times && 145_000L in times)
        assertTrue(times.none { it in 8_000L..139_000L })
        assertTrue(times.size <= 29) // bounded initial probe adds at most early slots
    }

    @Test fun absentStartOrTailHintStillGetsBoundedIndependentProbe() {
        val tailOnly = BattleScanWindowPlanner.denseTimes(20_000L,
            listOf(BattleScanWindowPlanner.Hint(15_000L, false, true, true)))
        assertTrue(0L in tailOnly && 15_000L in tailOnly)
        val startOnly = BattleScanWindowPlanner.denseTimes(20_000L,
            listOf(BattleScanWindowPlanner.Hint(3_000L, true, false, false)))
        assertTrue(3_000L in startOnly)
        assertTrue(tailOnly.size <= BattleScanWindowPlanner.MAX_OCR_FRAMES && startOnly.size <= BattleScanWindowPlanner.MAX_OCR_FRAMES)
    }

    @Test fun noisyHintsCannotMakeUnboundedWorkOrDuplicateFrames() {
        val hints = (0L..600_000L step 1_000L).map { t ->
            BattleScanWindowPlanner.Hint(t, t % 5_000L == 0L, t % 9_000L == 0L, t % 11_000L == 0L)
        }
        val times = BattleScanWindowPlanner.denseTimes(600_001L, hints)
        assertTrue(times.size <= BattleScanWindowPlanner.MAX_OCR_FRAMES)
        assertEquals(times.toSet().size, times.size)
        assertEquals(times.sorted(), times)
    }
}
