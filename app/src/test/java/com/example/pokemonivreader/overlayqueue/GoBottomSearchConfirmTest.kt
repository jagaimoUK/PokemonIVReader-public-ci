package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Box
import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Line
import org.junit.Assert.*
import org.junit.Test

class GoBottomSearchConfirmTest {
    private val ok = Box(696, 1756, 785, 1820)
    private val query = Line("M&!#curr&!#send&!#pending&!#保留", Box(10, 1756, 640, 1820))

    @Test fun nativeBottomBarHasAnOkSeparateFromIme() {
        val selected = GoBottomSearchConfirm.find(listOf(query, Line("OK", ok)), 832, 1856)
        assertEquals(ok, selected)
        assertNull(GoBottomSearchConfirm.find(listOf(Line("OK", ok)), 832, 1856))
        assertNull(GoBottomSearchConfirm.find(listOf(query, Line("OK", Box(700, 830, 790, 870))), 832, 1856))
        assertNull(GoBottomSearchConfirm.find(listOf(query, Line("OK", Box(20, 1756, 96, 1820))), 832, 1856))
    }

    @Test fun verifiedBottomOkTappedOnlyOnceThenTwoClearFrames() {
        var ticks = 1_000L
        var taps = 0
        val action = GoBottomSearchConfirm.Action({ ticks }) { if (it == ok) { taps++; true } else false }
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        assertEquals(1, taps)
        ticks += 400
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(null, true, ticks))
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(null, true, ticks))
        ticks += 400
        assertEquals(GoBottomSearchConfirm.State.CONFIRMED, action.advance(null, true, ticks))
        assertEquals(1, taps)
    }

    @Test fun findsBottomBarDirectlyAboveOpenImeWhenKeyboardIsShown() {
        val aboveImeOk = Box(980, 1430, 1180, 1545)
        val aboveImeQuery = Line("&!#curr&!#tallest&!#pending&!#send", Box(20, 1430, 920, 1545))
        assertEquals(
            aboveImeOk,
            GoBottomSearchConfirm.find(
                listOf(
                    Line("!#curr&!#tallest&!#pending&!#send", Box(280, 380, 900, 440)),
                    aboveImeQuery,
                    Line("OK", aboveImeOk),
                ),
                width = 1220,
                height = 2712,
                imeTop = 1567,
            ),
        )
        // Rejects OK inside keyboard below imeTop or way up near the top bar.
        assertNull(
            GoBottomSearchConfirm.find(
                listOf(
                    aboveImeQuery,
                    Line("OK", Box(980, 1900, 1180, 2000)),
                ),
                width = 1220,
                height = 2712,
                imeTop = 1567,
            ),
        )
    }

    @Test fun persistingOkRetriesOnceAfterOneSecondAndConfirms() {
        var ticks = 1_000L
        val attemptCounts = mutableListOf<Int>()
        lateinit var action: GoBottomSearchConfirm.Action
        action = GoBottomSearchConfirm.Action({ ticks }) {
            attemptCounts += action.attemptCount
            true
        }
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        ticks += 500
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        assertEquals(listOf(1), attemptCounts)

        ticks += 500
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        assertEquals(listOf(1, 2), attemptCounts)

        ticks += 400
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(null, true, ticks))
        ticks += 400
        assertEquals(GoBottomSearchConfirm.State.CONFIRMED, action.advance(null, true, ticks))
        assertEquals(listOf(1, 2), attemptCounts)
    }

    @Test fun persistingOkStopsAfterTimeoutWithAtMostTwoAttempts() {
        var ticks = 0L
        var taps = 0
        val action = GoBottomSearchConfirm.Action({ ticks }) { taps++; true }
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        ticks = 1_000L
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        ticks = 2_000L
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        assertEquals(2, taps)
        ticks = 2_600L
        assertEquals(GoBottomSearchConfirm.State.STOPPED, action.advance(ok, true, ticks))
        assertEquals(2, taps)
    }

    @Test fun unknownSearchOrUnchangedBarFailsClosed() {
        var ticks = 0L
        var taps = 0
        val action = GoBottomSearchConfirm.Action({ ticks }) { taps++; true }
        assertEquals(GoBottomSearchConfirm.State.STOPPED, action.advance(ok, false, ticks))
        assertEquals(0, taps)
        assertEquals(GoBottomSearchConfirm.State.PENDING, action.advance(ok, true, ticks))
        ticks = 3_001L
        assertEquals(GoBottomSearchConfirm.State.STOPPED, action.advance(ok, true, ticks))
        assertEquals(1, taps)
    }
}
