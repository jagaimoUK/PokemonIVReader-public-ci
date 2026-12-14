package com.example.pokemonivreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BattleClipPlanTest {
    @Test fun widensToEncodedBoundariesWithoutRemovingAnyRequestedFrames() {
        assertEquals(BattleClipPlan(1_100, 2_800, 1_000, 3_000), BattleClipPlan.resolve(1_100, 2_800, 4_000, 1_000, 3_000))
    }

    @Test fun preservesAnExactBoundaryAndSupportsEndOfVideo() {
        assertEquals(BattleClipPlan(1_000, 4_000, 1_000, 4_000), BattleClipPlan.resolve(1_000, 4_000, 4_000, 1_000, null))
        assertEquals(4_000L, BattleClipPlan.resolve(1_000, 3_500, 4_000, 1_000, 3_400).endUs)
    }

    @Test fun commonClockPreservesAudioOffset() {
        val clip = BattleClipPlan.resolve(1250, 2800, 4500, 1000, 3000)
        assertNull(clip.relativeTimeUs(999))
        assertEquals(0L, clip.relativeTimeUs(1000))
        assertEquals(21L, clip.relativeTimeUs(1021))
        assertNull(clip.relativeTimeUs(3000))
    }

    @Test fun invalidRangesAndStartsAreNotGuessed() {
        assertThrows(IllegalArgumentException::class.java) { BattleClipPlan.resolve(2, 1, 4, 0, 3) }
        assertThrows(IllegalArgumentException::class.java) { BattleClipPlan.resolve(1, 5, 4, 0, 3) }
        assertThrows(IllegalArgumentException::class.java) { BattleClipPlan.resolve(1, 2, 4, 2, 3) }
        assertThrows(IllegalArgumentException::class.java) { BattleClipPlan.resolve(1, 2, 4, -1, 3) }
    }
}
