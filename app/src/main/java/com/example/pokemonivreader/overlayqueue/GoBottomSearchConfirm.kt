package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Box
import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.Line
import com.example.pokemonivreader.overlayqueue.GoWorkflowPolicy.normalized

/** GO's native text-entry bar is distinct from the Android input-method window. */
internal object GoBottomSearchConfirm {
    enum class State { ABSENT, PENDING, CONFIRMED, STOPPED }

    fun find(lines: List<Line>, width: Int, height: Int, imeTop: Int = height): Box? {
        if (width <= 0 || height <= 0) return null
        val cappedBottom = imeTop.coerceIn(0, height)
        val minY = if (cappedBottom < height) {
            (cappedBottom - height * .14f).toInt().coerceAtLeast((height * .35f).toInt())
        } else {
            (height * .925f).toInt()
        }
        val maxY = if (cappedBottom < height) {
            (cappedBottom + height * .02f).toInt().coerceAtMost(height)
        } else {
            height
        }
        val ok = lines.filter { line ->
            val b = line.box
            normalized(line.text) in setOf("ok", "確定", "完了") &&
                b.cx >= (width * .80f).toInt() && b.cy in minY..maxY &&
                b.left >= 0 && b.top >= 0 && b.right <= width && b.bottom <= maxY
        }.map { it.box }.distinct()
        // A bare bottom-right OK could belong to an unrelated dialog.
        val textField = lines.any { line ->
            line.box.cy in minY..maxY && line.box.cx < (width * .79f).toInt() &&
                line.text.length >= 5 && (line.text.contains('&') || line.text.contains('#'))
        }
        return ok.singleOrNull()?.takeIf { textField }
    }

    /** Up to two attempts (first immediate, optional second after 1s if OK persists).
     * Confirm disappearance in two separate captured frames. */
    internal class Action(
        private val now: () -> Long,
        private val tap: (Box) -> Boolean,
    ) {
        private var firstSentAt: Long? = null
        private var lastSentAt: Long? = null
        private var attempts = 0
        private var clearFrames = 0
        private var lastFrame: Long? = null
        private var confirmed = false
        val active get() = firstSentAt != null && !confirmed
        val isConfirmed get() = confirmed
        val attemptCount get() = attempts
        fun hasFirstClearAt(capturedAt: Long): Boolean = active && clearFrames == 1 && lastFrame == capturedAt

        fun advance(ok: Box?, verifiedSearch: Boolean, capturedAt: Long): State {
            if (!verifiedSearch) return State.STOPPED
            if (confirmed) return if (ok == null) State.ABSENT else State.STOPPED
            if (ok == null) {
                if (!active) return State.ABSENT
                if (lastFrame == capturedAt) return State.PENDING
                lastFrame = capturedAt
                clearFrames++
                return if (clearFrames >= 2) {
                    confirmed = true
                    State.CONFIRMED
                } else State.PENDING
            }
            clearFrames = 0
            lastFrame = capturedAt
            val currentTime = now()
            val first = firstSentAt
            if (first != null) {
                if (currentTime - first > TIMEOUT_MS) return State.STOPPED
                val last = lastSentAt ?: first
                if (attempts < MAX_ATTEMPTS && currentTime - last >= RETRY_AFTER_MS) {
                    attempts++
                    lastSentAt = currentTime
                    return if (tap(ok)) State.PENDING else State.STOPPED
                }
                return State.PENDING
            }
            firstSentAt = currentTime
            lastSentAt = currentTime
            attempts = 1
            return if (tap(ok)) State.PENDING else State.STOPPED
        }

        companion object {
            private const val MAX_ATTEMPTS = 2
            private const val RETRY_AFTER_MS = 1_000L
            private const val TIMEOUT_MS = 2_500L
        }
    }
}
