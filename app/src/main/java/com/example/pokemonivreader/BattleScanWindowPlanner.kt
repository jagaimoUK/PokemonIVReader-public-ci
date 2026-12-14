package com.example.pokemonivreader

/** Geometry only allocates OCR work. It is never accepted as match start or result evidence. */
internal object BattleScanWindowPlanner {
    const val OCR_STEP_MS = 500L
    const val MAX_OCR_FRAMES = 144

    data class Hint(val timeMs: Long, val openingShape: Boolean, val resultCaption: Boolean, val rewardShape: Boolean)
    private data class Window(val start: Long, val end: Long)

    fun denseTimes(durationMs: Long, hints: List<Hint>): List<Long> {
        require(durationMs > 0 && hints.all { it.timeMs in 0 until durationMs })
        require(hints.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        // Group consecutive hints so a title shown for seconds doesn't repeatedly take the budget.
        fun unique(hint: List<Hint>, withinMs: Long): List<Long> {
            var last: Long? = null
            return hint.mapNotNull {
                val previous = last
                last = it.timeMs
                it.timeMs.takeIf { t -> previous == null || t - previous > withinMs }
            }
        }
        val starts = unique(hints.filter { it.openingShape }, 2_500)
            .map { Window(it - 1_750L, it + 3_250L) }
        if (starts.isEmpty()) return emptyList()
        val earliestResult = starts.first().start + 10_500L
        val tails = hints.filter { it.timeMs >= earliestResult }
        val rings = unique(tails.filter { it.rewardShape }, 3_000L)
            .map { Window(it - 4_500L, it + 1_500L) }
        val captions = unique(tails.filter { it.resultCaption }, 1_750L)
            .map { Window(it - 1_500L, it + 1_500L) }
        if (rings.isEmpty() && captions.isEmpty()) return emptyList()
        val selected = linkedSetOf<Long>()
        fun include(windows: List<Window>, limit: Int) {
            for (w in windows) {
                val from = ((w.start.coerceAtLeast(0L) / OCR_STEP_MS) * OCR_STEP_MS)
                val to = minOf(w.end, durationMs - 1L)
                val slots = (from..to step OCR_STEP_MS).filterNot { it in selected }
                // Never run a crippled partial window at the cap.
                if (selected.size + slots.size <= limit) selected += slots
            }
        }
        include(starts, MAX_OCR_FRAMES / 2)
        // A reward shape is relatively rare and gives an earlier title window for short results.
        include(rings, MAX_OCR_FRAMES)
        include(captions, MAX_OCR_FRAMES)
        return selected.sorted()
    }
}
