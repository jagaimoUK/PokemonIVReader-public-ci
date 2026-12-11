package com.example.pokemonivreader.overlayqueue

import kotlin.math.abs

/** OK on GO's native input bar is a different control from the in-game save dialog. */
internal class GoNameKeyboard<T>(private val clock: () -> Long) {
    data class Control<T>(val node: T, val windowId: Int, val box: GoWorkflowPolicy.Box)
    data class Bar<T>(val editor: Control<T>, val ok: Control<T>) {
        fun sameControls(other: Bar<T>) = editor.windowId == other.editor.windowId &&
            editor.node == other.editor.node && ok.node == other.ok.node
    }

    enum class Fallback { LEARNED_HIDE, VISUAL_HIDE, ANDROID_HIDE, IME_DONE, EDITOR_DONE }

    interface Port<T> {
        fun ready(): Boolean
        fun findBar(): Bar<T>?
        fun click(bar: Bar<T>): Boolean
        fun tap(bar: Bar<T>, completed: (Boolean) -> Unit): Boolean
        fun fallback(method: Fallback, completed: (Boolean) -> Unit)
    }

    private var triedBar = false
    private var nodeAttempt: Bar<T>? = null
    private var nextFallback = 0
    private var pending = false
    private var readyAt = 0L

    fun step(port: Port<T>, imeVisible: Boolean) {
        if (pending || clock() < readyAt || !port.ready()) return
        if (!triedBar) {
            val bar = port.findBar()
            if (bar != null) {
                triedBar = true
                nodeAttempt = bar
                // A rejected click still requires a new window observation before a gesture.
                settled(port.click(bar))
                return
            }
        }
        val previous = nodeAttempt
        if (previous != null) {
            nodeAttempt = null
            val bar = port.findBar()
            if (bar != null && previous.sameControls(bar)) {
                pending = true
                if (!port.tap(bar, ::settled)) settled(false)
                return
            }
        }
        // The verified native bar can be used independently. Generic IME controls need a shown keyboard.
        if (!imeVisible) return
        val method = Fallback.entries.getOrNull(nextFallback) ?: return
        nextFallback++
        pending = true
        port.fallback(method, ::settled)
    }

    private fun settled(accepted: Boolean) {
        pending = false
        readyAt = clock() + if (accepted) 1_200L else 220L
    }

    companion object {
        fun matchesNameText(text: String?, nickname: String, hint: String?, description: String?): Boolean =
            text == nickname && listOfNotNull(hint, description).none(GoInputLabels::isSearch)

        // After IME closure, only the bar proven while the editor was active is a
        // native overlay. Re-pairing all EditTexts/OKs can pair the in-game dialog
        // with its own OK and cause the workflow to reject that same button.
        fun <T> remainingNativeOk(buttons: List<Control<T>>, proven: Control<T>?): List<GoWorkflowPolicy.Box> =
            buttons.filter { proven != null && it.windowId == proven.windowId && it.node == proven.node }
                .map { it.box }

        fun <T> bars(editors: List<Control<T>>, buttons: List<Control<T>>): List<Bar<T>> =
            editors.flatMap { editor ->
                buttons.filter { button ->
                    val e = editor.box
                    val b = button.box
                    val rowHeight = maxOf(e.bottom - e.top, b.bottom - b.top)
                    editor.windowId == button.windowId && b.cx > e.cx && b.left >= e.right - rowHeight / 4 &&
                        b.left - e.right <= rowHeight * 2 && e.top < b.bottom && b.top < e.bottom &&
                        abs(b.cy - e.cy) <= rowHeight / 2
                }.map { Bar(editor, it) }
            }.distinct()
    }
}
