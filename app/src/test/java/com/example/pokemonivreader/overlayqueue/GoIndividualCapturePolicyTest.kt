package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.*
import org.junit.Test

class GoIndividualCapturePolicyTest {
    @Test fun legacyIsDefaultAndWindowPilotRequiresAndroid14() {
        assertFalse(GoIndividualCapturePolicy.enabled(false, 34))
        assertFalse(GoIndividualCapturePolicy.enabled(true, 33))
        assertTrue(GoIndividualCapturePolicy.enabled(true, 34))
    }

    @Test fun goFailureDoesNotInvokeLegacyAndExplicitReversionDoes() {
        val sources = mutableListOf<String>()
        val go = { sources.add("GO_WINDOW_FAILED"); Unit }
        val legacy = { sources.add("LEGACY"); Unit }
        GoIndividualCapturePolicy.route(true, go, legacy)
        assertEquals(listOf("GO_WINDOW_FAILED"), sources)
        GoIndividualCapturePolicy.route(false, go, legacy)
        assertEquals(listOf("GO_WINDOW_FAILED", "LEGACY"), sources)
    }

    @Test fun focusedBottomDialogDoesNotBecomeTheSceneAndAmbiguousGamesFailClosed() {
        val game = GoIndividualCapturePolicy.Window(7, 0, 0, 1080, 2400)
        val imeResizedGame = game.copy(bottom = 1800)
        val dialog = GoIndividualCapturePolicy.Window(9, 0, 2200, 1080, 2400)
        val small = GoIndividualCapturePolicy.Window(10, 0, 200, 640, 1500)
        assertEquals(game, GoIndividualCapturePolicy.gameWindow(listOf(dialog, game), 1080, 2400))
        assertEquals(imeResizedGame, GoIndividualCapturePolicy.gameWindow(listOf(dialog, imeResizedGame), 1080, 2400))
        assertNull(GoIndividualCapturePolicy.gameWindow(listOf(dialog, small), 1080, 2400))
        assertNull(GoIndividualCapturePolicy.gameWindow(listOf(game, game.copy(id = 11)), 1080, 2400))
        assertNull(GoIndividualCapturePolicy.gameWindow(emptyList(), 1080, 2400))
    }
}
