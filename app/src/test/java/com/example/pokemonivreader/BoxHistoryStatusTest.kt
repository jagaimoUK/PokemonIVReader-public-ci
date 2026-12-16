package com.example.pokemonivreader

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxHistoryStatusTest {
    private val normalMode = ShadowRecognizer.Mode.NORMAL_ONLY
    private val shadowMode = ShadowRecognizer.Mode.SHADOW_ONLY

    private fun classify(
        badge: ShadowRecognizer.BoxEvidence?,
        mode: ShadowRecognizer.Mode = normalMode,
        purifyAction: Boolean = false,
        samples: List<ShadowRecognizer.Evidence> = emptyList(),
    ): ShadowRecognizer.Decision {
        val existing = ReaderShadowControls.decide(mode, purifyAction, samples)
        return ShadowRecognizer.withBoxStatus(existing, badge, purifyAction)
    }

    @Test fun positiveBadgesOverrideFixedModesButAbsenceDoesNotDeclareNormal() {
        for (mode in ShadowRecognizer.Mode.entries) {
            assertEquals(ShadowRecognizer.State.PURIFIED, classify(ShadowRecognizer.BoxEvidence.PURIFIED, mode).state)
            assertEquals(ShadowRecognizer.State.SHADOW, classify(ShadowRecognizer.BoxEvidence.SHADOW, mode).state)
            val legacy = ReaderShadowControls.decide(mode, false, emptyList())
            assertEquals(legacy, classify(null, mode))
        }
        assertEquals(ShadowRecognizer.State.NORMAL, classify(null).state)
        assertNull(ShadowRecognizer.State.NORMAL.transferStatus)
    }

    @Test fun conflictingEvidenceAndAmbiguousCpAreNotAssignedToAnotherIndividual() {
        for (mode in ShadowRecognizer.Mode.entries) {
            assertEquals(ShadowRecognizer.State.UNKNOWN, classify(ShadowRecognizer.BoxEvidence.PURIFIED, mode, purifyAction = true).state)
            assertEquals(ShadowRecognizer.State.UNKNOWN, classify(ShadowRecognizer.BoxEvidence.CONFLICT, mode).state)
            assertEquals(ShadowRecognizer.State.UNKNOWN, classify(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT, mode).state)
            assertEquals(ShadowRecognizer.State.SHADOW,
                classify(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT, mode, purifyAction = true).state)
        }
        val observedNormal = List(3) { ShadowRecognizer.Evidence(false, "", normalEvidence = true, usable = true) }
        assertEquals(ShadowRecognizer.State.SHADOW,
            classify(ShadowRecognizer.BoxEvidence.SHADOW, ShadowRecognizer.Mode.AUTO, samples = observedNormal).state)
        val proof = mapOf(0 to BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.PURIFIED)))
        assertEquals(ShadowRecognizer.BoxEvidence.PURIFIED, BoxSlotStatus.forReverseCapture(proof, listOf(500, 501, 502), 0))
        for (index in 0..1) {
            assertEquals(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT,
                BoxSlotStatus.forReverseCapture(proof, listOf(500, 500, 502), index, positionVerified = false))
        }
        val mixed = proof + (1 to BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW)))
        assertEquals(ShadowRecognizer.BoxEvidence.PURIFIED,
            BoxSlotStatus.forReverseCapture(mixed, listOf(500, 500, 500), 0, true))
        assertEquals(ShadowRecognizer.BoxEvidence.SHADOW,
            BoxSlotStatus.forReverseCapture(mixed, listOf(500, 500, 500), 1, true))
        assertNull(BoxSlotStatus.forReverseCapture(mixed, listOf(500, 500, 500), 2, true))
        assertNull(BoxSlotStatus.forReverseCapture(proof, listOf(500, 501, 502), 1))
        assertNull(BoxSlotStatus.forReverseCapture(proof, listOf(502, 500, 500), 1))
        assertNull(BoxSlotStatus.forReverseCapture(proof, listOf(null, 501, 502), 0))
    }

    @Test fun reopenedDuplicateCpNeedsFreshEvidenceForThatSlot() {
        val cps = listOf(500, 500, 900)
        val old = mapOf(0 to BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW)),
            2 to BoxSlotStatus.Observation(900, setOf(BoxSlotStatus.PURIFIED)))
        val reopened = BoxSlotStatus.duplicateBadgeCps(cps, old)
        assertEquals(setOf(500), reopened)
        for (index in 0..1) assertEquals(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT,
            BoxSlotStatus.forReverseCapture(old, cps, index, true, reopened))
        val moved = old + (1 to BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW)))
        assertEquals(ShadowRecognizer.BoxEvidence.SHADOW,
            BoxSlotStatus.forReverseCapture(moved, cps, 1, true, reopened, mapOf(1 to 500)))
        assertEquals(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT,
            BoxSlotStatus.forReverseCapture(moved, cps, 0, true, reopened, mapOf(1 to 500)))
        assertEquals(ShadowRecognizer.BoxEvidence.PURIFIED,
            BoxSlotStatus.forReverseCapture(old, cps, 2, true, reopened))
    }

    @Test fun recollectingOneBadgeDoesNotResolveStoredConflictForSavedHistory() {
        val shadow = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW))
        val purified = shadow.copy(evidence = setOf(BoxSlotStatus.PURIFIED))
        val conflict = shadow.withEarlier(purified)
        assertEquals(ShadowRecognizer.BoxEvidence.CONFLICT, conflict.badge())
        assertNull(BoxSlotStatus.savedStatusRefresh(500, conflict, shadow))
        assertNull(BoxSlotStatus.savedStatusRefresh(500, conflict, purified))
        assertNull(BoxSlotStatus.savedStatusRefresh(500, shadow, purified))
        assertNull(BoxSlotStatus.savedStatusRefresh(500, shadow.copy(manualStatus = BoxSlotStatus.NORMAL), shadow))
        assertNull(BoxSlotStatus.savedStatusRefresh(500, null, shadow.copy(cp = 501)))
        assertNull(BoxSlotStatus.savedStatusRefresh(500, null, conflict))
        assertNull(BoxSlotStatus.savedStatusRefresh(500, shadow, null))
        assertEquals(BoxSlotStatus.SHADOW, BoxSlotStatus.savedStatusRefresh(500, shadow, shadow))
        assertEquals(BoxSlotStatus.PURIFIED, BoxSlotStatus.savedStatusRefresh(500, null, purified))
    }

    @Test fun mixedBoxDecisionsSurviveHistoryReloadAndUseExistingTransferAndSearchContracts() {
        val context = RuntimeEnvironment.getApplication()
        val captures = listOf(
            Triple("unmarked", 500, classify(null)),
            Triple("shadow", 501, classify(ShadowRecognizer.BoxEvidence.SHADOW)),
            Triple("purified", 502, classify(ShadowRecognizer.BoxEvidence.PURIFIED)),
            Triple("ambiguous-one", 503, classify(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT)),
            Triple("ambiguous-two", 503, classify(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT)),
        )
        for ((id, cp, decision) in captures) {
            val record = JSONObject().put("recordId", id).put("sourceId", "carvanha").put("source", "キバニア")
                .put("cp", cp).put("attack", 1).put("defense", 2).put("hp", 3).put("ivReliable", true)
                .put("shadowState", decision.state.name).put("shadowMethod", decision.method)
            assertTrue(AutoIvRecords.save(context, id, record, insert = true))
        }
        val history = AutoIvRecords.load(context).associateBy { it.recordId }
        assertEquals(captures.associate { (id, _, decision) -> id to decision.state }, history.mapValues { it.value.shadow })
        val text = AutoIvRecords.prompt(history.values.toList())
        assertTrue(text.lineSequence().any { it.endsWith("CP500 | carvanha") })
        assertTrue(text.contains("CP501 | carvanha_shadow"))
        assertTrue(text.contains("CP502 | carvanha | purified"))
        assertFalse(text.contains("CP503"))
        for ((id, condition) in mapOf("unmarked" to "&!shadow&", "shadow" to "&shadow&", "purified" to "&purified&")) {
            val row = history.getValue(id)
            val query = ReaderTallest.candidateSearch(318, row.cp, row.a, row.d, row.h,
                row.shadow == ShadowRecognizer.State.SHADOW, emptyList(), row.shadow.transferStatus)
            assertTrue(query.orEmpty().contains(condition))
        }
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
