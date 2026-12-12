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

    @Test fun boxAutoUsesOnlyVerifiedBadgeAndDoesNotGuessFromMissingEvidence() {
        val mode = ShadowRecognizer.Mode.AUTO
        fun resolve(badge: ShadowRecognizer.BoxEvidence?, purify: Boolean = false) =
            ShadowRecognizer.decideBoxCapture(mode, badge, purify)
        assertEquals(ShadowRecognizer.State.SHADOW, resolve(ShadowRecognizer.BoxEvidence.SHADOW).state)
        assertEquals("box_shadow_badge", resolve(ShadowRecognizer.BoxEvidence.SHADOW).method)
        assertEquals(ShadowRecognizer.State.PURIFIED, resolve(ShadowRecognizer.BoxEvidence.PURIFIED).state)
        assertEquals(ShadowRecognizer.State.UNKNOWN, resolve(ShadowRecognizer.BoxEvidence.PURIFIED, true).state)
        assertEquals(ShadowRecognizer.State.UNKNOWN, resolve(ShadowRecognizer.BoxEvidence.CONFLICT).state)
        assertEquals(ShadowRecognizer.State.UNKNOWN, resolve(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT, true).state)
        assertEquals(ShadowRecognizer.State.NORMAL_CONFIRMED,
            resolve(ShadowRecognizer.BoxEvidence.MANUAL_NORMAL).state)
        assertEquals(ShadowRecognizer.State.UNKNOWN, resolve(ShadowRecognizer.BoxEvidence.MANUAL_NORMAL, true).state)
        assertEquals(ShadowRecognizer.State.UNKNOWN, resolve(null).state)
        assertEquals("box_no_badge", resolve(null).method)
        assertEquals(ShadowRecognizer.State.NORMAL,
            ShadowRecognizer.decideBoxCapture(ShadowRecognizer.Mode.NORMAL_ONLY, null, false).state)
    }

    @Test fun appraisalWithNoPositiveEvidenceRemainsUnknown() {
        val result = ShadowRecognizer.decide(ShadowRecognizer.Mode.AUTO, false, emptyList())
        assertEquals(ShadowRecognizer.State.UNKNOWN, result.state)
    }
}
