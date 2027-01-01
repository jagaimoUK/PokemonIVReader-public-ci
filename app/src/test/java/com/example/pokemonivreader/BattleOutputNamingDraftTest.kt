package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test
class BattleOutputNamingDraftTest{
    private val a=BattleOutputNamingDraft.Target("a","a",0L,1000L,BattleOutputNameCandidate.OutputKind.VIDEO)
    private val b=BattleOutputNamingDraft.Target("b","b",2000L,3000L,BattleOutputNameCandidate.OutputKind.VIDEO,partial=true)
    private val draft=BattleOutputNamingDraft(date="2027-01-02",hour="18",mode=BattleOutputNameCandidate.Mode.GBL)
    @Test fun sourceChoicesAndUnknownRequireExplicitInput(){
        assertNull(BattleOutputNamingDraft().confirmed(listOf(a)))
        assertNull(draft.confirmed(listOf(a)))
        val names=draft.copy(unknownNames=setOf("a")).confirmed(listOf(a))!!
        assertTrue(names["a"]!!.stem.endsWith("相手未確認"))
    }
    @Test fun physicalSelectedFilesEachRetainNameEvenMultiple(){
        val names=draft.copy(names=mapOf("a" to "架空A","b" to "架空B")).confirmed(listOf(a,b))!!
        assertTrue(names["a"]!!.stem.contains("架空A"))
        assertTrue(names["b"]!!.stem.contains("架空B_部分"))
        assertTrue(names.values.none{it.stem.contains("2試合")})
    }
    @Test fun verifiedGroupReuseAndSavedReceiptNeedsNoNaming(){
        val same=a.copy(id="c",nameKey="a",fromUs=3000L,toUs=4000L)
        val names=draft.copy(names=mapOf("a" to "架空A")).confirmed(listOf(a,same))!!
        assertEquals(names["a"],names["c"])
        assertTrue(BattleOutputNamingDraft().confirmed(listOf(a.copy(alreadySaved=true)))!!.isEmpty())
    }
    @Test fun legacyAndNewReviewReceiptsAreBothAllowedButArbitraryNamesRejected(){
        assertTrue(BattleOutputNameCandidate.isReviewReceiptName("GO-battle-review-00000000-0000-0000-0000-000000000001.json"))
        assertFalse(BattleOutputNameCandidate.isReviewReceiptName("../GO-battle-review-00000000-0000-0000-0000-000000000001.json"))
        val ready=draft.copy(unknownNames=setOf("a")).confirmed(listOf(a.copy(kind=BattleOutputNameCandidate.OutputKind.REVIEW)))!!.values.single()
        val allocated=BattleOutputNameCandidate.allocate(ready,java.util.UUID(0,1),true)
        assertTrue(BattleOutputNameCandidate.isReviewReceiptName(allocated.finalName))
        assertFalse(BattleOutputNameCandidate.isReviewReceiptName(allocated.pendingName!!))
        assertTrue(BattleOutputNameCandidate.samePreview(allocated,ready))
    }
    @Test fun previousApprovedNameIsShownOnRetryEvenIfDraftChanged(){
        val old=draft.copy(names=mapOf("a" to "架空A")).confirmed(listOf(a))!!.values.single()
        val changed=draft.copy(names=mapOf("a" to "架空B"))
        assertEquals(old,changed.confirmed(listOf(a.copy(priorApprovedName=old)))!!["a"])
    }
    @Test fun clearingVerifiedDisplayNameDoesNotSilentlyReuseIt(){
        val confirmed=a.copy(verifiedName="架空A")
        assertNotNull(draft.confirmed(listOf(confirmed)))
        assertNull(draft.copy(names=mapOf("a" to "")).confirmed(listOf(confirmed)))
    }
}
