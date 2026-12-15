package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Box
import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Card
import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Scene
import org.junit.Assert.*
import org.junit.Test

class GoSendConfirmedSearchTest {
    private val button = Box(970, 1400, 1120, 1520)
    private val anchor = Box(240, 730, 350, 820)
    private val oldIme = listOf(20, 20, 7, 7, 20, 20, 7, 20)
    private val closed = listOf(18, 12, 19, 8, 19, 10, 18, 19)

    private fun results(at: Long, cp: Int? = 516, label: String = "マリル") =
        GoSendWorkflow.Observation(
            Scene(list = true, width = 1220, height = 2712, visualCount = 1,
                cards = listOf(Card(cp, anchor, label))),
            firstActionableCard = anchor, searchSignature = closed, capturedAt = at,
            singlePageCount = 1, visibleCardCount = 1,
        )

    @Test fun nativeOkUsesTwoExistingClosedFramesAndReanchorsOnlyOnce() {
        var taps = 0
        val ok = GoBottomSearchConfirm.Action({ 3_000L }) { taps++; true }
        val transition = GoSendConfirmedSearch()
        assertEquals(GoBottomSearchConfirm.State.PENDING, ok.advance(button, true, 2_510))
        assertEquals(GoBottomSearchConfirm.State.PENDING, ok.advance(null, true, 2_510))
        assertFalse(ok.hasFirstClearAt(2_510))
        assertEquals(GoBottomSearchConfirm.State.PENDING, ok.advance(null, true, 4_132))
        assertTrue(ok.hasFirstClearAt(4_132))
        transition.onPendingClear(results(4_132))
        assertEquals(GoBottomSearchConfirm.State.CONFIRMED, ok.advance(null, true, 5_156))
        val verified = results(5_156)
        transition.onConfirmed(verified)
        assertFalse(decision(false).active)
        assertEquals("confirmed_native_ok_same_results", decision(transition.takeVerifiedFrame(verified)).reason)
        assertFalse(transition.takeVerifiedFrame(verified))
        assertEquals(1, taps)
    }

    @Test fun noUseWithoutEarlierClearOrOnAnotherFrame() {
        val earlierMissing = GoSendConfirmedSearch()
        earlierMissing.onConfirmed(results(5_156))
        assertFalse(earlierMissing.takeVerifiedFrame(results(5_156)))
        val tracked = GoSendConfirmedSearch()
        tracked.onPendingClear(results(4_132))
        tracked.onConfirmed(results(5_156))
        assertFalse(tracked.takeVerifiedFrame(results(5_400)))
        assertFalse(tracked.takeVerifiedFrame(results(5_156)))
    }

    @Test fun frameMustBeCompleteDistinctAndNonempty() {
        val a = results(4_132)
        val bad = listOf(
            results(5_156).copy(scene = a.scene.copy(keyboard = true)),
            results(5_156).copy(scene = a.scene.copy(tagList = true)),
            results(5_156).copy(scene = a.scene.copy(selectedCount = 1)),
            results(5_156).copy(scene = a.scene.copy(count = 2)),
            results(5_156).copy(singlePageCount = null),
            results(5_156).copy(visibleCardCount = 2),
            results(5_156).copy(firstActionableCard = null),
            results(5_156).copy(emptyResults = true),
            results(5_156).copy(bottomConfirm = button),
            results(5_156).copy(searchSignature = oldIme),
            results(5_156, cp = null),
            results(5_156, label = ""),
            results(5_156, cp = 517),
            results(5_156, label = "ピカチュウ"),
            results(5_156).copy(scene = a.scene.copy(cards = listOf(Card(516, Box(650, 730, 760, 820), "マリル")))),
            results(4_132),
        )
        for (candidate in bad) {
            val proof = GoSendConfirmedSearch()
            proof.onPendingClear(a)
            proof.onConfirmed(candidate)
            assertFalse(proof.takeVerifiedFrame(candidate))
        }
        val duplicate = a.copy(scene = a.scene.copy(count = 2, cards = a.scene.cards + a.scene.cards),
            singlePageCount = 2, visibleCardCount = 2)
        val proof = GoSendConfirmedSearch()
        proof.onPendingClear(duplicate)
        proof.onConfirmed(duplicate.copy(capturedAt = 5_156))
        assertFalse(proof.takeVerifiedFrame(duplicate.copy(capturedAt = 5_156)))
    }

    @Test fun noWaitForAReplacementFirstClearAndNoScopeBypass() {
        val proof = GoSendConfirmedSearch()
        proof.onPendingClear(null)
        proof.onPendingClear(results(4_132))
        proof.onConfirmed(results(5_156))
        assertFalse(proof.takeVerifiedFrame(results(5_156)))
        assertFalse(decision(true, scopeValid = false).active)
        assertFalse(decision(true, searchConfirmed = false).active)
        assertFalse(decision(true, keyboardClosed = false).active)
    }

    private fun decision(refresh: Boolean, scopeValid: Boolean = true,
        searchConfirmed: Boolean = true, keyboardClosed: Boolean = true) = GoCleanupSearchGuard.evaluate(
        scopeValid = scopeValid, resultsList = true, keyboardClosed = keyboardClosed,
        headerMatchesQuery = false, searchConfirmed = searchConfirmed, emptyConfirmed = false,
        sceneCountPresent = false, previousSignature = oldIme, currentSignature = closed,
        confirmedSendRefresh = refresh,
    )
}
