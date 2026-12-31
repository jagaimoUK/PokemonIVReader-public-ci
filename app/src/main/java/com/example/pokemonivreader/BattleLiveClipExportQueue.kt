package com.example.pokemonivreader

import java.io.File

/** One verified file in flight, one more waiting, under the existing staging-byte cap. */
internal class BattleLiveClipExportQueue(private val maxBytes: Long = 260_000_000L) {
    data class Clip(val file: File, val firstPtsUs: Long,
        val boundaries: BattleBoundaryCandidates.Candidate, val bytes: Long = file.length())
    enum class Offer { START, WAITING, DUPLICATE, LIMIT, CLOSED }

    private var active: Clip? = null
    private var waiting: Clip? = null
    private var stopped = false

    init { require(maxBytes > 0L) }

    @Synchronized fun offer(clip: Clip): Offer {
        val path = clip.file.absolutePath
        if (active?.file?.absolutePath == path || waiting?.file?.absolutePath == path) return Offer.DUPLICATE
        if (stopped) return Offer.CLOSED
        if (clip.bytes !in 1L..maxBytes) return Offer.LIMIT
        val exporting = active
        if (exporting == null) {
            active = clip
            return Offer.START
        }
        if (waiting != null || clip.bytes > maxBytes - exporting.bytes) return Offer.LIMIT
        waiting = clip
        return Offer.WAITING
    }

    /** Called only after the active owner's media operation and source cleanup. */
    @Synchronized fun finished(clip: Clip): Clip? {
        if (active !== clip) return null
        val next = waiting
        active = next
        waiting = null
        return next
    }

    /** Reject any new verified files while leaving only the already accepted files to drain. */
    @Synchronized fun sealForDrain(): Boolean {
        stopped = true
        return active != null
    }

    @Synchronized fun isIdle(): Boolean = active == null

    /** The running coroutine still owns its input; return only the waiting source. */
    @Synchronized fun stop(): Clip? {
        stopped = true
        val pending = waiting
        waiting = null
        return pending
    }

    /** Cancellation also seals the queue if it arrived before service teardown. */
    @Synchronized fun abort(clip: Clip): Clip? {
        if (active !== clip) return null
        stopped = true
        active = null
        val pending = waiting
        waiting = null
        return pending
    }
}
