package com.example.pokemonivreader

/**
 * Owns the memory/disk boundary for a single opt-in projection session.
 * All calls must run on the encoder owner thread. Observation time and video
 * PTS share a single, session-relative monotonic clock.
 */
internal class BattleVideoPreRollSession(
    private val openPending: () -> Pending,
    private val keepUs: Long = 10_000_000L,
    private val memoryBytes: Long = 8L * 1024 * 1024,
    private val pendingBytes: Long = 260_000_000L,
) : AutoCloseable {
    interface Pending {
        fun append(sample: EncodedSample)
        /** Caller must trim at both verified boundaries and commit atomically, or discard. */
        fun verified(candidate: BattleBoundaryCandidates.Candidate)
        fun discard()
    }

    companion object {
        /** OCR floors source PTS to milliseconds; retain that entire evidence bucket. */
        fun endExclusiveUs(end: BattleBoundaryCandidates.Candidate): Long = (end.endMs + 1) * 1_000L
    }

    /** Payload ownership transfers to this session; codec buffers must be copied before release. */
    class EncodedSample(val ptsUs: Long, val sync: Boolean, val data: ByteArray)
    private val stream = BattleBoundaryCandidates.Stream()
    private val preRoll = ArrayDeque<EncodedSample>()
    private var retained = 0L
    private var lastPts = -1L
    private var bytesWritten = 0L
    private var pending: Pending? = null
    private var pendingStartMs: Long? = null
    private var verifiedEnd: BattleBoundaryCandidates.Candidate? = null
    private var encodedEndEvidence = false
    private var closed = false

    init {
        require(keepUs > 0 && memoryBytes > 0 && pendingBytes > memoryBytes)
    }

    fun sample(sample: EncodedSample) {
        check(!closed)
        require(sample.ptsUs > lastPts && sample.data.isNotEmpty())
        lastPts = sample.ptsUs
        val writer = pending
        if (writer != null && write(writer, sample)) {
            if (verifiedEnd?.endMs == sample.ptsUs / 1_000L) encodedEndEvidence = true
            publishWhenReady()
        }
        cache(sample)
    }

    fun observe(observation: BattleBoundaryCandidates.Observation) {
        check(!closed)
        val previousStart = stream.activeStartMs
        val candidate = stream.append(observation)
        val proposed = stream.activeStartMs
        if (candidate != null) {
            if (pendingStartMs == candidate.startMs && pending != null) {
                verifiedEnd = candidate
                // Result OCR can finish after the corresponding encoded sample.
                encodedEndEvidence = preRoll.any { it.ptsUs / 1_000L == candidate.endMs }
                publishWhenReady()
            } else discard()
        } else if (previousStart != proposed) {
            discard()
            if (proposed != null) {
                val boundaryUs = proposed * 1_000L
                // Do not call a partial buffer complete if observation processing
                // outran frame delivery or an older keyframe was evicted.
                val start = preRoll.indexOfLast { it.sync && it.ptsUs <= boundaryUs }
                if (start < 0 || lastPts < boundaryUs) return
                val writer = openPending()
                pending = writer
                pendingStartMs = proposed
                for (sample in preRoll.drop(start)) if (!write(writer, sample)) break
            }
        }
    }

    private fun cache(sample: EncodedSample) {
        if (preRoll.isEmpty() && !sample.sync) return
        preRoll.addLast(sample)
        retained += sample.data.size
        while (preRoll.isNotEmpty() && (retained > memoryBytes ||
            sample.ptsUs - preRoll.first().ptsUs > keepUs || !preRoll.first().sync)) {
            retained -= preRoll.removeFirst().data.size
        }
    }

    private fun write(writer: Pending, sample: EncodedSample): Boolean {
        if (bytesWritten + sample.data.size > pendingBytes) {
            discard()
            return false
        }
        try {
            writer.append(sample)
            bytesWritten += sample.data.size
            return true
        } catch (failure: Exception) {
            discard()
            throw failure
        }
    }

    private fun publishWhenReady() {
        val end = verifiedEnd ?: return
        if (lastPts < endExclusiveUs(end)) return
        val writer = pending ?: return
        // A later sample proves the exclusive boundary can be exported, not
        // that the corroborating frame survived the encoder's frame drops.
        if (!encodedEndEvidence) {
            discard()
            return
        }
        resetPending()
        try {
            writer.verified(end)
        } catch (failure: Exception) {
            writer.discard()
            throw failure
        }
    }

    private fun resetPending() {
        pending = null
        pendingStartMs = null
        verifiedEnd = null
        encodedEndEvidence = false
        bytesWritten = 0L
    }

    private fun discard() {
        val writer = pending
        resetPending()
        writer?.discard()
    }

    override fun close() {
        if (closed) return
        closed = true
        preRoll.clear()
        retained = 0L
        discard()
    }
}
