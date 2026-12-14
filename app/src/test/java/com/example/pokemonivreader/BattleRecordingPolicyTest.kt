package com.example.pokemonivreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleRecordingPolicyTest {
    @Test fun previewFailsClosedAtExpiryForEmptyAndFutureOrInvalidFiles() {
        val modified = 2_000L
        val ttl = BattleRecordingPolicy.PREVIEW_LIFETIME_MS
        assertTrue(BattleRecordingPolicy.isPreviewReadable(modified + ttl - 1, modified, 1))
        assertFalse(BattleRecordingPolicy.isPreviewReadable(modified + ttl, modified, 1))
        assertFalse(BattleRecordingPolicy.isPreviewReadable(modified - 1, modified, 1))
        assertFalse(BattleRecordingPolicy.isPreviewReadable(modified, modified, 0))
    }

    @Test fun independentAudioClockSamplesAgreeWhileGapsAndClockDiscontinuitiesFail() {
        val initial = BattleRecordingPolicy.audioOrigin(2_001_000_000L, 48_000, 48_000)
        val another = BattleRecordingPolicy.audioOrigin(3_003_000_000L, 96_000, 48_000)
        assertEquals(1_001_000_000L, initial)
        assertTrue(BattleRecordingPolicy.isAudioStable(initial, another))
        assertFalse(BattleRecordingPolicy.isAudioStable(initial, another + 90_000_000L))
        assertFalse(BattleRecordingPolicy.isAllowedStartupOffset(201_000))
        assertFalse(BattleRecordingPolicy.isAudioEndClose(5_000_000, 4_700_000, 0))
        assertTrue(BattleRecordingPolicy.isAudioEndClose(5_000_000, 4_950_000, 100_000))
    }
}
