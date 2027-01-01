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
        val introText: Boolean = false,
        val partyText: Boolean = false,
        val reviewHud: Boolean = false,
        val clockMinuteOfDay: Int? = null,
        val visualHint: Long? = null,
    )
    internal data class Candidate(val startMs: Long, val endMs: Long)
    internal enum class ObservedEnd { RESULT_OBSERVED, LAST_HUD, DISCONTINUITY, NEXT_BATTLE }
    internal data class ReviewCandidate(
        val startMs: Long, val endMs: Long, val reason: String,
        val autoSelectable: Boolean = false,
        val observedEnd: ObservedEnd = ObservedEnd.DISCONTINUITY,
    )
    // A partial recording is a visible segment, never the true first Pokémon,
    // complete match, or known ending unless independently established.
    fun initialPartial(candidates: List<ReviewCandidate>, complete: List<Candidate>?,
                       startUs: Long?, endUs: Long?, existingClip: Boolean, scanComplete: Boolean): ReviewCandidate? =
        if (startUs == null && endUs == null && !existingClip && scanComplete && complete.orEmpty().isEmpty())
            candidates.firstOrNull { it.autoSelectable } else null

    fun initialSelection(candidates: List<Candidate>?, startUs: Long?, endUs: Long?, existingClip: Boolean): Candidate? =
        if (startUs == null && endUs == null && !existingClip) candidates?.firstOrNull() else null

    fun infer(observations: List<Observation>): List<Candidate> {
        require(observations.all { it.timeMs >= 0 } &&
            observations.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        var intro: Long? = null
        var three: Long? = null
        var two: Long? = null
        var one: Long? = null
        var hudNearStart: Long? = null
        var started: Long? = null
        var startedAtIntro = false
        var repeatedOutcome: Long? = null
        var unexpectedTwo: Long? = null
        var lastBattleHud: Long? = null
        var resultSince: Long? = null
        var ringSince: Long? = null
        var previous = -1L
        val candidates = mutableListOf<Candidate>()

        fun clearCountdown() {
            intro = null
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
                repeatedOutcome = null
            }
            previous = t
            if (intro?.let { t - it > 12_000L } == true) {
                if (three == null) clearCountdown() else intro = null
            }
            if (three?.let { t - it > 6_000L } == true) clearCountdown()
            // A fresh countdown or sustained HUD discontinuity cannot be
            // appended to an old unclosed game. Missing 3/VS is common.
            if (started != null) {
                if (o.centralCountdown == 2) unexpectedTwo = t
                val freshPartialCount = o.centralCountdown == 1 &&
                    unexpectedTwo?.let { t - it in 250L..1800L } == true
                val opaqueReturn = o.bothBattleHud &&
                    lastBattleHud?.let { t - it > 15_000L } == true
                if (freshPartialCount || opaqueReturn ||
                    (o.centralCountdown == 3 && lastBattleHud?.let { t - it > 2_000L } == true)) {
                    started = null;lastBattleHud = null;resultSince = null;ringSince = null
                    repeatedOutcome = null;unexpectedTwo = null;clearCountdown()
                }
            }
            val outcomeEnd = repeatedOutcome
            val priorStart = started
            if (priorStart != null && outcomeEnd != null && t - outcomeEnd in 1L..5_000L && !o.bothBattleHud &&
                (o.introText || o.partyText)) {
                val from = (if (startedAtIntro) priorStart else priorStart - 3_000L)
                    .coerceAtLeast(candidates.lastOrNull()?.endMs ?: 0L)
                candidates += Candidate(from, outcomeEnd)
                started = null
                lastBattleHud = null
                resultSince = null
                ringSince = null
                repeatedOutcome = null
                clearCountdown()
            }
            if (o.partyText && !o.resultText && started != null) {
                started = null
                lastBattleHud = null
                resultSince = null
                ringSince = null
                repeatedOutcome = null
                clearCountdown()
            }
            if (o.introText) {
                // A new VS/starting title is never a bridge to an unfinished match.
                if (started != null) {
                    started = null
                    lastBattleHud = null
                    resultSince = null
                    ringSince = null
                    repeatedOutcome = null
                }
                if (intro?.let { t - it <= 1_500L } != true) {
                    clearCountdown()
                    intro = t
                }
            }
            when (o.centralCountdown) {
                3 -> if (three?.let { t - it <= 850L } != true || two != null) {
                    val opening = intro
                    clearCountdown()
                    intro = opening
                    three = t
                }
                2 -> if (two == null && (three?.let { t - it in 250L..1800L } == true ||
                    (three == null && intro?.let { t - it in 250L..10_000L } == true))) {
                    two = t
                    if (started != null) {
                        started = null
                        lastBattleHud = null
                        resultSince = null
                        ringSince = null
                        repeatedOutcome = null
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
                    started = three ?: intro
                    startedAtIntro = three == null
                    lastBattleHud = t
                    clearCountdown()
                    resultSince = null
                    ringSince = null
                    repeatedOutcome = null
                }
            }
            val matchStart = started ?: continue
            // Long visible HUD absence does not establish a continuous match.
            if (lastBattleHud?.let { t - it > 25_000L } != false) {
                started = null
                resultSince = null
                ringSince = null
                repeatedOutcome = null
                clearCountdown()
                continue
            }
            if (o.bothBattleHud) lastBattleHud = t
            if (t - matchStart > 600_000L) {
                started = null
                resultSince = null
                ringSince = null
                repeatedOutcome = null
                continue
            }
            if (t - matchStart < 12_000L || o.bothBattleHud) {
                resultSince = null
                ringSince = null
                repeatedOutcome = null
                continue
            }
            val since = resultSince
            if (since != null && t - since > 4_000L) {
                resultSince = null
                ringSince = null
            }
            if (repeatedOutcome?.let { t - it > 5_000L } == true) repeatedOutcome = null
            if (o.resultText) {
                val old = resultSince
                if (old == null) resultSince = t else if (t - old in 250L..1_400L) {
                    repeatedOutcome = t
                    if (o.nextBattleButton) {
                        candidates += Candidate((if (startedAtIntro) matchStart else matchStart - 3_000L)
                            .coerceAtLeast(candidates.lastOrNull()?.endMs ?: 0L), t)
                        started = null
                        resultSince = null
                        ringSince = null
                        repeatedOutcome = null
                        continue
                    }
                }
            }
            val result = resultSince
            if (result != null && t > result && o.rewardRing) {
                val first = ringSince
                if (first == null) ringSince = t else if (t - first in 350L..1_300L) {
                    candidates += Candidate((if (startedAtIntro) matchStart else matchStart - 3_000L)
                        .coerceAtLeast(candidates.lastOrNull()?.endMs ?: 0L), t)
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

    fun reviewCandidates(observations: List<Observation>, confirmed: List<Candidate>, scanComplete: Boolean = true): List<ReviewCandidate> {
        require(observations.all { it.timeMs >= 0 } && observations.zipWithNext().all { (a,b) -> a.timeMs < b.timeMs })
        var firstHud: Long? = null
        var firstStrong: Long? = null
        var lastHud: Long? = null
        var previous: Long? = null
        var pendingOutcome: Long? = null
        var repeatedOutcome = false
        var unexpectedTwo: Long? = null
        var hudCount = 0
        var strongCount = 0
        val candidates = mutableListOf<ReviewCandidate>()
        fun reset() { firstHud = null; firstStrong = null; lastHud = null; pendingOutcome = null; repeatedOutcome = false; hudCount = 0; strongCount = 0 }
        fun flush(reason: ObservedEnd) {
            val begin = firstStrong ?: firstHud
            val last = lastHud
            val outcome = pendingOutcome
            if (begin != null && last != null) {
                val sufficient = strongCount >= 3 && last - begin >= 2_000L ||
                    (strongCount >= 2 && last - begin >= 1_000L && outcome != null)
                val weakResult = hudCount >= 2 && last - (firstHud ?: last) >= 1_000L && outcome != null
                val end = maxOf(last + 1, outcome ?: 0L)
                val kind = if (outcome != null) ObservedEnd.RESULT_OBSERVED else reason
                if ((sufficient || weakResult) && end - begin in 1_000L..600_000L &&
                    confirmed.none { begin < it.endMs && end > it.startMs } &&
                    candidates.none { begin < it.endMs && end > it.startMs }) {
                    // Begin is first observed strong HUD, not necessarily first chosen Pokémon.
                    // Mark partial even when a result caption exists; no winner or team order is inferred.
                    candidates += ReviewCandidate(begin, end,
                        if (kind == ObservedEnd.RESULT_OBSERVED) "観測開始・結果表示あり" else "観測開始・結果未確認",
                        sufficient, kind)
                }
            }
            reset()
        }
        for (o in observations) {
            val t = o.timeMs
            if (previous?.let { t - it > 1_500L } == true) flush(ObservedEnd.DISCONTINUITY)
            if (lastHud?.let { t - it > 15_000L } == true) flush(ObservedEnd.DISCONTINUITY)
            previous = t
            if (o.centralCountdown == 2) unexpectedTwo = t
            val partialCount = o.centralCountdown == 1 && unexpectedTwo?.let { t - it in 250L..1800L } == true
            if ((o.introText || o.centralCountdown == 3 || o.partyText || partialCount) && hudCount > 0)
                flush(ObservedEnd.NEXT_BATTLE)
            if (o.partyText && !o.resultText) continue
            if (o.bothBattleHud || o.reviewHud) {
                // A transient result-like OCR followed quickly by combat is not
                // a boundary. Repeated result or a longer post-result gap must
                // not join a new battle to the earlier observed segment.
                val result = pendingOutcome
                if (result != null && (repeatedOutcome || t - result > 3_000L))
                    flush(ObservedEnd.NEXT_BATTLE)
                else { pendingOutcome = null; repeatedOutcome = false }
                if (firstHud == null) firstHud = t
                if (o.bothBattleHud) {
                    if (firstStrong == null) firstStrong = t
                    strongCount++
                }
                hudCount++
                lastHud = t
            } else if (o.resultText && hudCount > 0) {
                if (pendingOutcome?.let { t - it in 250L..1_400L } == true) repeatedOutcome = true
                pendingOutcome = t
            }
        }
        // An unfinished scan window is not the end of the recording.
        if (scanComplete) flush(ObservedEnd.LAST_HUD)
        return candidates
    }
}
