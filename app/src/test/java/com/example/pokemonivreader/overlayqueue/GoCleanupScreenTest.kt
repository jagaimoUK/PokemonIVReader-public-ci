package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Box
import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Line
import org.junit.Assert.*
import org.junit.Test

class GoCleanupScreenTest {
    private val width = 320
    private val height = 700
    private val header = Line("Pokémon", Box(90, 45, 167, 61))
    private val first = Box(26, 255, 81, 259)
    private val second = Box(135, 249, 190, 253)

    @Test fun firstCardUsesGeometryWithoutAnyIdentityOrCount() {
        val screen = GoCleanupScreen.scene(listOf(header), width, height, false)
        assertTrue(screen.list)
        assertNull(screen.count)
        assertNull(screen.cp)
        assertTrue(screen.cards.isEmpty())
        assertEquals(first.cx, GoCleanupScreen.firstCard(screen, listOf(second, first), 132)?.cx)
        assertEquals(first.cx, GoCleanupScreen.firstCard(screen, listOf(first), 132)?.cx)
        // Occluded first card (e.g. YouTube PiP or volume panel) skips to the next uncovered card.
        assertEquals(second.cx, GoCleanupScreen.firstCard(screen, listOf(second, first), 132, occluded = listOf(Box(10, 160, 100, 260)))?.cx)
        // If all cards overlap a passive/wide overlay, fall back to the top-most card instead of stalling.
        assertEquals(first.cx, GoCleanupScreen.firstCard(screen, listOf(second, first), 132, occluded = listOf(Box(0, 130, 320, 400)))?.cx)
        assertNull(GoCleanupScreen.firstCard(screen.copy(keyboard = true), listOf(first), 132))
    }

    @Test fun missingGeometryIsNotAnEmptyScreen() {
        val blank = IntArray(width * height) { 0xfff4f7f5.toInt() }
        assertTrue(GoCleanupScreen.emptyGrid(width, height, blank, 132))
        for (y in 240..300) for (x in 35..85) blank[y * width + x] = 0xff258c74.toInt()
        assertFalse(GoCleanupScreen.emptyGrid(width, height, blank, 132))
        val screen = GoCleanupScreen.scene(listOf(header, Line("No Pokémon found", Box(80, 270, 225, 290))),
            width, height, false)
        assertTrue(GoCleanupScreen.explicitEmpty(screen))
    }

    @Test fun selectionAndDetailRequireControlsWithoutReadingTheirCountsOrCp() {
        val tag = Box(30, 610, 95, 637)
        val selection = GoCleanupScreen.scene(listOf(
            Line("DESELECT ALL", Box(216, 42, 301, 62)), Line("TAG (unreadable)", tag)
        ), width, height, false)
        val selected = GoCleanupScreen.selection(selection) { null }
        assertTrue(GoCleanupScreen.allSelected(selected))
        assertEquals(tag, selected.bulkTag)
        assertNull(selected.selectedCount)

        val enCount = GoCleanupScreen.selection(
            GoCleanupScreen.scene(listOf(Line("SELECT ALL", Box(216, 42, 301, 62)), Line("TAG (7)", tag)), width, height, false)
        ) { null }
        assertEquals(7, enCount.selectedCount)
        val jaCount = GoCleanupScreen.selection(
            GoCleanupScreen.scene(listOf(Line("すべて選択", Box(216, 42, 301, 62)), Line("タグ (12)", tag)), width, height, false)
        ) { null }
        assertEquals(12, jaCount.selectedCount)

        val detail = GoCleanupScreen.scene(listOf(
            Line("123 / 123 HP", Box(110, 246, 196, 262)),
            Line("POWER UP", Box(100, 490, 209, 512)),
        ), width, height, false)
        assertTrue(detail.detail)
        assertNull(detail.cp)
        assertFalse(detail.list)

        val detailWithoutHpSlash = GoCleanupScreen.scene(listOf(
            Line("WEIGHT", Box(60, 410, 120, 430)),
            Line("STARDUST", Box(180, 460, 250, 480)),
        ), width, height, false)
        assertTrue(detailWithoutHpSlash.detail)
        assertFalse(detailWithoutHpSlash.list)
        val picker = GoCleanupScreen.scene(listOf(Line("Tag 2 Pokémon", Box(85, 58, 216, 78))),
            width, height, false)
        assertTrue(picker.tagList)
        assertNull(picker.tagPickerCount)
    }

    @Test fun searchMarkerRequiresVisibleInkAndCapturesChangeWithoutTranscribingText() {
        val pixels = FloatArray(width * height) { 246f }
        val image = GoButtonMatcher.Gray(width, height, pixels)
        val clear = Box(278, 78, 299, 100)
        assertNull(GoCleanupScreen.searchSignature(image, clear))
        for (y in 85..93) for (x in 45..55) pixels[y * width + x] = 95f
        val before = GoCleanupScreen.searchSignature(image, clear)!!
        for (y in 85..93) for (x in 120..130) pixels[y * width + x] = 95f
        val after = GoCleanupScreen.searchSignature(image, clear)!!
        assertNotEquals(before, after)
        assertFalse(GoCleanupScreen.sameSearchSignature(before, after))

        // Minor 1-bucket grayscale jitter must still be treated as consistent.
        val jittered = before.mapIndexed { i, v -> if (i % 7 == 0) v + 1 else v }
        assertTrue(GoCleanupScreen.sameSearchSignature(before, jittered))
    }

