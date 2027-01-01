package com.example.pokemonivreader

/** Geometry only allocates OCR work. It is never accepted as match start or result evidence. */
internal object BattleScanWindowPlanner {
    const val OCR_STEP_MS = 500L
    const val MAX_OCR_FRAMES = 144
    const val WINDOW_MS = 360_000L
    private const val OVERLAP_MS = 15_000L
    data class ScanWindow(val start: Long, val end: Long)
    data class Hint(val timeMs: Long, val openingShape: Boolean, val resultCaption: Boolean, val rewardShape: Boolean, val hudStart: Boolean = false)
    private data class Window(val start: Long, val end: Long)

    fun nextWindow(durationMs: Long, scannedUntilMs: Long): ScanWindow? {
        require(durationMs > 0 && scannedUntilMs in 0..durationMs)
        if (scannedUntilMs == durationMs) return null
        val start = (scannedUntilMs - OVERLAP_MS).coerceAtLeast(0L)
        return ScanWindow(start, minOf(durationMs, start + WINDOW_MS))
    }

    fun denseTimes(durationMs: Long, hints: List<Hint>, scanStart: Long = 0L, scanEnd: Long = durationMs): List<Long> {
        require(durationMs > 0 && scanStart >= 0 && scanStart < scanEnd && scanEnd <= durationMs)
        require(hints.all { it.timeMs in scanStart until scanEnd })
        require(hints.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        fun unique(hint: List<Hint>, withinMs: Long): List<Long> {
            var last: Long? = null
            return hint.mapNotNull {
                val previous = last
                last = it.timeMs
                it.timeMs.takeIf { t -> previous == null || t - previous > withinMs }
            }
        }
        val starts = unique(hints.filter { it.openingShape || it.hudStart }, 2_500)
            .map { Window(it - 1_750L, it + 3_250L) }
        val tails = hints // tail OCR is independently allocated; pairing verifies actual chronology
        val rings = unique(tails.filter { it.rewardShape }, 3_000L)
            .map { Window(it - 4_500L, it + 1_500L) }
        val captions = unique(tails.filter { it.resultCaption }, 1_750L)
            .map { Window(it - 1_500L, it + 1_500L) }
        val selected = linkedSetOf<Long>()
        fun include(windows: List<Window>, limit: Int) {
            for (w in windows) {
                val from = maxOf(scanStart, (w.start.coerceAtLeast(0L) / OCR_STEP_MS) * OCR_STEP_MS)
                val to = minOf(w.end, scanEnd - 1L)
                val slots = (from..to step OCR_STEP_MS).filterNot { it in selected }
                if (selected.size + slots.size <= limit) selected += slots
            }
        }
        // A bounded initial probe allows exact VS/BATTLE STARTING even when the
        // narrow countdown geometry is missed. It is merely OCR allocation.
        include(listOf(Window(scanStart, scanStart + 4_000L)), MAX_OCR_FRAMES / 2)
        include(starts, MAX_OCR_FRAMES / 2)
        // Preserve budget for both result forms; later windows receive a fresh cap.
        include(rings, MAX_OCR_FRAMES - 32)
        include(captions, MAX_OCR_FRAMES)
        return selected.sorted()
    }

    fun merge(previous: List<BattleBoundaryCandidates.Observation>, incoming: List<BattleBoundaryCandidates.Observation>): List<BattleBoundaryCandidates.Observation> {
        val byTime = sortedMapOf<Long, BattleBoundaryCandidates.Observation>()
        fun strength(o: BattleBoundaryCandidates.Observation): Int =
            listOf(o.centralCountdown != null, o.centralGo, o.resultText, o.nextBattleButton, o.introText, o.partyText).count { it }
        (previous + incoming).forEach { n ->
            val old = byTime[n.timeMs]
            // Keep the richer actual observation, never OR unrelated evidence.
            // Conflicting semantic observations at the same requested time become unknown.
            byTime[n.timeMs] = when {
                old == null -> n
                strength(n) > strength(old) -> n
                strength(n) < strength(old) -> old
                old == n -> old
                old.copy(clockMinuteOfDay=null,visualHint=null) == n.copy(clockMinuteOfDay=null,visualHint=null) -> {
                    val clock=if(old.clockMinuteOfDay==null)n.clockMinuteOfDay else if(n.clockMinuteOfDay==null||old.clockMinuteOfDay==n.clockMinuteOfDay)old.clockMinuteOfDay else null
                    old.copy(clockMinuteOfDay=clock,visualHint=if(old.visualHint==null)n.visualHint else if(n.visualHint==null||old.visualHint==n.visualHint)old.visualHint else null)
                }
                strength(n) > 0 -> BattleBoundaryCandidates.Observation(n.timeMs)
                n.bothBattleHud || n.reviewHud -> n
                else -> old
            }
        }
        return byTime.values.toList()
    }
}
