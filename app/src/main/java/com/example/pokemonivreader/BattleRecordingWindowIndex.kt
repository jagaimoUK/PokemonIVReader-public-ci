package com.example.pokemonivreader

import java.util.PriorityQueue

/**
 * Bounded metadata-only native PTS verification. A distant reorder that exceeds
 * the look-ahead is rejected rather than producing an incorrect frame rank.
 */
internal class BattleRecordingPtsSummary(private val reorderLimit: Int = 4096) {
    private val pending = PriorityQueue<Long>()
    private var last: Long? = null
    var count: Int = 0; private set
    var minUs: Long = Long.MAX_VALUE; private set
    var maxUs: Long = Long.MIN_VALUE; private set
    var valid = true; private set
    init { require(reorderLimit > 0) }
    fun add(pts: Long) {
        requireRecording(count < Int.MAX_VALUE, "元動画のフレーム番号を表現できません。")
        count++
        minUs = minOf(minUs, pts);maxUs = maxOf(maxUs, pts)
        pending.add(pts)
        if (pending.size > reorderLimit) emit()
    }
    private fun emit() {
        val p = pending.remove()
        if (p < 0L || last?.let { p <= it } == true) valid = false
        last = p
    }
    fun finish() {
        while (pending.isNotEmpty()) emit()
        valid = valid && count > 0 && minUs >= 0
    }
}

/** Keep only the decode-order window from its preceding sync frame through the
 * last selected PTS. Count all native frames before the selected range without
 * retaining their PTS. Read two passes from the same asset, never copy the video. */
internal class BattleRecordingWindowIndex(
    private val summary: BattleRecordingPtsSummary,
    startUs: Long, endUs: Long, private val durationUs: Long,
    private val maxFrames: Int = 180_000,
) {
    private val start = startUs
    private val end = endUs
    private val lower = summary.minUs + start
    private val upper = summary.minUs + end
    private val data = LongArray(maxFrames)
    private val verify = BattleRecordingPtsSummary()
    private var size = 0
    private var keep = 0
    private var firstSelected = false
    private var haveSync = false
    private var overflow = false
    private var before = 0
    private var previous: Long? = null
    init {
        require(maxFrames > 0)
        requireAnalysisRange(start, end, durationUs)
        requireRecording(summary.valid && summary.count > 0 && summary.maxUs - summary.minUs < durationUs, CLOCK_ERROR)
    }
    fun add(pts: Long, sync: Boolean) {
        verify.add(pts)
        if (pts < lower) {
            before++
            previous = maxOf(previous ?: pts, pts)
        }
        val target = pts in lower until upper
        if (!firstSelected && sync) {
            haveSync = true;size = 0;overflow = false
        }
        if (haveSync && !overflow) {
            if (size < maxFrames) data[size++] = pts else overflow = true
        }
        if (target) {
            requireRecording(haveSync && !overflow,
                "選んだ区間と復号開始位置のフレーム数が上限です。短い範囲に分けてください。")
            firstSelected = true
            keep = size
        }
    }
    fun finish(): BattleRecordingClock {
        verify.finish()
        requireRecording(verify.valid && verify.count == summary.count &&
            verify.minUs == summary.minUs && verify.maxUs == summary.maxUs, CLOCK_ERROR)
        requireRecording(keep > 0, "指定範囲に映像がありません。開始と終了を調整してください。")
        // The selected frame rank still indexes the original video presentation order.
        return BattleRecordingClock(data.copyOf(keep), start, end, durationUs,
            globalOriginUs = summary.minUs, framesBeforeRange = before, priorOutsideRangeUs = previous)
    }
    val retainedFrames: Int get() = keep
}
