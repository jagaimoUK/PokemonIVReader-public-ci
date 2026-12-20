package com.example.pokemonivreader

/** Bounded AudioRecord back-pressure check; there is no synthetic frame repair. */
internal class BattlePcmContinuity(private val maxFramesInQueue: Long) {
    private var delivered = 0L
    private var lastTimestampFrame = -1L
    private var invalid = false
    init { require(maxFramesInQueue in 1..48_000L) }

    fun noteUnclockedStartup(samplesRead: Int): Boolean {
        if (invalid) return false
        if (samplesRead <= 0 || lastTimestampFrame >= 0 || delivered + samplesRead > maxFramesInQueue) {
            invalid = true
            return false
        }
        delivered += samplesRead
        return true
    }

    fun record(samplesRead: Int, timestampFrame: Long): Boolean {
        if (invalid) return false
        if (samplesRead <= 0 || timestampFrame < lastTimestampFrame) {
            invalid = true
            return false
        }
        delivered += samplesRead
        if (timestampFrame < 0L || timestampFrame - delivered !in -maxFramesInQueue..maxFramesInQueue) {
            invalid = true
            return false
        }
        lastTimestampFrame = timestampFrame
        return true
    }
}
