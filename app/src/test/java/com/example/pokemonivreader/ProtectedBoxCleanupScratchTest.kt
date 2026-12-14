package com.example.pokemonivreader

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ProtectedBoxCleanupScratchTest {
    @Test fun archiveRestartSeparatesUnknownSameCpFromOtherSpecies() {
        val context = RuntimeEnvironment.getApplication()
        val store = ReaderAutomationStore(context)
        store.beginReading(protectedBox = true)
        val generation = store.protectedBoxGeneration()!!
        val box = BoxReverseCheckpoint(context)
        val first = BoxProvisionalCapture.Row(1, 501, "pending-a", 318)
        val second = BoxProvisionalCapture.Row(2, 501, "pending-b", 318)
        val coverage = BoxProvisionalCapture.Receipt(store.batchId, generation, listOf(first, second))
        val state = BoxReverseCheckpoint.State(listOf(700,501,501), -1, 3,
            collectingCps = true, readSlots = setOf(0,1,2),
            savedRecords = mapOf(0 to BoxReverseAutoScan.SavedSlotRecord(700,"known")))
        assertTrue(box.saveCompletedReview(state,coverage))
        assertNull(BoxReverseCheckpoint(context).loadCompletedLocalCoverage(store.batchId,"stale"))
        val fresh = BoxReverseCheckpoint(context).loadCompletedLocalCoverage(store.batchId,generation)!!
        val request = store.prepare("synthetic fixture",fresh)
        val result = JSONObject().put("format","pokemoniv-automation-v1")
            .put("nonce",request.first).put("digest",request.second)
            .put("keep",JSONObject().put("format","pokemoniv-overlay-v2").put("items",JSONArray()))
            .put("discard",JSONArray().put("318&1attack&1defense&1hp&cp501").put("319&1attack&1defense&1hp&cp501"))
        assertTrue(ReaderAutomationStore(context).accept(result.toString()))
        val restarted = ReaderAutomationStore(context)
        val history = listOf(first,second).associate { it.id to BoxProvisionalCapture.History(it.cp,it.dex,ShadowRecognizer.State.UNKNOWN) }
        assertEquals(setOf("pending-a","pending-b"),restarted.localProvisionalIds())
        assertEquals(true,restarted.localBoxScopeHeld(318,history))
        assertEquals(false,restarted.localBoxScopeHeld(319,history))
        assertNull(restarted.localBoxScopeHeld(319,history - "pending-b"))
        val reasons = restarted.discards().map { query ->
            com.example.pokemonivreader.overlayqueue.readerBoxHoldMessage(
                restarted.localBoxScopeHeld(query.substringBefore('&').toInt(), history)
            )
        }
        assertNotNull(reasons.first())
        assertNull(reasons.last())
        assertEquals(com.example.pokemonivreader.overlayqueue.BOX_DISCARD_PROOF_MISSING,
            com.example.pokemonivreader.overlayqueue.readerBoxHoldMessage(
                restarted.localBoxScopeHeld(319,history - "pending-b")
            ))
        assertEquals(2,restarted.discards().size)
    }

    @Test fun newProtectedRequestWithoutArchiveDoesNotLookLegacyAfterRestart() {
        val context = RuntimeEnvironment.getApplication()
        val store = ReaderAutomationStore(context)
        store.beginReading(protectedBox = true)
        store.prepare("synthetic fixture")
        assertTrue(ReaderAutomationStore(context).hasProtectedBoxOrigin())
        assertNull(ReaderAutomationStore(context).localProvisionalIds())
        store.beginReading()
        assertFalse(ReaderAutomationStore(context).hasProtectedBoxOrigin())
    }

    @Test fun allExplicitKnownRequiresSealedCompleteArchiveAndExactCurrentStates() {
        val context = RuntimeEnvironment.getApplication()
        val store = ReaderAutomationStore(context)
        store.beginReading(protectedBox = true)
        val generation = store.protectedBoxGeneration()!!
        val row1 = BoxProvisionalCapture.Row(0,501,"known-n",318,ShadowRecognizer.State.NORMAL_CONFIRMED)
        val row2 = BoxProvisionalCapture.Row(1,502,"known-r",318,ShadowRecognizer.State.PURIFIED)
        val box = BoxReverseCheckpoint(context)
        val state = BoxReverseCheckpoint.State(listOf(501,502),-1,2,collectingCps=true,readSlots=setOf(0,1),
            savedRecords = mapOf(0 to BoxReverseAutoScan.SavedSlotRecord(501,"known-n"),
                                 1 to BoxReverseAutoScan.SavedSlotRecord(502,"known-r")))
        val receipt = BoxProvisionalCapture.Receipt(store.batchId,generation,listOf(row1,row2))
        assertTrue(box.saveCompletedReview(state,receipt.copy(rows=listOf(row1))))
        assertNull(box.loadCompletedLocalCoverage(store.batchId,generation))
        assertTrue(box.saveCompletedReview(state,receipt))
        val persisted = BoxReverseCheckpoint(context).loadCompletedLocalCoverage(store.batchId,generation)!!
        val request = store.prepare("synthetic known-only", persisted)
        val result = JSONObject().put("format","pokemoniv-automation-v1").put("nonce",request.first)
            .put("digest",request.second)
            .put("keep",JSONObject().put("format","pokemoniv-overlay-v2").put("items",JSONArray()))
            .put("discard",JSONArray().put("318&1attack&1defense&1hp&cp501"))
        assertTrue(ReaderAutomationStore(context).accept(result.toString()))
        val restarted = ReaderAutomationStore(context)
        val history = mapOf("known-n" to BoxProvisionalCapture.History(501,318,ShadowRecognizer.State.NORMAL_CONFIRMED),
            "known-r" to BoxProvisionalCapture.History(502,318,ShadowRecognizer.State.PURIFIED))
        assertEquals(BoxCleanupReceipt.Proof.VerifiedEmpty,restarted.localBoxProof(history))
        assertEquals(false,restarted.localBoxScopeHeld(318,history))
        val stale = history + ("known-r" to history.getValue("known-r").copy(state=ShadowRecognizer.State.UNKNOWN))
        assertNull(restarted.localBoxScopeHeld(318,stale))
        val changed = history + ("known-r" to history.getValue("known-r").copy(state=ShadowRecognizer.State.SHADOW))
        assertNull(restarted.localBoxScopeHeld(318,changed))
        assertNull(restarted.localBoxScopeHeld(318,history-"known-r"))
        restarted.prepare("synthetic incomplete resume")
        assertTrue(restarted.hasProtectedBoxOrigin())
        assertNull(restarted.localBoxScopeHeld(318,history))
    }

    @Test fun sharedControllerAdmissionIsDryForMissingProofAndStaleManualSelection() {
        val hold = com.example.pokemonivreader.overlayqueue.BOX_DISCARD_PROOF_MISSING
        val notices = mutableListOf<String>()
        var auto = 0
        var manual = 0
        fun allow(reason: String?, effect: () -> Unit) =
            com.example.pokemonivreader.overlayqueue.admitProtectedBoxDiscard(reason,
                onHeld = { notices += it }, onAllowed = effect)
        // The controller's automatic predicate cannot reach its requester for this row.
        if (allow(hold) {}) auto++
        if (allow(null) {}) auto++
        // The shown manual candidate was safe, but the actual click revalidates.
        assertTrue(allow(null) {})
        assertFalse(allow(hold) { manual++ })
        assertTrue(allow(null) { manual++ })
        assertEquals(listOf(hold,hold),notices)
        assertEquals(1,auto)
        assertEquals(1,manual)
    }
}
