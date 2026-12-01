package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.*
import org.junit.Test

class GoInputRecoveryTest {
    @Test fun anOpenEditorWithoutSearchActionNeedsVisibleSearchEvidence() {
        fun allowed(visible: Boolean, rename: Boolean = false, foreground: Boolean = true) =
            GoEditorGate.allow(foreground, true, true, true, false, false, true, rename, visibleTarget = visible)
        assertFalse(allowed(false))
        assertTrue(allowed(true))
        assertFalse(allowed(true, rename = true))
        assertFalse(allowed(true, foreground = false))
    }
    @Test fun acceptedPencilGestureDoesNotEndRetriesBeforeEditorAppears() {
        val retries = GoTriggerRetry()
        assertTrue(retries.begin(0,false));assertFalse(retries.begin(100,false))
        retries.complete(100);assertFalse(retries.begin(549,false))
        assertTrue(retries.begin(550,false));retries.complete(600)
        assertFalse(retries.begin(1100,true)) // Actual keyboard, not gesture delivery, completes opening.
        assertTrue(retries.begin(1100,false));retries.complete(1200)
        assertTrue(retries.begin(1650,false));retries.complete(1700)
        assertFalse(retries.begin(3000,false))
    }
    @Test fun acceptedNodeDelaysImageFallbackAndCannotCompeteWithAnInFlightTap() {
        val retries = GoTriggerRetry()
        var nodeClicks = 0
        assertTrue(retries.tryNode(0) { nodeClicks++; true })
        assertFalse(retries.begin(449, false))
        assertTrue(retries.begin(450, false))
        assertFalse(retries.tryNode(500) { nodeClicks++; true })
        assertFalse(retries.begin(600, false))
        retries.complete(700)
        assertFalse(retries.begin(1149, false))
        assertTrue(retries.begin(1150, false))
        assertEquals(1, nodeClicks)
    }
    @Test fun rejectedNodeAllowsImmediateImageFallback() {
        val retries = GoTriggerRetry()
        assertFalse(retries.tryNode(100) { false })
        assertTrue(retries.begin(100, false))
    }
}
