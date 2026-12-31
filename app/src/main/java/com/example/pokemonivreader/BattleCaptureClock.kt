package com.example.pokemonivreader

import kotlin.math.abs

/** Evidence gate for encoder and AudioTimestamp clocks. Not a substitute for A/V pulse calibration. */
internal class BattleCaptureClock {
    private val recentVideoUs = ArrayDeque<Long>()
    private var firstEncoderUs: Long? = null
    private var lastAudioOriginNs: Long? = null
    private var trustedAudioOriginNs: Long? = null
    private var audioMatches = 0
    private var lastAudioFrame = -1L
    private var lastAudioNs = -1L
    private var audioRate: Int? = null
    private var rejected = false

    fun presentVideo(frameNs: Long, arrivalMonotonicNs: Long) {
        if (rejected) return
        // Different timestamp domains are not "fixed" with a guessed offset.
        if (frameNs <= 0L || arrivalMonotonicNs - frameNs !in -20_000_000L..500_000_000L ||
            recentVideoUs.lastOrNull()?.let { frameNs / 1000 <= it } == true) {
            rejected = true
            return
        }
        if (recentVideoUs.size == 120) recentVideoUs.removeFirst()
        recentVideoUs.addLast(frameNs / 1_000L)
    }

    fun acceptEncoded(encoderPtsUs: Long): Boolean {
        if (rejected) return false
        while (recentVideoUs.isNotEmpty() && recentVideoUs.first() < encoderPtsUs) recentVideoUs.removeFirst()
        if (recentVideoUs.firstOrNull() != encoderPtsUs) {
            rejected = true
            return false
        }
        recentVideoUs.removeFirst()
        if (firstEncoderUs == null) firstEncoderUs = encoderPtsUs
        return true
    }

    fun acceptAudio(framePosition: Long, timestampNs: Long, sampleRate: Int, arrivalMonotonicNs: Long): Boolean {
        if (rejected) return false
        // Android supplies position of an actual sampled audio frame, not the
        // time startRecording() returned. Bounded position prevents overflow.
        if (framePosition !in 0L..120_000_000L || framePosition < lastAudioFrame ||
            (audioRate != null && sampleRate != audioRate) ||
            sampleRate !in 8_000..192_000 || timestampNs <= 0L ||
            arrivalMonotonicNs - timestampNs !in -20_000_000L..500_000_000L) {
            rejected = true
            return false
        }
        if (framePosition == lastAudioFrame) {
            // Android can return the same hardware timestamp across more than
            // one read. Accept it without counting it as new timing evidence.
            if (timestampNs == lastAudioNs) return true
            rejected = true
            return false
        }
        val origin = timestampNs - framePosition * 1_000_000_000L / sampleRate
        val baseline = lastAudioOriginNs ?: origin.also { lastAudioOriginNs = it }
        if (abs(origin - baseline) > 20_000_000L) {
            rejected = true
            return false
        }
        lastAudioFrame = framePosition
        lastAudioNs = timestampNs
        audioRate = sampleRate
        if (++audioMatches >= 3) trustedAudioOriginNs = baseline
        return true
    }

    fun observationMs(presentedVideoNs: Long): Long? {
        val video = firstEncoderUs ?: return null
        val deltaUs = presentedVideoNs / 1_000L - video
        return (deltaUs / 1_000L).takeIf { !rejected && deltaUs >= 0L }
    }

    /** Audio position zero expressed on the video timeline; null means no automatic sound claim. */
    fun audioOffsetUs(): Long? {
        val video = firstEncoderUs ?: return null
        val audio = trustedAudioOriginNs ?: return null
        return (audio / 1_000L - video).takeUnless { rejected }
    }
}
