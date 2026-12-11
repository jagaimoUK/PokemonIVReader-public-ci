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

    @Test fun appraisalWithNoPositiveEvidenceRemainsUnknown() {
        val result = ShadowRecognizer.decide(ShadowRecognizer.Mode.AUTO, false, emptyList())
        assertEquals(ShadowRecognizer.State.UNKNOWN, result.state)
    }
}
