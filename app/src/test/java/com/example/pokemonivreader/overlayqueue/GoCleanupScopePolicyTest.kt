package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.*
import org.junit.Test

class GoCleanupScopePolicyTest {
    private fun check(
        visible: Boolean?,
        foreground: Boolean = true,
        editor: Boolean = false,
        input: Boolean = false,
        list: Boolean = false,
        header: Boolean = false,
    ) = GoCleanupScopePolicy.canRebind(visible, foreground, editor, input, list, header)

    @Test fun keyboardTransitionNeedsExactGOEditorOrVerifiedInputConnection() {
        assertTrue(check(true, editor = true))
        assertTrue(check(true, input = true))
        assertFalse(check(true, list = true, header = true))
        assertFalse(check(true, input = true, foreground = false))
    }

    @Test fun closedKeyboardNeedsVerifiedSearchResults() {
        assertTrue(check(false, editor = true))
        assertTrue(check(false, list = true, header = true))
        assertFalse(check(false, list = true))
        assertFalse(check(false, header = true))
        assertFalse(check(false, list = true, header = true, foreground = false))
        assertFalse(check(null, list = true, header = true))
        assertTrue(GoCleanupScopePolicy.canRebind(
            imeVisible = false,
            gameForeground = true,
            exactEditor = false,
            matchingInputConnection = false,
            searchResults = true,
            visualSearchHeader = false,
            recentBottomOkConfirmed = true,
        ))
        assertFalse(GoCleanupScopePolicy.canRebind(
            imeVisible = false,
            gameForeground = true,
            exactEditor = false,
            matchingInputConnection = false,
            searchResults = false,
            visualSearchHeader = false,
            recentBottomOkConfirmed = true,
        ))
    }

    @Test fun confirmedBottomOkAllowsAnUnclassifiedFrameButCannotAuthorizeRebindingByItself() {
        val ok = GoWorkflowPolicy.Box(270, 630, 310, 660)
        val confirmation = GoBottomSearchConfirm.Action(now = { 0L }, tap = { true })
        val transition = GoWorkflowPolicy.Scene(list = false, keyboard = false)
        assertEquals(GoBottomSearchConfirm.State.PENDING, confirmation.advance(ok, true, 1L))
        assertEquals(GoBottomSearchConfirm.State.PENDING, confirmation.advance(null, true, 2L))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(transition, confirmation.isConfirmed))

        assertEquals(GoBottomSearchConfirm.State.CONFIRMED, confirmation.advance(null, true, 3L))
        assertTrue(GoCleanupScopePolicy.canAwaitWindowRebind(transition, confirmation.isConfirmed))
        assertFalse(GoCleanupScopePolicy.canRebind(false, true, false, false, transition.list, false,
            recentBottomOkConfirmed = confirmation.isConfirmed))
        assertTrue(GoCleanupScopePolicy.canRebind(false, true, false, false, true, false,
            recentBottomOkConfirmed = confirmation.isConfirmed))
    }

    @Test fun confirmedFrameMayStillShowSearchSuggestionsWithoutAllowingAnyAction() {
        val ok = GoWorkflowPolicy.Box(270, 630, 310, 660)
        val action = GoBottomSearchConfirm.Action(now = { 0L }, tap = { true })
        val s = GoWorkflowPolicy.Scene(list = false, keyboard = false, searchSuggestions = true)
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, 1L))
        // An unavailable observation does not advance the confirmer.
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(null, true, 2L))
        val confirmed = action.advance(null, true, 3L) == GoBottomSearchConfirm.State.CONFIRMED
        assertTrue(confirmed)
        assertTrue(GoCleanupScopePolicy.canAwaitWindowRebind(s, action.isConfirmed, confirmed))
        assertFalse(GoCleanupScopePolicy.canRebind(false, true, false, false, false, false, confirmed))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(s, action.isConfirmed))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(s, false, confirmed))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(s.copy(keyboard = true), true, confirmed))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(s.copy(selectedCount = 1), true, confirmed))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(s.copy(rename = true), true, confirmed))
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(s.copy(bulkTag = ok), true, confirmed))
    }

    @Test fun confirmedBottomOkDoesNotTreatRecognizedDifferentScreensAsATransition() {
        val unclassified = GoWorkflowPolicy.Scene()
        for (scene in listOf(
            unclassified.copy(detail = true),
            unclassified.copy(rename = true),
            unclassified.copy(tagList = true),
            unclassified.copy(searchSuggestions = true),
            unclassified.copy(keyboard = true),
            unclassified.copy(selectedCount = 1),
        )) {
            assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(scene, awaitingBottomOkResults = true))
        }
        assertFalse(GoCleanupScopePolicy.canAwaitWindowRebind(null, awaitingBottomOkResults = true))
        assertTrue(GoCleanupScopePolicy.canAwaitWindowRebind(unclassified.copy(list = true), awaitingBottomOkResults = false))
    }
}
