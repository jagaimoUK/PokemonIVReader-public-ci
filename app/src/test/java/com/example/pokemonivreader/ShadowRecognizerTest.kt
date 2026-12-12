package com.example.pokemonivreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowRecognizerTest {
    @Test fun appraisalPurifyActionRemainsPositiveShadowEvidence() {
        val purify = ShadowRecognizer.hasPurifyAction("リトレーン 3000")
        assertTrue(purify)
        assertFalse(ShadowRecognizer.hasPurifyAction("リトレーン済み"))
        val result = ShadowRecognizer.decide(ShadowRecognizer.Mode.AUTO, purify, emptyList())
        assertEquals(ShadowRecognizer.State.SHADOW, result.state)
    }

    @Test fun boxAutoAcceptsSingleUsableCandidateWithoutOpposingEvidence() {
        val candidate = ShadowRecognizer.Evidence(true, "candidate", usable = true)
        val normal = ShadowRecognizer.Evidence(false, "normal", normalEvidence = true, usable = true)
        val samples = listOf(candidate)
        val mode = ShadowRecognizer.Mode.AUTO
        val original = ShadowRecognizer.decide(mode, false, samples)
        assertEquals(ShadowRecognizer.State.UNKNOWN, original.state)
        val resolved = ShadowRecognizer.decideBoxCapture(mode, original, null, false, samples)
        assertEquals(ShadowRecognizer.State.SHADOW, resolved.state)
        assertEquals("box_aura_candidate", resolved.method)
        for (blocked in listOf(listOf(candidate, normal), listOf(candidate.copy(usable = false)), emptyList())) {
            assertEquals(ShadowRecognizer.State.UNKNOWN,
                ShadowRecognizer.decideBoxCapture(mode, original, null, false, blocked).state)
        }
        for (badge in listOf(ShadowRecognizer.BoxEvidence.CONFLICT, ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT)) {
            assertEquals(ShadowRecognizer.State.UNKNOWN,
                ShadowRecognizer.decideBoxCapture(mode, original, badge, false, samples).state)
        }
        assertEquals(ShadowRecognizer.State.PURIFIED,
            ShadowRecognizer.decideBoxCapture(mode, original, ShadowRecognizer.BoxEvidence.PURIFIED, false, samples).state)
        assertEquals(ShadowRecognizer.State.SHADOW,
            ShadowRecognizer.decideBoxCapture(mode, original, ShadowRecognizer.BoxEvidence.SHADOW, false, listOf(normal)).state)
        val fixed = ShadowRecognizer.decide(ShadowRecognizer.Mode.NORMAL_ONLY, false, samples)
        assertEquals(ShadowRecognizer.State.NORMAL,
            ShadowRecognizer.decideBoxCapture(ShadowRecognizer.Mode.NORMAL_ONLY, fixed, null, false, samples).state)
    }

    @Test fun appraisalWithNoPositiveEvidenceRemainsUnknown() {
        val result = ShadowRecognizer.decide(ShadowRecognizer.Mode.AUTO, false, emptyList())
        assertEquals(ShadowRecognizer.State.UNKNOWN, result.state)
    }
}
