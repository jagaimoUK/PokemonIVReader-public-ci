package com.example.pokemonivreader

internal object BattleMatchAudioTiming {
    const val MAX_MATCH_US = 600_000_000L
    const val AAC_EDGE_US = 45_000L
    // At 48 kHz AAC-LC each 1024-frame packet is about 21.33 ms.
    const val MAX_AUDIO_PACKET_GAP_US = 37_000L

    enum class Skip { NO_TRACK, SILENT, NO_MATCH_COVERAGE, INVALID_TIMELINE, WRITE_FAILED }

    fun offset(videoSessionUs: Long, audioSessionUs: Long): Long? {
        if (videoSessionUs < 0 || audioSessionUs < 0) return null
        // A match sink keeps only a bounded segment of a live session, never an
        // unlimited archive. Reject plainly unrelated session clock values.
        return (audioSessionUs - videoSessionUs).takeIf { it in -MAX_MATCH_US..MAX_MATCH_US }
    }

    /** A fresh tracker is mandatory per match. Tracks never borrow previous coverage. */
    class AudioCoverage(private val durationUs: Long) {
        private var first: Long? = null
        private var last: Long? = null
        private var invalid = false
        init { require(durationUs in 1L..MAX_MATCH_US) }

        fun include(timeUs: Long): Boolean {
            if (invalid) return false
            val previous = last
            if (timeUs !in 0 until durationUs ||
                previous?.let { timeUs <= it || timeUs - it > MAX_AUDIO_PACKET_GAP_US } == true) {
                invalid = true
                return false
            }
            if (first == null) first = timeUs
            last = timeUs
            return true
        }

        fun complete(): Boolean = !invalid && first?.let { it <= AAC_EDGE_US } == true &&
            last?.let { durationUs - it <= AAC_EDGE_US } == true
    }

    class StreamTiming {
        private var last: Long? = null
        fun strictlyIncreasing(timeUs: Long): Boolean {
            if (timeUs < 0 || last?.let { timeUs <= it } == true) return false
            last = timeUs
            return true
        }
    }
}
