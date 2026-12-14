package com.example.pokemonivreader

/**
 * Conservative offline candidate pairing before exporting original tracks.
 * The first calibration case is one English win: observations must show the
 * central countdown on the battle layout, then repeated outcome + next-battle UI.
 * Unsupported locales/outcomes and interrupted samples remain unpaired.
 */
internal object BattleBoundaryCandidates {
    internal data class Observation(
        val timeMs: Long,
        val bothBattleHud: Boolean = false,
        val centralCountdown: Int? = null,
        val centralGo: Boolean = false,
        val resultText: Boolean = false,
        val nextBattleButton: Boolean = false,
    )
    internal data class Candidate(val startMs: Long, val endMs: Long)

    fun infer(observations: List<Observation>): List<Candidate> {
        require(observations.all { it.timeMs >= 0 } &&
            observations.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        var three: Long? = null
        var two: Long? = null
        var one: Long? = null
        var started: Long? = null
        var firstResult: Long? = null
        var previous = -1L
        val candidates = mutableListOf<Candidate>()
        for (o in observations) {
            val t = o.timeMs
            if (previous >= 0 && t - previous > 1_500) {
                three = null
                two = null
                one = null
                started = null
                firstResult = null
            }
            previous = t
            if (o.bothBattleHud) {
                when (o.centralCountdown) {
                    3 -> if (three == null || two != null || t - (three ?: t) > 700) {
                        three = t
                        two = null
                        one = null
                    }
                    2 -> if (two == null && three?.let { t - it in 300L..1800L } == true) two = t
                    1 -> if (one == null && two?.let { t - it in 300L..1800L } == true) one = t
                }
                if (o.centralGo && one?.let { t - it in 300L..1800L } == true) {
                    started = three
                    three = null
                    two = null
                    one = null
                    firstResult = null
                }
            }
            val matchStart = started ?: continue
            if (t - matchStart > 600_000L) {
                started = null
                firstResult = null
                continue
            }
            if (t - matchStart < 12_000L || o.bothBattleHud || !o.resultText || !o.nextBattleButton) {
                firstResult = null
                continue
            }
            val first = firstResult
            if (first == null) {
                firstResult = t
            } else if (t - first >= 350L) {
                candidates += Candidate((matchStart - 3_000L).coerceAtLeast(0L), t)
                started = null
                firstResult = null
            }
        }
        return candidates
    }
}
