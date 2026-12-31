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

    fun infer(observations: List<Observation>): List<Candidate> {
        return observations.mapNotNull(Stream()::append)
    }

    /** Incremental tracker; caller owns the frames and uses one monotonic clock. */
    class Stream {
        val activeStartMs: Long?
            get() = started?.let { (it - 3_000L).coerceAtLeast(0L) }

        private var three: Long? = null
        private var two: Long? = null
        private var one: Long? = null
        private var hudNearStart: Long? = null
        private var started: Long? = null
        private var resultSince: Long? = null
        private var ringSince: Long? = null
        private var previous = -1L

        private fun clearCountdown() {
            three = null
            two = null
            one = null
            hudNearStart = null
        }

        fun append(o: Observation): Candidate? {
            val t = o.timeMs
            require(t >= 0L && t > previous)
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
                2 -> if (two == null && three?.let { t - it in 250L..1800L } == true) two = t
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
                    clearCountdown()
                    resultSince = null
                    ringSince = null
                }
            }
            val matchStart = started ?: return null
            if (t - matchStart > 600_000L) {
                started = null
                resultSince = null
                ringSince = null
                return null
            }
            if (t - matchStart < 12_000L || o.bothBattleHud) {
                resultSince = null
                ringSince = null
                return null
            }
            val since = resultSince
            if (since != null && t - since > 4_000L) {
                resultSince = null
                ringSince = null
            }
            if (o.resultText) {
                val old = resultSince
                if (old == null) resultSince = t else if (t - old in 250L..1_400L && o.nextBattleButton) {
                    val candidate = Candidate((matchStart - 3_000L).coerceAtLeast(0L), t)
                    started = null
                    resultSince = null
                    ringSince = null
                    return candidate
                }
            }
            val result = resultSince
            if (result != null && t > result && o.rewardRing) {
                val first = ringSince
                if (first == null) ringSince = t else if (t - first in 350L..1_300L) {
                    val candidate = Candidate((matchStart - 3_000L).coerceAtLeast(0L), t)
                    started = null
                    resultSince = null
                    ringSince = null
                    return candidate
                }
            } else if (!o.rewardRing) {
                ringSince = null
            }
            return null
        }
    }
}
