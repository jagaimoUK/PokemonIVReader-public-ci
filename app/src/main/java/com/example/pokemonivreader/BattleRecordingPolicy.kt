package com.example.pokemonivreader

import kotlin.math.abs

/** Bounds used only by the isolated recorder prototype, never an assurance of lip-sync. */
internal object BattleRecordingPolicy {
    const val PREVIEW_LIFETIME_MS = 15 * 60 * 1000L
    fun isPreviewReadable(now: Long, modified: Long, size: Long): Boolean =
        modified > 0 && now >= modified && now - modified < PREVIEW_LIFETIME_MS && size > 0

    fun audioOrigin(sampleNanos: Long, framePosition: Long, rate: Int): Long {
        require(sampleNanos > 0 && framePosition >= 0 && framePosition <= 50_000_000 && rate > 0)
        return (sampleNanos - framePosition * 1_000_000_000L / rate).also { require(it > 0L) }
    }
    fun isAudioStable(reference: Long, newer: Long) = abs(reference - newer) <= 80_000_000L
    fun isAllowedStartupOffset(offsetUs: Long) = offsetUs in -150_000L..200_000L
    fun isAudioEndClose(videoUs: Long, audioUs: Long, startOffsetUs: Long) =
        videoUs > 0 && audioUs > 0 && isAllowedStartupOffset(startOffsetUs) &&
            abs(videoUs - (audioUs + startOffsetUs)) <= 250_000L
}
