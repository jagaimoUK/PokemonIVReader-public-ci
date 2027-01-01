package com.example.pokemonivreader
import com.example.pokemonivreader.BattleBoundaryCandidates.Observation
import com.example.pokemonivreader.BattleBoundaryCandidates.ObservedEnd
import org.junit.Assert.*
import org.junit.Test
class BattlePartialRecordingTest {
    private fun hud(start:Long,end:Long)= (start..end step 500).map{Observation(it,bothBattleHud=true)}
    @Test fun startsInMiddleAndEndsInMiddleWithoutCountdownOrThreePokemon(){
        val candidates=BattleBoundaryCandidates.reviewCandidates(hud(0,4_000),emptyList())
        val r=candidates.single();assertEquals(0L,r.startMs);assertEquals(4001L,r.endMs)
        assertTrue(r.autoSelectable);assertEquals(ObservedEnd.LAST_HUD,r.observedEnd)
        assertEquals(r,BattleBoundaryCandidates.initialPartial(candidates,emptyList(),null,null,false,true))
        assertTrue(BattleBoundaryCandidates.infer(hud(0,4_000)).isEmpty())
    }
    @Test fun recordingBeginsMidBattleAndShowsResultWithoutCountdown(){
        val frames=hud(1000,4000)+listOf(Observation(4500,resultText=true),Observation(5000,resultText=true),Observation(5500,partyText=true))
        val r=BattleBoundaryCandidates.reviewCandidates(frames,emptyList()).single()
        assertEquals(1000L,r.startMs);assertEquals(5000L,r.endMs);assertEquals(ObservedEnd.RESULT_OBSERVED,r.observedEnd)
    }
    @Test fun missingFramesDoNotJoinTwoDifferentObservedSegments(){
        val frames=hud(0,4000)+hud(7000,11000)
        val ranges=BattleBoundaryCandidates.reviewCandidates(frames,emptyList())
        assertEquals(2,ranges.size);assertEquals(ObservedEnd.DISCONTINUITY,ranges[0].observedEnd)
    }
    @Test fun shortMenuOrWeakArtifactNotAutoSelected(){
        assertTrue(BattleBoundaryCandidates.reviewCandidates(hud(0,1000),emptyList()).isEmpty())
        val weak=hud(0,4000).map{it.copy(bothBattleHud=false,reviewHud=true)}
        assertTrue(BattleBoundaryCandidates.reviewCandidates(weak,emptyList()).isEmpty())
    }
    @Test fun resultLikeSingleOCRFollowedByCombatDoesNotSplit(){
        val frames=hud(0,4000)+listOf(Observation(4500,resultText=true))+hud(5000,9000)
        assertEquals(1,BattleBoundaryCandidates.reviewCandidates(frames,emptyList()).size)
        assertEquals(ObservedEnd.LAST_HUD,BattleBoundaryCandidates.reviewCandidates(frames,emptyList()).single().observedEnd)
    }
    @Test fun activeUnfinishedWindowDoesNotInventRecordingEnd(){
        assertTrue(BattleBoundaryCandidates.reviewCandidates(hud(0,4000),emptyList(),false).isEmpty())
    }
    @Test fun manuallyChosenRangeNotOverwritten(){
        val ranges=BattleBoundaryCandidates.reviewCandidates(hud(0,4000),emptyList())
        assertNull(BattleBoundaryCandidates.initialPartial(ranges,emptyList(),1L,null,false,true))
        assertNull(BattleBoundaryCandidates.initialPartial(ranges,emptyList(),null,null,true,true))
    }
    @Test fun repeatedResultSeparatesSubsequentVisibleBattleEvenWithoutIntro(){
        val frames=hud(0,4000)+listOf(Observation(4500,resultText=true),Observation(5000,resultText=true))+hud(5500,9000)
        val r=BattleBoundaryCandidates.reviewCandidates(frames,emptyList())
        assertEquals(2,r.size);assertEquals(ObservedEnd.RESULT_OBSERVED,r[0].observedEnd)
        assertEquals(5500L,r[1].startMs)
    }
    @Test fun missingAResultThenTwentySecondGapAndMissingBThreeNeverBecomesFullA(){
        val a=(0..160).map { i ->
            val t=i*500L
            when(t){
                0L->Observation(t,centralCountdown=3)
                1000L->Observation(t,centralCountdown=2)
                2000L->Observation(t,centralCountdown=1)
                2500L->Observation(t,bothBattleHud=true,centralGo=true)
                50_000L->Observation(t,centralCountdown=2)
                51_000L->Observation(t,centralCountdown=1)
                77_000L,77_500L->Observation(t,resultText=true,nextBattleButton=true)
                else->Observation(t,bothBattleHud=t in 3000L..30_000L || t in 52_000L..73_000L)
            }
        }
        assertTrue(BattleBoundaryCandidates.infer(a).isEmpty())
        val r=BattleBoundaryCandidates.reviewCandidates(a,emptyList())
        assertEquals(2,r.size);assertTrue(r[0].endMs<r[1].startMs)
        assertEquals(ObservedEnd.RESULT_OBSERVED,r[1].observedEnd)
    }
    @Test fun veryShortObservedHudThenResultCanBePartialNotFalseFull(){
        val f=listOf(Observation(0,bothBattleHud=true),Observation(1000,bothBattleHud=true),Observation(1500,resultText=true),Observation(2000,partyText=true))
        assertTrue(BattleBoundaryCandidates.infer(f).isEmpty())
        assertTrue(BattleBoundaryCandidates.reviewCandidates(f,emptyList()).single().autoSelectable)
        assertTrue(BattleBoundaryCandidates.reviewCandidates(f.map{it.copy(bothBattleHud=false)},emptyList()).isEmpty())
    }
}
