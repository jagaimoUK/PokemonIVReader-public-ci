package com.example.pokemonivreader

import com.example.pokemonivreader.BattleBoundaryCandidates.Observation
import org.junit.Assert.*
import org.junit.Test

class BattleBoundaryRecoveryTest {
    private fun tournament(offset: Long = 0L): List<Observation> = (0..80).map { i ->
        val t = i * 500L
        when(t) {
            1_000L -> BattleClipSignals.observe(t + offset, false, listOf("VS"), emptyList(), emptyList())
            5_000L -> Observation(t + offset, centralCountdown = 2)
            6_000L -> Observation(t + offset, centralCountdown = 1)
            7_000L, 7_500L -> Observation(t + offset, bothBattleHud = true, centralGo = t == 7_000L)
            35_000L, 35_500L -> BattleClipSignals.observe(t+offset, false, emptyList(), listOf("GOOD EFFORT!"), emptyList())
            37_000L -> BattleClipSignals.observe(t+offset, false, emptyList(), emptyList(), listOf("CHOOSE YOUR PARTY"))
            else -> Observation(t+offset, bothBattleHud = t in 8_000L..31_000L)
        }
    }
    @Test fun observedLossPhraseAndPartyAreExact() {
        val r=BattleClipSignals.observe(1,false,emptyList(),listOf("GOOD EFFORT!"),listOf("USE THIS PARTY"))
        assertTrue(r.resultText);assertTrue(r.partyText)
        assertTrue(BattleClipSignals.observe(1,false,emptyList(),listOf("GOOD","EFFORT!"),emptyList()).resultText)
        assertFalse(BattleClipSignals.observe(2,false,emptyList(),listOf("GOOD EFFORT TEAM"),listOf("party planning")).resultText)
    }
    @Test fun introPartialCountdownHudRepeatedResultAndPartyAutoConfirm() {
        assertEquals(listOf(BattleBoundaryCandidates.Candidate(1_000,35_500)),BattleBoundaryCandidates.infer(tournament()))
    }
    @Test fun resultAndNextVsCorroborateButDoNotIncludeNextBattle() {
        val f=tournament().map{if(it.partyText) it.copy(partyText=false,introText=true) else it}
        assertEquals(listOf(BattleBoundaryCandidates.Candidate(1_000,35_500)),BattleBoundaryCandidates.infer(f))
    }
    @Test fun singleResultAndPartyOnlyReview() {
        val f=tournament().map{if(it.timeMs==35_500L) it.copy(resultText=false) else it}
        val c=BattleBoundaryCandidates.infer(f)
        assertTrue(c.isEmpty());assertEquals(1,BattleBoundaryCandidates.reviewCandidates(f,c).size)
    }
    @Test fun missingCountdownOrWeakHudCannotAutoConfirm() {
        val f=tournament().map{it.copy(centralCountdown=null)}
        assertTrue(BattleBoundaryCandidates.infer(f).isEmpty())
        val weak=tournament().map{if(it.bothBattleHud)it.copy(bothBattleHud=false,reviewHud=true)else it}
        assertTrue(BattleBoundaryCandidates.infer(weak).isEmpty())
        assertTrue(BattleBoundaryCandidates.reviewCandidates(weak,emptyList()).isNotEmpty())
    }
    @Test fun missingTailAndNewIntroCannotJoinUnrelatedOutcome() {
        val f=tournament().map{if(it.partyText)it.copy(partyText=false)else it}
        assertTrue(BattleBoundaryCandidates.infer(f).isEmpty())
        val separated=tournament().filterNot{it.timeMs in 15_000L..20_000L}
        assertTrue(BattleBoundaryCandidates.infer(separated).isEmpty())
    }
    @Test fun partyWithoutResultBreaksPreviousOpenMatch() {
        val f=tournament().map{when(it.timeMs){25_000L->Observation(it.timeMs,partyText=true);else->it}}
        assertTrue(BattleBoundaryCandidates.infer(f).isEmpty())
    }
    @Test fun reviewIsNotAnAutoSelectionOrStrictCandidate() {
        val f=tournament().map{it.copy(introText=false,centralCountdown=null)}
        val found=BattleBoundaryCandidates.infer(f)
        assertNull(BattleBoundaryCandidates.initialSelection(found,null,null,false))
        assertEquals(1,BattleBoundaryCandidates.reviewCandidates(f,found).size)
        assertTrue(BattleBoundaryCandidates.reviewCandidates(tournament(),BattleBoundaryCandidates.infer(tournament())).isEmpty())
    }
    @Test fun thirtyFourMinuteInputHasSixBoundedWindowsAndOriginalTimes() {
        val duration=2_043_000L
        var pos=0L;var count=0
        while(pos<duration){
            val w=BattleScanWindowPlanner.nextWindow(duration,pos)!!
            assertTrue(w.start<=pos);assertTrue(w.end>pos)
            assertTrue(w.end-w.start<=360_000L)
            pos=w.end;count++
        }
        assertEquals(6,count);assertEquals(duration,pos);assertNull(BattleScanWindowPlanner.nextWindow(duration,pos))
    }
    @Test fun mergeAcrossWindowsPreservesWholeMatchAndAbsoluteTimes() {
        val all=tournament(345_000L)
        val first=all.filter{it.timeMs<360_000L}
        val second=all.filter{it.timeMs>=357_000L}
        assertTrue(BattleBoundaryCandidates.infer(first).isEmpty())
        val merged=BattleScanWindowPlanner.merge(first,second)
        assertEquals(all,merged)
        assertEquals(listOf(BattleBoundaryCandidates.Candidate(346_000,380_500)),BattleBoundaryCandidates.infer(merged))
    }
    @Test fun freshWindowResultOnlyAndHudTransitionAllocateBoundedOCR() {
        val a=BattleScanWindowPlanner.denseTimes(2_043_000L,listOf(
            BattleScanWindowPlanner.Hint(358_000,false,false,false,true),
            BattleScanWindowPlanner.Hint(372_000,false,true,false)),357_000L,717_000L)
        assertTrue(358_000L in a && 372_000L in a)
        assertTrue(a.all{it in 357_000L until 717_000L} && a.size<=144)
    }
}
