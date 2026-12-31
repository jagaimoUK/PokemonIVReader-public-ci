package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattleCaptureClockTest {
    @Test fun bothTimestampsUseVerifiedEpochAndDoNotGuessOffset() {
        val p = BattleCaptureClock()
        val video = 20_000_000_000L
        p.presentVideo(video, video + 5_000_000L)
        assertTrue(p.acceptEncoded(video / 1_000L))
        assertEquals(500L, p.observationMs(video + 500_000_000L))
        assertNull(p.audioOffsetUs())
        for (i in 1L..3L) {
            val ns = video + 80_000_000L + i * 250_000_000L
            assertTrue(p.acceptAudio(i * 12_000L, ns, 48_000, ns + 1_000_000L))
        }
        assertEquals(80_000L, p.audioOffsetUs())
    }

    @Test fun duplicateReadOfTheSameAudioTimestampIsNotNewEvidence() {
        val p = BattleCaptureClock()
        val base = 20_000_000_000L
        p.presentVideo(base, base + 5_000_000L)
        assertTrue(p.acceptEncoded(base / 1_000L))
        repeat(3) { assertTrue(p.acceptAudio(0, base, 48_000, base + 1_000_000L)) }
        assertNull(p.audioOffsetUs())
        assertTrue(p.acceptAudio(2_400, base + 50_000_000L, 48_000, base + 52_000_000L))
        assertTrue(p.acceptAudio(4_800, base + 100_000_000L, 48_000, base + 105_000_000L))
        assertEquals(0L, p.audioOffsetUs())
    }

    @Test fun rewritingPtsOrUnstableAudioDisablesAutomaticTiming() {
        val p = BattleCaptureClock()
        p.presentVideo(20_000_000_000L, 20_002_000_000L)
        assertFalse(p.acceptEncoded(0))
        assertNull(p.observationMs(20_500_000_000L))
        val q = BattleCaptureClock()
        q.presentVideo(20_000_000_000L, 20_002_000_000L)
        assertTrue(q.acceptEncoded(20_000_000L))
        assertTrue(q.acceptAudio(0L, 20_000_000_000L, 48_000, 20_015_000_000L))
        assertFalse(q.acceptAudio(48_000L, 21_050_000_000L, 48_000, 21_060_000_000L))
        assertNull(q.audioOffsetUs())
    }
}
