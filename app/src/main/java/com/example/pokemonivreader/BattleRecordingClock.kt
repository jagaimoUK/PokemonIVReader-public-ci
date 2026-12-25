package com.example.pokemonivreader

internal class RecordingInputError(val guidance: String) : IllegalArgumentException(guidance)

internal fun requireRecording(valid: Boolean, guidance: String) {
    if (!valid) throw RecordingInputError(guidance)
}

internal const val CLOCK_ERROR = "映像の表示時刻を照合できません。元動画を再生して区間を確認してください。"

/** Extractor input is in decode order. Select samples once in presentation order,
 * then match output by exact PTS, including after a sync-frame seek. */
internal class BattleRecordingClock(
    times: LongArray,
    startUs: Long,
    endUs: Long,
    durationUs: Long,
) {
    data class Sample(val frame: Int, val rawUs: Long, val gap: Boolean)
    val originUs: Long
    val samples: List<Sample>

    init {
        requireRecording(times.isNotEmpty() && startUs in 0 until endUs && endUs <= durationUs, CLOCK_ERROR)
        times.sort()
        originUs = times.first()
        requireRecording(originUs >= 0 && times.last() <= 86_400_000_000L &&
            times.last() - originUs < durationUs, CLOCK_ERROR)
        val selected = mutableListOf<Sample>()
        var next = startUs
        var gap = false
        for ((i, pts) in times.withIndex()) {
            requireRecording(i == 0 || pts > times[i - 1], CLOCK_ERROR)
            val position = pts - originUs
            if (position !in startUs until endUs) continue
            if (i > 0 && pts - times[i - 1] > 150_000L) gap = true
            if (position >= next) {
                selected += Sample(i, pts, gap)
                gap = false
                next = startUs + ((position - startUs) / 500_000L + 1) * 500_000L
            }
        }
        requireRecording(selected.isNotEmpty(), "指定範囲に映像がありません。開始と終了を調整してください。")
        samples = selected
    }
}
