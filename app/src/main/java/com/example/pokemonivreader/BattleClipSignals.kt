package com.example.pokemonivreader

import java.text.Normalizer
import java.util.Locale

internal object BattleClipSignals {
    private fun clean(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .uppercase(Locale.ROOT).replace(Regex("[\\s!！]+"), "")
    private val cp = Regex("^CP[0-9]{2,5}$")

    fun cpLabel(text: String) = cp.matches(clean(text))
    fun clockMinute(lines:List<String>):Int? {
        val hhmm=Regex("^([01]?[0-9]|2[0-3]):([0-5][0-9])$")
        return lines.mapNotNull{hhmm.matchEntire(clean(it))?.let{m->m.groupValues[1].toInt()*60+m.groupValues[2].toInt()}}
            .distinct().singleOrNull()
    }

    fun observe(
        timeMs: Long,
        bothHud: Boolean,
        centre: List<String>,
        result: List<String>,
        lower: List<String>,
        rewardRing: Boolean = false,
        reviewHud: Boolean = false,
        clockMinuteOfDay: Int? = null,
        visualHint: Long? = null,
    ): BattleBoundaryCandidates.Observation {
        val middle = centre.map(::clean)
        val digit = middle.mapNotNull { if (it.length == 1) it.toIntOrNull()?.takeIf { n -> n in 1..3 } else null }
            .distinct().singleOrNull()
        val resultLines = result.map(::clean)
        val outcomes = setOf("YOUWIN", "YOUWON", "YOULOSE", "GOODEFFORT", "TIE", "DRAW", "勝ち", "負け", "引き分け")
        val outcome = resultLines.any { it in outcomes } ||
            resultLines.zipWithNext().any { (a,b) -> a + b in setOf("YOUWIN", "YOUWON", "YOULOSE", "GOODEFFORT") }
        val next = lower.map(::clean).any { it in setOf("NEXTBATTLE", "次の対戦", "次のバトル") }
        val intro = middle.any { it in setOf("VS", "BATTLESTARTING") }
        val party = (result + lower).map(::clean).any { it in setOf("CHOOSEYOURPARTY", "USETHISPARTY") }
        return BattleBoundaryCandidates.Observation(timeMs, bothHud, digit, "GO" in middle, outcome, next, rewardRing,
            introText = intro, partyText = party, reviewHud = reviewHud, clockMinuteOfDay=clockMinuteOfDay, visualHint=visualHint)
    }
}
