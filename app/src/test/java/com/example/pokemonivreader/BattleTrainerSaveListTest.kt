package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test
import com.example.pokemonivreader.BattleTrainerSaveList.Candidate
import com.example.pokemonivreader.BattleTrainerSaveList.Kind
import com.example.pokemonivreader.BattleTrainerSaveList.NameObservation
import com.example.pokemonivreader.BattleTrainerSaveList.NameZone
import com.example.pokemonivreader.BattleTrainerSaveList.Duplicate
import com.example.pokemonivreader.BattleTrainerSaveList.Exclusion

class BattleTrainerSaveListTest {
    private val source="a".repeat(64)
    private fun c(id:String,start:Long,name:String?,kind:Kind=Kind.COMPLETE,verifiedId:String?=null):Candidate =
        Candidate(id,source,start,start+100,kind,name?.let{listOf(NameObservation(it,start+1,NameZone.VERIFIED_OPPONENT_TRAINER_INTRO,true),
            NameObservation(it,start+2,NameZone.VERIFIED_OPPONENT_TRAINER_INTRO,true))}.orEmpty(),verifiedTrainerId=verifiedId)
    @Test fun visibleGroupsWithCountsAndUnknownRowsSeparate() {
        val a=c("one",0,"SyntheticA")
        val b=c("two",200,"SyntheticA",Kind.PARTIAL)
        val u=c("u",400,null)
        val v=c("v",600,null,Kind.PARTIAL)
        val r=BattleTrainerSaveList.build(listOf(v,b,u,a))
        assertEquals(4,r.count)
        assertEquals(listOf("SyntheticA","トレーナー不明"),r.groups.map{it.displayName})
        assertEquals(1,r.groups[0].complete);assertEquals(1,r.groups[0].partial)
        assertTrue(r.groups[0].sameDisplayNameOnly)
        assertTrue(r.groups[1].unknown)
        assertEquals(listOf("u","v"),r.groups[1].rows.map{it.id})
        assertTrue(r.groups[1].rows.none{it.identityVerified})
    }
    @Test fun nameRoiAndDistinctFramesAndConflictRequired() {
        val a=c("one",0,"SyntheticA")
        val alternatives=listOf(a.names.take(1),a.names.map{it.copy(nativePtsUs=1)},a.names.map{it.copy(zone=NameZone.OTHER_OR_UNKNOWN)},
            a.names.map{it.copy(verifiedFrame=false)},a.names+NameObservation("SyntheticB",3,NameZone.VERIFIED_OPPONENT_TRAINER_INTRO,true))
        for(n in alternatives)assertTrue(BattleTrainerSaveList.build(listOf(a.copy(names=n))).groups.single().unknown)
    }
    @Test fun sameNameDifferentVerifiedIdsNeverMergeOrInferBo3() {
        val a=c("a",0,"SameLabel",verifiedId="synthetic-identity-1")
        val b=c("b",200,"SameLabel",verifiedId="synthetic-identity-2")
        val unverified=c("c",400,"SameLabel")
        val r=BattleTrainerSaveList.build(listOf(a,b,unverified))
        assertEquals(3,r.groups.size);assertEquals(listOf(1,1,1),r.groups.map{it.count})
        assertTrue(r.groups.last().sameDisplayNameOnly)
    }
    @Test fun duplicatesExcludedAndAmbiguousRetainedResultOnlyNotMatch() {
        val a=c("a",0,"SyntheticA")
        val b=c("b",200,"SyntheticA").copy(duplicate=Duplicate.CONFIRMED_SKIP,priorId="a")
        val d=c("d",400,"SyntheticA",Kind.PARTIAL).copy(duplicate=Duplicate.AMBIGUOUS)
        val e=c("e",600,"SyntheticA",Kind.RESULT_ONLY)
        val r=BattleTrainerSaveList.build(listOf(a,b,d,e))
        assertEquals(2,r.count);assertEquals(3,r.totalRows)
        assertEquals(1,r.groups.single().resultOnly);assertEquals(1,r.groups.single().duplicatePending)
        assertEquals(listOf(Exclusion("b","a")),r.excluded)
        assertThrows(IllegalArgumentException::class.java){BattleTrainerSaveList.build(listOf(b))}
        assertThrows(IllegalArgumentException::class.java){BattleTrainerSaveList.build(listOf(a,b,e.copy(duplicate=Duplicate.CONFIRMED_SKIP,priorId="b")))}
    }
    @Test fun exactNameNotFuzzyOrCaseFoldedAndScopeIsOneSource() {
        val a=c("a",0,"SyntheticA")
        val b=c("b",200,"synthetica")
        assertEquals(2,BattleTrainerSaveList.build(listOf(a,b)).groups.size)
        assertThrows(IllegalArgumentException::class.java){BattleTrainerSaveList.build(listOf(a,b.copy(sourceSha="b".repeat(64))))}
        assertThrows(IllegalArgumentException::class.java){BattleTrainerSaveList.build(listOf(a,a))}
    }
}
