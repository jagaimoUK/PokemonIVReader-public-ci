package com.example.pokemonivreader.overlayqueue

import kotlin.math.roundToInt

internal object GoNicknameTrigger {
    const val FRAME_MAX_AGE_MS = 4_000L

    data class Frame(
        val windowId: Int?, val bounds: GoWorkflowPolicy.Box, val width: Int, val height: Int,
        val capturedAt: Long,
    )
    data class Hint(val frame: Frame, val name: GoButtonMatcher.Box) {
        // The OCR box is in original bitmap pixels, before Scene maps to display coordinates.
        fun forFrame(next: Frame): GoButtonMatcher.Box? {
            if (!matchesFrame(next)) return null
            val scale = GoButtonMatcher.WORK_WIDTH.toFloat() / frame.width
            return GoButtonMatcher.Box((name.left * scale).roundToInt(), (name.top * scale).roundToInt(),
                (name.right * scale).roundToInt(), (name.bottom * scale).roundToInt())
        }

        fun forOriginalFrame(next: Frame): GoButtonMatcher.Box? =
            name.takeIf { matchesFrame(next) }

        private fun matchesFrame(next: Frame): Boolean =
            frame.windowId == next.windowId && frame.bounds == next.bounds &&
                frame.width == next.width && frame.height == next.height && frame.width > 0 &&
                next.capturedAt - frame.capturedAt in 0 until FRAME_MAX_AGE_MS
    }

    enum class Status { SCREEN_CHANGED, INPUT_DEADLINE, FRAME_EXPIRED }

    fun invalid(now: Long, capturedAt: Long, deadline: Long, current: Boolean): Status? = when {
        !current -> Status.SCREEN_CHANGED
        now >= deadline -> Status.INPUT_DEADLINE
        now - capturedAt >= FRAME_MAX_AGE_MS -> Status.FRAME_EXPIRED
        else -> null
    }
}
