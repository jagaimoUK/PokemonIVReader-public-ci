package com.example.pokemonivreader

import java.text.Normalizer
import java.util.Locale

internal object BattleClipSignals {
    private fun clean(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .uppercase(Locale.ROOT).replace(Regex("[\\s!！]+"), "")
    private val cp = Regex("^CP[0-9]{2,5}$")

    fun cpLabel(text: String) = cp.matches(clean(text))

    fun observe(
        timeMs: Long,
        bothHud: Boolean,
        centre: List<String>,
        result: List<String>,
        lower: List<String>,
        rewardRing: Boolean = false,
    ): BattleBoundaryCandidates.Observation {
        val middle = centre.map(::clean)
        val digit = middle.mapNotNull { if (it.length == 1) it.toIntOrNull()?.takeIf { n -> n in 1..3 } else null }
            .distinct().singleOrNull()
        val outcome = result.map(::clean).any { it in setOf("YOUWIN", "YOULOSE", "TIE", "DRAW", "勝ち", "負け", "引き分け") }
        val next = lower.map(::clean).any { it in setOf("NEXTBATTLE", "次の対戦", "次のバトル") }
        return BattleBoundaryCandidates.Observation(timeMs, bothHud, digit, "GO" in middle, outcome, next, rewardRing)
    }
}
