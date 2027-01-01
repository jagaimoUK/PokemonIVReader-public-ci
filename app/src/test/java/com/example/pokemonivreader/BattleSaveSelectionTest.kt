package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test
class BattleSaveSelectionTest {
    private val rows=listOf(
        BattleSaveSelection.Row("c",0,10,BattleTrainerSaveList.Kind.COMPLETE),
        BattleSaveSelection.Row("p",20,30,BattleTrainerSaveList.Kind.PARTIAL,true),
        BattleSaveSelection.Row("skip",40,50,BattleTrainerSaveList.Kind.COMPLETE,excluded=true),
        BattleSaveSelection.Row("result",60,70,BattleTrainerSaveList.Kind.RESULT_ONLY)
    )
    @Test fun selectAllIncludesPartialAndAmbiguousButNotConfirmedDuplicateOrResultOnly(){
        assertEquals(setOf("c","p"),BattleSaveSelection.all(rows))
    }
    @Test fun togglesOnlyEligibleAndRetainsOtherSelection(){
        val a=BattleSaveSelection.toggle(emptySet(),"c",rows)
        assertEquals(setOf("c"),a)
        assertEquals(setOf("c","p"),BattleSaveSelection.toggle(a,"p",rows))
        assertEquals(a,BattleSaveSelection.toggle(a,"skip",rows))
        assertTrue(BattleSaveSelection.toggle(a,"c",rows).isEmpty())
    }
    @Test fun staleIdsCannotReachExportAndTargetsAreSourceOrder(){
        assertEquals(listOf("c","p"),BattleSaveSelection.targets(setOf("p","c","gone","skip"),rows.reversed()).map{it.id})
        assertEquals(setOf("p"),BattleSaveSelection.reconcile(setOf("c","p"),rows.drop(1)))
    }
}
