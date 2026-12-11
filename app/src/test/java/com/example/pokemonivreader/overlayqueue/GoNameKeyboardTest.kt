package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.*
import org.junit.Test

class GoNameKeyboardTest {
    private fun control(node: String, window: Int, l: Int, t: Int, r: Int, b: Int) =
        GoNameKeyboard.Control(node, window, GoWorkflowPolicy.Box(l, t, r, b))

    private val editor = control("name", 2, 20, 475, 300, 525)
    private val ok = control("ok", 2, 310, 480, 410, 524)
    private val bar = GoNameKeyboard.Bar(editor, ok)

    @Test fun theExactValueAndTheEditorRoleAreSeparateChecks() {
        assertTrue(GoNameKeyboard.matchesNameText("NewName", "NewName", null, null))
        assertFalse(GoNameKeyboard.matchesNameText("NewName", "NewName", "Search", null))
        assertFalse(GoNameKeyboard.matchesNameText("NewName", "NewName", null, "Search Pokemon"))
        assertFalse(GoNameKeyboard.matchesNameText("Old NewName", "NewName", null, null))
        assertTrue(GoNameKeyboard.matchesNameText("Search", "Search", null, null))
    }

    @Test fun nativeBarMayBeInASeparateWindowButItsControlsMustShareThatWindowAndRow() {
        val foreignOk = ok.copy(windowId = 3)
        val dialogOk = control("save", 1, 90, 620, 230, 660)
        val wrongRow = control("save", 2, 310, 560, 410, 610)
        val leftOk = control("cancel", 2, 0, 478, 18, 524)
        assertEquals(listOf(bar), GoNameKeyboard.bars(listOf(editor), listOf(ok, foreignOk, dialogOk, wrongRow, leftOk)))
    }

    @Test fun multipleBarsRemainAmbiguousEvenWhenOneEditorWasVerified() {
        val otherEditor = editor.copy(node = "other", windowId = 3)
        val otherOk = ok.copy(windowId = 3)
        assertNull(GoNameKeyboard.bars(listOf(editor, otherEditor), listOf(ok, otherOk)).singleOrNull())
        assertNull(GoNameKeyboard.bars(listOf(editor), listOf(ok, ok.copy(node = "other button"))).singleOrNull())
    }

    @Test fun postImeSaveOkIsNotMaskedByAnUnprovenBarInTheGameScene() {
        val gameEditor = editor.copy(node = "game_editor", windowId = 1)
        val gameSave = ok.copy(node = "game_save", windowId = 1)
        assertEquals(1, GoNameKeyboard.bars(listOf(gameEditor), listOf(gameSave)).size)
        assertTrue(GoWorkflowPolicy.exposed(gameSave.box, GoNameKeyboard.remainingNativeOk(listOf(gameSave), ok)))
        assertFalse(GoWorkflowPolicy.exposed(gameSave.box, GoNameKeyboard.remainingNativeOk(listOf(gameSave, ok), ok)))
    }

    private class Fake(var bar: GoNameKeyboard.Bar<String>?) : GoNameKeyboard.Port<String> {
        var visible = true
        var currentEditor = true
        var nodeAccepted = true
        var tapAccepted = true
        var onDone: ((Boolean) -> Unit)? = null
        val actions = mutableListOf<String>()
        override fun ready() = visible && currentEditor
        override fun findBar() = bar
        override fun click(bar: GoNameKeyboard.Bar<String>): Boolean {
            actions += "click"
            return nodeAccepted
        }
        override fun tap(bar: GoNameKeyboard.Bar<String>, completed: (Boolean) -> Unit): Boolean {
            actions += "touch"
            if (tapAccepted) onDone = completed
            return tapAccepted
        }
        override fun fallback(method: GoNameKeyboard.Fallback, completed: (Boolean) -> Unit) {
            actions += method.name
            completed(method == GoNameKeyboard.Fallback.VISUAL_HIDE)
        }
    }

    @Test fun unknownImeAllowsOnlyTheVerifiedNativeBarAndDoesNotConsumeItBeforeItAppears() {
        var now = 0L
        val run = GoNameKeyboard<String> { now }
        val port = Fake(null)
        run.step(port, imeVisible = false)
        assertTrue(port.actions.isEmpty())

        port.bar = bar
        port.currentEditor = false
        run.step(port, imeVisible = false)
        assertTrue(port.actions.isEmpty())

        port.currentEditor = true
        run.step(port, imeVisible = false)
        assertEquals(listOf("click"), port.actions)
        now = 1_300
        port.bar = null
        run.step(port, imeVisible = false)
        assertEquals(listOf("click"), port.actions)
        run.step(port, imeVisible = true)
        assertEquals(listOf("click", "LEARNED_HIDE"), port.actions)
    }

    @Test fun delayedNativeClickIsGivenTimeAndClosurePreventsTouch() {
        var now = 0L
        val run = GoNameKeyboard<String> { now }
        val port = Fake(bar)
        run.step(port, port.visible)
        now = 1_100
        run.step(port, port.visible)
        port.visible = false
        now = 1_400
        run.step(port, port.visible)
        assertEquals(listOf("click"), port.actions)
    }

    @Test fun rejectedNativeClickReobservesTheSameBarBeforeTouchThenUsesHideIfOccluded() {
        var now = 0L
        val run = GoNameKeyboard<String> { now }
        val port = Fake(bar).apply { nodeAccepted = false; tapAccepted = false }
        run.step(port, port.visible)
        assertEquals(listOf("click"), port.actions)
        now = 300
        port.bar = bar.copy(ok = ok.copy(box = ok.box.copy(right = 415)))
        run.step(port, port.visible)
        now = 600
        run.step(port, port.visible)
        now = 900
        run.step(port, port.visible)
        assertEquals(listOf("click", "touch", "LEARNED_HIDE", "VISUAL_HIDE"), port.actions)
    }

    @Test fun aDifferentBarOrEditorNeverReceivesTheCoordinateFallback() {
        var now = 0L
        val run = GoNameKeyboard<String> { now }
        val port = Fake(bar).apply { nodeAccepted = false }
        run.step(port, port.visible)
        port.bar = bar.copy(ok = ok.copy(node = "replaced"))
        now = 300
        run.step(port, port.visible)
        now = 600
        port.currentEditor = false
        run.step(port, port.visible)
        assertEquals(listOf("click", "LEARNED_HIDE"), port.actions)
    }

    @Test fun anAcceptedGestureAllowsNoOtherActionUntilCompletionAndSettlement() {
        var now = 0L
        val run = GoNameKeyboard<String> { now }
        val port = Fake(bar)
        run.step(port, port.visible)
        now = 1_200
        run.step(port, port.visible)
        now = 3_000
        run.step(port, port.visible)
        port.onDone!!(true)
        now = 4_000
        run.step(port, port.visible)
        port.visible = false
        now = 4_400
        run.step(port, port.visible)
        assertEquals(listOf("click", "touch"), port.actions)
    }
}
