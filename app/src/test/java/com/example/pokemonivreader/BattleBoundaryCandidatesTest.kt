package com.example.pokemonivreader

import com.example.pokemonivreader.BattleBoundaryCandidates.infer
import com.example.pokemonivreader.BattleBoundaryCandidates.Observation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleBoundaryCandidatesTest {
    private fun positive(): List<Observation> =
        (0..80).map { i ->
            val t = i * 500L
            when (t) {
                8_000L, 8_500L -> Observation(t, bothBattleHud = true, centralCountdown = 3)
                9_000L, 9_500L -> Observation(t, bothBattleHud = true, centralCountdown = 2)
                10_000L, 10_500L -> Observation(t, bothBattleHud = true, centralCountdown = 1)
                11_000L -> Observation(t, bothBattleHud = true, centralGo = true)
                36_000L, 36_500L, 37_000L -> Observation(t, resultText = true, nextBattleButton = true)
                else -> Observation(t, bothBattleHud = t in 4_000L..30_000L)
            }
        }

    @Test fun hudCountdownAndRepeatedOutcomeBoundTheCandidate() {
        assertEquals(listOf(BattleBoundaryCandidates.Candidate(5_000L, 36_500L)), infer(positive()))
    }

    @Test fun fightHudOrBriefCentralGoByItselfIsInsufficient() {
        assertTrue(infer(positive().map { it.copy(centralCountdown = null) }).isEmpty())
    }

    @Test fun resultTextAloneOrOneFrameDoesNotEndTheMatch() {
        assertTrue(infer(positive().map { it.copy(nextBattleButton = false) }).isEmpty())
        assertTrue(infer(positive().map { if(it.timeMs > 36_000L) it.copy(resultText = false) else it }).isEmpty())
    }

    @Test fun recognizesLateHudAndBriefOutcomeOnlyWhenRewardRingPersists() {
        val frames = positive().map {
            when (it.timeMs) {
                8_000L, 8_500L, 9_000L, 9_500L -> it.copy(bothBattleHud = false)
                11_000L -> it.copy(centralGo = false)
                36_000L -> it.copy(nextBattleButton = false)
                36_500L, 37_000L -> it.copy(resultText = false, nextBattleButton = false, rewardRing = true)
                else -> it
            }
        }
        assertEquals(listOf(BattleBoundaryCandidates.Candidate(5_000L, 37_000L)), infer(frames))
        assertTrue(infer(frames.map { it.copy(resultText = false) }).isEmpty())
        assertTrue(infer(frames.map { if (it.timeMs == 37_000L) it.copy(rewardRing = false) else it }).isEmpty())
    }

    @Test fun missingSegmentOrBadOrderingIsNotSilentlyJoined() {
        assertTrue(infer(positive().filterNot { it.timeMs in 20_000L..22_000L }).isEmpty())
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { infer(positive().reversed()) }
    }

    @Test fun streamArmsAfterCountdownAndCanFinishTwoConsecutiveMatches() {
        val stream = BattleBoundaryCandidates.Stream()
        val finished = mutableListOf<BattleBoundaryCandidates.Candidate>()
        for (offset in listOf(0L, 42_000L)) {
            var armed = false
            for (frame in positive()) {
                val outcome = stream.append(frame.copy(timeMs = frame.timeMs + offset))
                if (frame.timeMs == 11_000L) {
                    assertEquals(5_000L + offset, stream.activeStartMs)
                    armed = true
                }
                if (outcome != null) {
                    assertTrue(armed)
                    assertEquals(null, stream.activeStartMs)
                    finished += outcome
                }
            }
        }
        assertEquals(listOf(BattleBoundaryCandidates.Candidate(5_000L, 36_500L),
            BattleBoundaryCandidates.Candidate(47_000L, 78_500L)), finished)
    }

    @Test fun streamingGapClearsProvisionalRetention() {
        val stream = BattleBoundaryCandidates.Stream()
        for (frame in positive().filter { it.timeMs <= 11_000L }) stream.append(frame)
        assertEquals(5_000L, stream.activeStartMs)
        assertEquals(null, stream.append(Observation(13_000L, bothBattleHud = true)))
        assertEquals(null, stream.activeStartMs)
        assertTrue(positive().filter { it.timeMs > 13_000L }.mapNotNull(stream::append).isEmpty())
    }
}
