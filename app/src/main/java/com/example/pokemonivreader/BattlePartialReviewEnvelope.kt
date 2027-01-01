package com.example.pokemonivreader

/**
 * Distinct local-only schema: a partial review cannot be mistaken for a complete
 * battle_video_review_v2 or automatically entered in tournament statistics.
 * The nested observation is the analyzer's already validated v2 JSON unchanged.
 */
internal object BattlePartialReviewEnvelope {
    enum class EndKind(val wire: String) {
        RESULT_OBSERVED("result_observed"), LAST_HUD("last_hud"), DISCONTINUITY("discontinuity"),
        NEXT_BATTLE("next_battle"), REVIEWED_RANGE("reviewed_range")
    }
    fun observedEnd(value: BattleBoundaryCandidates.ObservedEnd): EndKind = when(value) {
        BattleBoundaryCandidates.ObservedEnd.RESULT_OBSERVED -> EndKind.RESULT_OBSERVED
        BattleBoundaryCandidates.ObservedEnd.LAST_HUD -> EndKind.LAST_HUD
        BattleBoundaryCandidates.ObservedEnd.DISCONTINUITY -> EndKind.DISCONTINUITY
        BattleBoundaryCandidates.ObservedEnd.NEXT_BATTLE -> EndKind.NEXT_BATTLE
    }
    fun kindFor(candidate: BattleBoundaryCandidates.ReviewCandidate): EndKind =
        if (candidate.autoSelectable) observedEnd(candidate.observedEnd) else EndKind.REVIEWED_RANGE
    // "Observed" marks what the recording contains, not a true game boundary.
    fun wrap(verifiedV2: String, end: EndKind): ByteArray {
        require(verifiedV2.startsWith("{") && verifiedV2.endsWith("}"))
        // Values are closed enums and fixed constants, never raw OCR/user text.
        val adjusted = end == EndKind.REVIEWED_RANGE
        val startKind = if (adjusted) "reviewed_range" else "first_visible_hud"
        val endObserved = end == EndKind.RESULT_OBSERVED
        val payload = """{"schema":"battle_video_partial_review_v1","coverage":{"complete_match":false,"start_observed":${!adjusted},"end_observed":$endObserved,"start_exact_us":null,"end_exact_us":null,"start_kind":"$startKind","end_kind":"${end.wire}"},"game_ref":null,"own_team_order":[null,null,null],"opponent_team_order":[null,null,null],"outcome":null,"observation":$verifiedV2}"""
        return payload.toByteArray(Charsets.UTF_8).also { require(it.size <= 240_000) }
    }
}
