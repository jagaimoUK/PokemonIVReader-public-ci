package com.example.pokemonivreader

import android.text.SpannableStringBuilder

/** Display-only classification based on existing offline PvPoke overall 70+ logic. */
internal object OverlayEligibilityBadge {
    enum class Verdict { ELIGIBLE, EXCLUDED, CP_EXCLUDED, EVOLUTION_ONLY, REVIEW, ALL_SPECIES }

    fun classify(
        ranked70Mode: Boolean,
        rankingReady: Boolean,
        shadowKnown: Boolean,
        eligibleCount: Int,
        borderlineCount: Int,
        genderPendingCount: Int,
        currentEligible: Boolean = true,
        cpExcludedCount: Int = 0
    ): Verdict = when {
        !rankingReady || !shadowKnown -> Verdict.REVIEW
        eligibleCount > 0 && !currentEligible -> Verdict.EVOLUTION_ONLY
        !ranked70Mode && eligibleCount > 0 -> Verdict.ALL_SPECIES
        eligibleCount > 0 -> Verdict.ELIGIBLE
        borderlineCount > 0 || genderPendingCount > 0 -> Verdict.REVIEW
        cpExcludedCount > 0 -> Verdict.CP_EXCLUDED
        else -> Verdict.EXCLUDED
    }

    data class Status(val label: String, val description: String, val color: Int? = null)

    /** Update the last line without dropping the eligibility label's style. */
    fun withReviewCount(label: CharSequence, count: Int): CharSequence {
        val end = label.indexOf("\n要確認発生").takeIf { it >= 0 } ?: label.length
        return SpannableStringBuilder(label.subSequence(0, end)).apply {
            if (count > 0) append("\n要確認発生 ${count}件")
        }
    }

    fun status(verdict: Verdict?, saved: Boolean): Status? {
        if (!saved) return null
        return when (verdict) {
            Verdict.EXCLUDED -> Status("進化先も対象外", "現在の姿も進化先も厳選基準の対象外", 0xFFFFBBB5.toInt())
            Verdict.CP_EXCLUDED -> Status("CPで対象外", "現在の姿も進化先もCP上限により対象外", 0xFFFFB969.toInt())
            Verdict.EVOLUTION_ONLY -> Status("進化先は対象", "現在の姿は対象外、進化先は厳選対象")
            Verdict.REVIEW -> Status("対象を確認中", "厳選対象かどうかは未確定")
            Verdict.ALL_SPECIES -> Status("全種モード", "全種モードで保存済み")
            else -> null
        }
    }
}
