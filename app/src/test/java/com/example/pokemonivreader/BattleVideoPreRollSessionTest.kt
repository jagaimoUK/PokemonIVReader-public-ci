package com.example.pokemonivreader

import com.example.pokemonivreader.BattleBoundaryCandidates.Observation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleVideoPreRollSessionTest {
    private class Sink : BattleVideoPreRollSession.Pending {
        val samples = mutableListOf<Long>()
        val finals = mutableListOf<BattleBoundaryCandidates.Candidate>()
        var discards = 0
        override fun append(sample: BattleVideoPreRollSession.EncodedSample) {
            samples += sample.ptsUs
        }
        override fun verified(candidate: BattleBoundaryCandidates.Candidate) {
            finals += candidate
        }
        override fun discard() { discards++ }
    }

    private fun feed(session: BattleVideoPreRollSession, end: Int,
        skipVideoOnEnd: Boolean = false, skipObservationOnEnd: Boolean = false) {
        for (t in 0..end step 500) {
            if (t < end || !skipVideoOnEnd)
                session.sample(BattleVideoPreRollSession.EncodedSample(t * 1000L, t % 1000 == 0, ByteArray(2)))
            if (t == end && skipObservationOnEnd) continue
            session.observe(when (t) {
                8_000 -> Observation(t.toLong(), centralCountdown = 3)
                9_000 -> Observation(t.toLong(), centralCountdown = 2)
                10_000 -> Observation(t.toLong(), centralCountdown = 1)
                11_000 -> Observation(t.toLong(), bothBattleHud = true, centralGo = true)
                22_000, 22_500 -> Observation(t.toLong(), resultText = true, nextBattleButton = true)
                else -> Observation(t.toLong(), bothBattleHud = t in 11_000..19_000)
            })
        }
    }

    @Test fun neverPublishBeforeConfirmedEndAndEncodedCoverage() {
        val sink = Sink()
        BattleVideoPreRollSession({ sink }, 10_000_000L, 128, 1024).use {
            feed(it, 22_500, skipVideoOnEnd = true)
            assertEquals(5_000_000L, sink.samples.first())
            assertEquals(22_000_000L, sink.samples.last())
            assertTrue(sink.finals.isEmpty())
            it.sample(BattleVideoPreRollSession.EncodedSample(22_500_000L, false, ByteArray(2)))
            it.sample(BattleVideoPreRollSession.EncodedSample(22_534_000L, false, ByteArray(2)))
            assertEquals(listOf(BattleBoundaryCandidates.Candidate(5_000L, 22_500L)), sink.finals)
        }
        assertEquals(0, sink.discards)
    }

    @Test fun resultBucketIsNotFinalizedOnItsFirstEncodedFrame() {
        val sink = Sink()
        BattleVideoPreRollSession({ sink }, 10_000_000L, 128, 1024).use {
            feed(it, 22_500, skipVideoOnEnd = true)
            // The observed result time is floored to milliseconds, but the
            // rightmost result frame can itself be an encoded keyframe.
            it.sample(BattleVideoPreRollSession.EncodedSample(22_500_991L, true, ByteArray(2)))
            assertTrue(sink.finals.isEmpty())
            it.sample(BattleVideoPreRollSession.EncodedSample(22_534_000L, false, ByteArray(2)))
            val result = sink.finals.single()
            val stopUs = BattleVideoPreRollSession.endExclusiveUs(result)
            val plan = BattleClipPlan.resolve(5_000_000L, stopUs, 22_534_000L,
                5_000_000L, null)
            assertTrue(plan.relativeTimeUs(22_500_991L) != null)
        }
        assertEquals(0, sink.discards)
    }

    @Test fun acceptsResultOcrWhichFinishesAfterVideoDrain() {
        val sink = Sink()
        BattleVideoPreRollSession({ sink }, 10_000_000L, 128, 1024).use {
            feed(it, 22_500, skipVideoOnEnd = true, skipObservationOnEnd = true)
            it.sample(BattleVideoPreRollSession.EncodedSample(22_500_991L, true, ByteArray(2)))
            it.sample(BattleVideoPreRollSession.EncodedSample(22_534_000L, false, ByteArray(2)))
            assertTrue(sink.finals.isEmpty())
            it.observe(Observation(22_500L, resultText = true, nextBattleButton = true))
            assertEquals(listOf(BattleBoundaryCandidates.Candidate(5_000L, 22_500L)), sink.finals)
        }
        assertEquals(0, sink.discards)
    }

    @Test fun skippedResultBucketDoesNotPublish() {
        val sink = Sink()
        BattleVideoPreRollSession({ sink }, 10_000_000L, 128, 1024).use {
            feed(it, 22_500, skipVideoOnEnd = true)
            it.sample(BattleVideoPreRollSession.EncodedSample(22_534_000L, false, ByteArray(2)))
            assertTrue(sink.finals.isEmpty())
        }
        assertEquals(1, sink.discards)
    }

    @Test fun lostPreRollNeverStartsAFalseCompleteClip() {
        var openCount = 0
        BattleVideoPreRollSession({ openCount++; Sink() }, 2_000_000L, 128, 1024).use { feed(it, 22_500) }
        assertEquals(0, openCount)
    }

    @Test fun interruptedAndOversizeSessionsDiscardPendingData() {
        val interrupted = Sink()
        BattleVideoPreRollSession({ interrupted }, 10_000_000L, 128, 1024).use { feed(it, 19_000) }
        assertEquals(1, interrupted.discards)
        assertTrue(interrupted.finals.isEmpty())
        val oversize = Sink()
        BattleVideoPreRollSession({ oversize }, 10_000_000L, 44, 50).use { feed(it, 22_500) }
        assertEquals(1, oversize.discards)
        assertTrue(oversize.finals.isEmpty())
    }
}
