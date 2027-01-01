package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test
class BattleRecordingWindowIndexTest {
    private fun summary(pts:LongArray)=BattleRecordingPtsSummary().also{s->pts.forEach(s::add);s.finish()}
    @Test fun longSourceStoresOnlySelectedAndPreservesOriginalRank(){
        val pts=LongArray(216_000){10_000L+it*33_333L}
        val s=summary(pts);val dur=7_200_000_000L;val from=7_140_000_000L
        val index=BattleRecordingWindowIndex(s,from,dur,dur)
        pts.forEachIndexed{i,p->index.add(p,i%250==0)}
        val clock=index.finish()
        assertEquals(BattleRecordingClock(pts,from,dur,dur).samples,clock.samples)
        assertTrue(index.retainedFrames<2500)
    }
    @Test fun reorderedSelectedAndPriorGapMatchFullClock(){
        val pts=longArrayOf(1000,3000,2000,500_000,900_000,600_000,800_000,1_100_000)
        val s=summary(pts);val from=400_000L;val end=1_000_000L;val dur=1_200_000L
        val index=BattleRecordingWindowIndex(s,from,end,dur)
        pts.forEachIndexed{i,p->index.add(p,i==0||i==3)}
        val c=index.finish()
        assertEquals(BattleRecordingClock(pts,from,end,dur).samples,c.samples)
    }
    @Test fun duplicatePresentsOrMismatchFailClosed(){
        val dup=summary(longArrayOf(0,1000,1000,2000));assertFalse(dup.valid)
        val s=summary(longArrayOf(0,1000,2000))
        val index=BattleRecordingWindowIndex(s,0,3000,4000)
        index.add(0,true);index.add(1000,false)
        assertThrows(RecordingInputError::class.java){index.finish()}
    }
    @Test fun excessiveReorderIsNotSilentlyRanked(){
        val s=BattleRecordingPtsSummary(2)
        listOf(5L,6L,7L,0L).forEach(s::add);s.finish()
        assertFalse(s.valid)
    }
    @Test fun oversizedPreRollFailsOnlySelectedWindow(){
        val pts=LongArray(100){it.toLong()}
        val s=summary(pts)
        val idx=BattleRecordingWindowIndex(s,50,60,100,maxFrames=20)
        assertThrows(RecordingInputError::class.java){pts.forEachIndexed{i,p->idx.add(p,i==0)}}
    }
    @Test fun sourceBeyond24hCanAnalyzeEarlyRangeButLegacyPositionBeyond24hRemainsExplicit(){
        val pts=LongArray(90_000){it*1_000_000L}
        val srcDur=90_000_000_000L
        val s=summary(pts);assertTrue(s.valid)
        val index=BattleRecordingWindowIndex(s,0,60_000_000L,srcDur)
        pts.forEachIndexed{i,p->index.add(p,i%250==0)}
        val clock=index.finish()
        assertEquals(0,clock.samples.first().frame);assertEquals(59,clock.samples.last().frame)
        assertEquals(60,index.retainedFrames)
        assertThrows(RecordingInputError::class.java){requireAnalysisRange(86_400_000_000L,86_401_000_000L,srcDur)}
    }
}
