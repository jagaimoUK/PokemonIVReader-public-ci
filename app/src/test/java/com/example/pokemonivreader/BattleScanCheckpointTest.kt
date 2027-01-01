package com.example.pokemonivreader
import com.example.pokemonivreader.BattleBoundaryCandidates.Observation
import org.junit.Assert.*
import org.junit.Test
class BattleScanCheckpointTest {
    private val source=BattleScanCheckpoint.Source("a".repeat(64),86_400_000L)
    @Test fun wholeDayKeepsBoundedTailAndRestoresExactProgress(){
        var state=BattleScanCheckpoint.State()
        var peak=0;var windows=0
        while(state.scannedUntilMs<source.durationMs){
            val w=BattleScanWindowPlanner.nextWindow(source.durationMs,state.scannedUntilMs)!!
            val incoming=(w.start until w.end step 1_000).map{Observation(it)}
            state=BattleScanCheckpoint.advance(state,incoming,w,source.durationMs)
            peak=maxOf(peak,state.tail.size);windows++
            if(windows==6){
                val restored=BattleScanCheckpoint.decode(BattleScanCheckpoint.encode(source,state),source)
                assertEquals(state,restored)
                state=restored!!
            }
        }
        assertEquals(251,windows);assertEquals(source.durationMs,state.scannedUntilMs)
        assertTrue(peak<=631);assertTrue(state.confirmed.isEmpty());assertTrue(state.review.isEmpty())
    }
    @Test fun wrongSourceVersionAndPartialWriteAreRejectedWithoutChangingPrior(){
        val old=BattleScanCheckpoint.State(10_000,listOf(Observation(9_000)))
        val persisted=BattleScanCheckpoint.encode(source,old)
        assertNull(BattleScanCheckpoint.decode(persisted,source.copy(sha256="b".repeat(64))))
        assertNull(BattleScanCheckpoint.decode(persisted,source.copy(version=source.version+1)))
        assertNull(BattleScanCheckpoint.decode(persisted.copyOf(persisted.size/2),source))
        assertEquals(old,BattleScanCheckpoint.decode(persisted,source))
    }
    @Test fun alreadyCommittedOldMatchSurvivesPruning(){
        val old=BattleScanCheckpoint.State(1_000_000, listOf(Observation(999_000)),
            listOf(BattleBoundaryCandidates.Candidate(1_000,30_000)),
            listOf(BattleBoundaryCandidates.ReviewCandidate(60_000,70_000,"観測開始・結果未確認",true,BattleBoundaryCandidates.ObservedEnd.DISCONTINUITY)))
        val w=BattleScanWindowPlanner.nextWindow(source.durationMs,old.scannedUntilMs)!!
        val next=BattleScanCheckpoint.advance(old,listOf(Observation(w.start)),w,source.durationMs)
        assertEquals(old.confirmed,next.confirmed);assertEquals(old.review,next.review)
        assertEquals(next,BattleScanCheckpoint.decode(BattleScanCheckpoint.encode(source,next),source))
    }
}
