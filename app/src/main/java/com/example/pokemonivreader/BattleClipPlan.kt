package com.example.pokemonivreader

/** Encoded-video boundaries. Widen, never silently cut the requested evidence. */
internal data class BattleClipPlan(
    val requestedStartUs: Long,
    val requestedEndUs: Long,
    val startUs: Long,
    val endUs: Long,
) {
    fun relativeTimeUs(sourceUs: Long): Long? =
        sourceUs.takeIf { it in startUs until endUs }?.minus(startUs)

    companion object {
        fun resolve(startUs: Long, endUs: Long, durationUs: Long, priorSyncUs: Long, nextSyncUs: Long?): BattleClipPlan {
            require(durationUs > 0 && startUs >= 0 && startUs < endUs && endUs <= durationUs)
            require(priorSyncUs in 0L..startUs) { "No decodable start before the selected point" }
            val stopUs = nextSyncUs?.takeIf { it in endUs..durationUs } ?: durationUs
            return BattleClipPlan(startUs, endUs, priorSyncUs, stopUs)
        }
    }
}