    @Test fun confirmedNativeOkRefreshesDriftingDisplayAndFirstGoWindowWithoutReadingSearchText() {
        val results = GoWorkflowPolicy.Scene(list = true, count = 3, visualCount = 3, width = width, height = height,
            cards = List(3) { GoWorkflowPolicy.Card(300 + it, Box(20 + it * 90, 200, 85 + it * 90, 310)) })
        val original = List(12) { 18 }
        val afterOk = List(12) { 9 }
        val gameWindow = List(12) { 22 }
        val proof = GoPrevConfirmedSearch(results)

        fun evaluate(before: List<Int>, after: List<Int>, refresh: Boolean, scope: Boolean = true) =
            GoCleanupSearchGuard.evaluate(scope, true, true, false, true, false, true, before, after, refresh)

        assertFalse(evaluate(original, afterOk, refresh = false).active)
        val confirmed = evaluate(original, afterOk, proof.canRefreshSignature(results, true, false))
        assertTrue(confirmed.active)
        assertEquals(afterOk, confirmed.updatedSignature)
        val switched = evaluate(afterOk, gameWindow, proof.canRefreshSignature(results, false, true))
        assertTrue(switched.active)
        assertEquals(gameWindow, switched.updatedSignature)
        assertFalse(evaluate(gameWindow, original, proof.canRefreshSignature(results, false, true)).active)
        assertFalse(evaluate(original, afterOk, refresh = true, scope = false).active)

        val changed = results.copy(cards = results.cards.map { it.copy(cp = 999) })
        val wrongResults = GoPrevConfirmedSearch(results)
        assertFalse(wrongResults.canRefreshSignature(changed, true, false))
        assertFalse(wrongResults.canRefreshSignature(results, false, true))
        val unknown = results.copy(cards = results.cards.map { it.copy(cp = null) })
        assertFalse(GoPrevConfirmedSearch(unknown).canRefreshSignature(unknown, true, false))
    }

    @Test fun searchGuardCompletesEmptyConfirmedSearchAcrossRebindSignatureChangeWhileProtectingNonEmpty() {
        val prevSig = listOf(20, 20, 7, 7, 20, 20, 7, 20)
        val driftedSig = listOf(18, 12, 19, 8, 19, 10, 18, 19)

        // Real-device sequence: input confirmed -> OK confirmed -> verified_rebind -> signature drift with 0 results.
        val emptyAllowed = GoCleanupSearchGuard.evaluate(
            scopeValid = true,
            resultsList = true,
            keyboardClosed = true,
            headerMatchesQuery = false,
            searchConfirmed = true,
            emptyConfirmed = true,
            sceneCountPresent = false,
            previousSignature = prevSig,
            currentSignature = driftedSig,
        )
        assertTrue(emptyAllowed.active)
        assertTrue(emptyAllowed.signatureChanged)
        assertEquals("signature_changed_empty_confirmed", emptyAllowed.reason)

        // Non-empty bulk tag removal must NOT allow tag modification on unverified drifted signature.
        val nonEmptyBlocked = GoCleanupSearchGuard.evaluate(
            scopeValid = true,
            resultsList = true,
            keyboardClosed = true,
            headerMatchesQuery = false,
            searchConfirmed = true,
            emptyConfirmed = false,
            sceneCountPresent = false,
            previousSignature = prevSig,
            currentSignature = driftedSig,
        )
        assertFalse(nonEmptyBlocked.active)
        assertTrue(nonEmptyBlocked.signatureChanged)
        assertEquals("signature_changed_nonempty", nonEmptyBlocked.reason)

        // Explicit scope invalidation (e.g. search editor text change or wrong foreground) always blocks.
        val editedBlocked = GoCleanupSearchGuard.evaluate(
            scopeValid = false,
            resultsList = true,
            keyboardClosed = true,
            headerMatchesQuery = true,
            searchConfirmed = true,
            emptyConfirmed = true,
            sceneCountPresent = true,
            previousSignature = prevSig,
            currentSignature = prevSig,
        )
        assertFalse(editedBlocked.active)
    }

    @Test fun singlePageFavoriteCountIdentifiesCompleteGridAndRejectsAmbiguousOrFullPage() {
        val screen = GoCleanupScreen.scene(listOf(Line("Pokémon", Box(100, 30, 220, 60))), width, height, false)
        fun bar(row: Int, col: Int): Box {
            val left = listOf(28, 134, 240)[col]
            val top = 210 + row * 110
            return Box(left, top, left + 48, top + 8)
        }
        assertEquals(1, GoCleanupScreen.singlePageFavoriteCount(screen, listOf(bar(0, 0)), 132))
        val four = listOf(bar(0, 0), bar(0, 1), bar(0, 2), bar(1, 0))
        assertEquals(4, GoCleanupScreen.singlePageFavoriteCount(screen, four, 132))
        assertEquals(4, GoCleanupScreen.visibleCardCount(screen, four, 132))
        val selectedScreen = GoCleanupScreen.selection(
            GoCleanupScreen.scene(listOf(Line("TAG (4)", Box(30, 610, 95, 637)), Line("SELECT ALL", Box(216, 42, 301, 62))), width, height, false)
        ) { null }
        assertNull(GoCleanupScreen.visibleCardCount(selectedScreen, four, 132))
        val missingMiddle = listOf(bar(0, 0), bar(0, 2), bar(1, 0))
        assertNull("Missing bar in first row must fail closed to null count",
            GoCleanupScreen.singlePageFavoriteCount(screen, missingMiddle, 132))
        val twelveFull = (0 until 4).flatMap { r -> (0..2).map { c -> bar(r, c) } }
        assertNull("Full 4-row grid may have more cards off screen",
            GoCleanupScreen.singlePageFavoriteCount(screen, twelveFull, 132))
    }
}
