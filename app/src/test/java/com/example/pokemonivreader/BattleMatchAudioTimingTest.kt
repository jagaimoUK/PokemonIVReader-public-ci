package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattleMatchAudioTimingTest {
    @Test fun twoMatchesUseIndependentClockOffsetsAndIndependentCoverage() {
        val first = BattleMatchAudioTiming.AudioCoverage(100_000)
        val second = BattleMatchAudioTiming.AudioCoverage(100_000)
        assertEquals(-80_000L, BattleMatchAudioTiming.offset(5_080_000, 5_000_000))
        assertEquals(21_332L, BattleMatchAudioTiming.offset(50_000_000, 50_021_332))
        for (t in listOf(0L, 21_333L, 42_666L, 64_000L, 85_333L)) assertTrue(first.include(t))
        assertTrue(first.complete())
        assertFalse(second.complete())
        for (t in listOf(21_332L, 42_666L, 64_000L, 85_333L)) assertTrue(second.include(t))
        assertTrue(second.complete())
    }

    @Test fun missingEndLateStartBadOrderingAndGapFailClosed() {
        assertNull(BattleMatchAudioTiming.offset(-1, 0))
        assertNull(BattleMatchAudioTiming.offset(1, 700_000_000))
        val late = BattleMatchAudioTiming.AudioCoverage(100_000)
        assertTrue(late.include(70_000))
        assertFalse(late.complete())
        val missingEnd = BattleMatchAudioTiming.AudioCoverage(100_000)
        assertTrue(missingEnd.include(0))
        assertTrue(missingEnd.include(21_333))
        assertFalse(missingEnd.complete())
        assertFalse(missingEnd.include(70_000))
        assertFalse(missingEnd.include(85_000))
        val rolled = BattleMatchAudioTiming.AudioCoverage(100_000)
        assertTrue(rolled.include(0))
        assertTrue(rolled.include(21_333))
        assertFalse(rolled.include(17_000))
        assertFalse(rolled.complete())
        val videoTrack = BattleMatchAudioTiming.StreamTiming()
        val audioTrack = BattleMatchAudioTiming.StreamTiming()
        assertTrue(videoTrack.strictlyIncreasing(0))
        assertTrue(audioTrack.strictlyIncreasing(0))
        assertFalse(videoTrack.strictlyIncreasing(0))
    }

    @Test fun noTrackAndSilencePreserveTheExactOriginalWithoutAndroidMuxer() {
        val dir = java.nio.file.Files.createTempDirectory("av-unit").toFile()
        try {
            val original = dir.resolve("video.mp4").apply { writeBytes(byteArrayOf(1,2,3)) }
            val audio = dir.resolve("audio.m4a").apply { writeBytes(byteArrayOf(4,5,6)) }
            val missing = BattleMatchAvMuxer.join(original, 10, null)
            val silent = BattleMatchAvMuxer.join(original, 10, BattleMatchAvMuxer.AudioSegment(audio, 0, false))
            assertEquals(BattleMatchAvMuxer.Outcome.VideoOnly(original, BattleMatchAudioTiming.Skip.NO_TRACK), missing)
            assertEquals(BattleMatchAvMuxer.Outcome.VideoOnly(original, BattleMatchAudioTiming.Skip.SILENT), silent)
            assertArrayEquals(byteArrayOf(1,2,3), original.readBytes())
            assertArrayEquals(byteArrayOf(4,5,6), audio.readBytes())
            assertEquals(setOf("video.mp4", "audio.m4a"), dir.list()?.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }
}
