package com.example.pokemonivreader

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import com.example.pokemonivreader.BattleReplayDedup.Candidate
import com.example.pokemonivreader.BattleReplayDedup.Anchor
import com.example.pokemonivreader.BattleReplayDedup.Clock
import com.example.pokemonivreader.BattleReplayDedup.ClockKind
import com.example.pokemonivreader.BattleReplayDedup.Action

class BattleReplayDedupTest {
    private fun h(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}
    private val original="a".repeat(64)
    private val same=Clock(500,1,ClockKind.ORIGINAL_CAPTURE)
    private fun c(id:String,start:Long,pattern:String="A",clock:Clock?=same,complete:Boolean=true,verified:Boolean=true,
        duration:Long=28_000_000L):Candidate {
        val anchors=(0 until 8).map{i->Anchor((1+i*3_800_000L).coerceAtMost(duration-1),h("$pattern-v$i"),h("$pattern-s${i/2}"))}
        return Candidate(id,original,true,start,start+duration,clock,complete,verified,anchors)
    }
    private fun decide(vararg a:Candidate)=BattleReplayDedup.decide(a.toList()).map{it.action}
    @Test fun sameContentDifferentPtsSkipsLaterOnly() {
        val a=c("first",0L);val b=c("later",60_000_000L)
        val d=BattleReplayDedup.decide(listOf(b,a))
        assertEquals(listOf(Action.KEEP,Action.SKIP_DUPLICATE),d.map{it.action})
        assertEquals("first",d[1].priorId)
        assertEquals(listOf(Action.KEEP,Action.SKIP_DUPLICATE),decide(a,b.copy(clock=Clock(650,null,ClockKind.REPLAY_OUTER_UI))))
        assertEquals(listOf(Action.KEEP,Action.SKIP_DUPLICATE),decide(a.copy(clock=null),b.copy(clock=null)))
    }
    @Test fun sameMinuteAndDifferentBo3NeverSkip() {
        assertEquals(listOf(Action.KEEP,Action.KEEP_AMBIGUOUS),decide(c("a",0),c("b",60_000_000,"B")))
        assertEquals(listOf(Action.KEEP,Action.KEEP_AMBIGUOUS),decide(c("a",0),c("b",60_000_000,clock=Clock(500,2,ClockKind.ORIGINAL_CAPTURE))))
        assertEquals(listOf(Action.KEEP,Action.KEEP_AMBIGUOUS),decide(c("a",0),c("b",60_000_000,clock=Clock(501,1,ClockKind.ORIGINAL_CAPTURE))))
    }
    @Test fun partialFastReencodedUnverifiedAndContextOverlapKeepBoth() {
        val a=c("a",0);val b=c("b",60_000_000)
        val altered=b.copy(anchors=b.anchors.mapIndexed{i,x->if(i==3)x.copy(visual=h("crop"))else x})
        val fast=b.copy(toUs=b.fromUs+35_000_000)
        for(x in listOf(b.copy(completeBounds=false),b.copy(fingerprintVerified=false),altered,fast,b.copy(fromUs=10_000_000,toUs=38_000_000))) {
            assertEquals(Action.KEEP_AMBIGUOUS,BattleReplayDedup.decide(listOf(a,x)).last().action)
        }
    }
    @Test fun staticAndClockOnlyNoAutoSkip() {
        val a=c("a",0);val b=c("b",60_000_000)
        for(x in listOf(a.copy(anchors=emptyList()),a.copy(anchors=a.anchors.map{it.copy(state=h("same"))}),a.copy(sourceVerified=false))) {
            assertEquals(Action.KEEP_AMBIGUOUS,BattleReplayDedup.decide(listOf(x,b)).last().action)
        }
    }
    @Test fun exactSourceRangeAndOverlapDifferent() {
        val a=c("a",0)
        assertEquals(Action.SKIP_DUPLICATE,BattleReplayDedup.decide(listOf(a,a.copy(id="b"))).last().action)
        assertEquals(Action.KEEP_AMBIGUOUS,BattleReplayDedup.decide(listOf(a,a.copy(id="b",toUs=a.toUs+1))).last().action)
        assertThrows(IllegalArgumentException::class.java){BattleReplayDedup.decide(listOf(a,a.copy(id="b",sourceSha="b".repeat(64))))}
    }
    @Test fun boundedMetadataBenchmark() {
        val each=(0 until 500).map{i->c("m$i",i*40_000_000L,"unique-$i",null)}
        val duplicates=each.mapIndexed{i,x->x.copy(id="r$i",fromUs=x.fromUs+21_000_000_000L,toUs=x.toUs+21_000_000_000L)}
        val start=System.nanoTime()
        val result=BattleReplayDedup.decide(each+duplicates)
        val elapsed=(System.nanoTime()-start)/1e6
        println("PERF synthetic metadata candidates=1000 anchors=8000 ms=$elapsed skip=${result.count{it.action==Action.SKIP_DUPLICATE}}")
        assertEquals(500,result.count{it.action==Action.SKIP_DUPLICATE})
        assertEquals(500,result.count{it.action==Action.KEEP})
    }
}
