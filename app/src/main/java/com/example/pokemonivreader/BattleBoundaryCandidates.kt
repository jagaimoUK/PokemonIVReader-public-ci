package com.example.pokemonivreader

/** Pair only a visually verified countdown and a corroborated result in one continuous observation stream. */
internal object BattleBoundaryCandidates {
    internal data class Observation(
        val timeMs: Long,
        val bothBattleHud: Boolean = false,
        val centralCountdown: Int? = null,
        val centralGo: Boolean = false,
        val resultText: Boolean = false,
        val nextBattleButton: Boolean = false,
        val rewardRing: Boolean = false,
    )
    internal data class Candidate(val startMs: Long, val endMs: Long)

    fun initialSelection(candidates: List<Candidate>?, startUs: Long?, endUs: Long?, existingClip: Boolean): Candidate? =
        if (startUs == null && endUs == null && !existingClip) candidates?.firstOrNull() else null

    fun infer(observations: List<Observation>): List<Candidate> {
        require(observations.all { it.timeMs >= 0 } &&
            observations.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        var three: Long? = null
        var two: Long? = null
        var one: Long? = null
        var hudNearStart: Long? = null
        var started: Long? = null
        var lastBattleHud: Long? = null
        var resultSince: Long? = null
        var ringSince: Long? = null
        var previous = -1L
        val candidates = mutableListOf<Candidate>()

        fun clearCountdown() {
            three = null
            two = null
            one = null
            hudNearStart = null
        }

        for (o in observations) {
            val t = o.timeMs
            if (previous >= 0 && t - previous > 1_500L) {
                clearCountdown()
                started = null
                resultSince = null
                ringSince = null
            }
            previous = t
            if (three?.let { t - it > 6_000L } == true) clearCountdown()
            when (o.centralCountdown) {
                3 -> if (three?.let { t - it <= 850L } != true || two != null) {
                    clearCountdown()
                    three = t
                }
                2 -> if (two == null && three?.let { t - it in 250L..1800L } == true) {
                    two = t
                    if (started != null) {
                        started = null
                        lastBattleHud = null
                        resultSince = null
                        ringSince = null
                    }
                }
                1 -> if (one == null && two?.let { t - it in 250L..1800L } == true) one = t
            }
            if (one?.let { t - it in 0L..1800L } == true && o.bothBattleHud) {
                val firstHud = hudNearStart
                if (firstHud == null) hudNearStart = t
                // The actual countdown may begin before the game draws the HP/CP HUD.
                // When OCR cannot read the stylized GO, require two distinct HUD observations after the complete count.
                val secondHud = firstHud?.let { t - it in 350L..1800L } == true
                if (o.centralGo || secondHud) {
                    started = three
                    lastBattleHud = t
                    clearCountdown()
                    resultSince = null
                    ringSince = null
                }
            }
            val matchStart = started ?: continue
            // Long visible HUD absence does not establish a continuous match.
            if (lastBattleHud?.let { t - it > 25_000L } != false) {
                started = null
                resultSince = null
                ringSince = null
                clearCountdown()
                continue
            }
            if (o.bothBattleHud) lastBattleHud = t
            if (t - matchStart > 600_000L) {
                started = null
                resultSince = null
                ringSince = null
                continue
            }
            if (t - matchStart < 12_000L || o.bothBattleHud) {
                resultSince = null
                ringSince = null
                continue
            }
            val since = resultSince
            if (since != null && t - since > 4_000L) {
                resultSince = null
                ringSince = null
            }
            if (o.resultText) {
                val old = resultSince
                if (old == null) resultSince = t else if (t - old in 250L..1_400L && o.nextBattleButton) {
                    candidates += Candidate((matchStart - 3_000L).coerceAtLeast(candidates.lastOrNull()?.endMs ?: 0L), t)
                    started = null
                    resultSince = null
                    ringSince = null
                    continue
                }
            }
            val result = resultSince
            if (result != null && t > result && o.rewardRing) {
                val first = ringSince
                if (first == null) ringSince = t else if (t - first in 350L..1_300L) {
                    candidates += Candidate((matchStart - 3_000L).coerceAtLeast(candidates.lastOrNull()?.endMs ?: 0L), t)
                    started = null
                    resultSince = null
                    ringSince = null
                }
            } else if (!o.rewardRing) {
                ringSince = null
            }
        }
        return candidates
    }
}
