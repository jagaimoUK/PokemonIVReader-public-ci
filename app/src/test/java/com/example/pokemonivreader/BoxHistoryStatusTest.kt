package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BoxHistoryStatusTest {
    private val mode = ShadowRecognizer.Mode.AUTO
    private fun detail(state: ShadowRecognizer.State) = ShadowRecognizer.Decision(state, "fixture", "")
    private fun classify(state: ShadowRecognizer.State, vararg badges: BoxSlotStatus) =
        ShadowRecognizer.withBoxStatus(detail(state), mode, BoxSlotStatus.Observation(500, badges.toSet()).appraisalMarkers(500)).state

    @Test fun positiveBadgeKeepsPurifiedDistinctButAbsenceDoesNotDeclareNormal() {
        assertEquals(ShadowRecognizer.State.PURIFIED, classify(ShadowRecognizer.State.NORMAL, BoxSlotStatus.PURIFIED))
        assertEquals(ShadowRecognizer.State.SHADOW, classify(ShadowRecognizer.State.UNKNOWN, BoxSlotStatus.SHADOW))
        assertEquals(ShadowRecognizer.State.NORMAL, classify(ShadowRecognizer.State.NORMAL))
        assertNull(ShadowRecognizer.State.NORMAL.transferStatus)
        assertEquals("normal", ShadowRecognizer.State.NORMAL_CONFIRMED.transferStatus)
        assertEquals("purified", ShadowRecognizer.State.PURIFIED.transferStatus)
    }

    @Test fun conflictingEvidenceAndAmbiguousCpAreNotAssignedToAnotherIndividual() {
        assertEquals(ShadowRecognizer.State.UNKNOWN, classify(ShadowRecognizer.State.SHADOW, BoxSlotStatus.PURIFIED))
        assertEquals(ShadowRecognizer.State.UNKNOWN, classify(ShadowRecognizer.State.UNKNOWN, BoxSlotStatus.PURIFIED, BoxSlotStatus.SHADOW))
        val proof = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.PURIFIED))
        assertEquals(proof, BoxSlotStatus.forReverseCapture(proof, listOf(500, 501, 502), 0))
        assertNull(BoxSlotStatus.forReverseCapture(proof, listOf(500, 500, 502), 0))
        assertNull(BoxSlotStatus.forReverseCapture(proof, listOf(500, 501, 502), 1))
        assertNull(BoxSlotStatus.forReverseCapture(proof, listOf(null, 501, 502), 0))
        assertTrue(proof.appraisalMarkers(501).isEmpty())
        assertEquals(setOf(ShadowRecognizer.State.PURIFIED), proof.appraisalMarkers(500))
    }

    @Test fun transferAndSearchUseAnExplicitStatusOnlyWhenKnown() {
        val normal = AutoIvRecords.Row("キバニア", 500, 1, 2, 3, emptyList(), emptyList(), "", "",
            shadow = ShadowRecognizer.State.NORMAL_CONFIRMED, ready = true, sourceId = "carvanha")
        val text = AutoIvRecords.prompt(listOf(normal, normal.copy(shadow = ShadowRecognizer.State.PURIFIED),
            normal.copy(shadow = ShadowRecognizer.State.SHADOW), normal.copy(shadow = ShadowRecognizer.State.UNKNOWN)))
        assertTrue(text.contains("CP500 | carvanha | normal"))
        assertTrue(text.contains("CP500 | carvanha | purified"))
        assertTrue(text.contains("CP500 | carvanha_shadow"))
        assertEquals(3, text.lines().count { "CP500" in it })
        assertTrue(ReaderTallest.candidateSearch(318, 500, 1, 2, 3, false, emptyList(), "purified")!!.contains("&purified&"))
        assertTrue(ReaderTallest.candidateSearch(318, 500, 1, 2, 3, false, emptyList(), "normal")!!.contains("&!shadow&!purified&"))
    }
}
