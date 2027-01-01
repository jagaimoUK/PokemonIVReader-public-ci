package com.example.pokemonivreader

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Typed local-only recording diagnostics; no input/exception strings or media identifiers. */
internal object BattleLocalDiagnosticLog {
    const val MAX_ENTRIES = 50
    const val MAX_BYTES = 16_384
    private const val MAX_ELAPSED_MS = 86_400_000L

    enum class Stage(val label: String) {
        IMPORT("録画読み込み"), BOUNDARY("試合区間検出"), ANALYSIS("区間分析"),
        CLIP_SAVE("動画切り出し保存"), JSON_SAVE("分析JSON保存"), SCREEN("画面")
    }
    enum class Result(val label: String) {
        STARTED("開始"), SUCCESS("成功"), FAILURE("失敗"), CANCELED("取消・中断"), NO_CANDIDATE("候補なし")
    }
    enum class Reason {
        NONE, USER_CANCELLED, SOURCE_UNAVAILABLE, INVALID_SOURCE, NO_VIDEO_TRACK,
        DECODER_ERROR, TIMEOUT, NO_BOUNDARY, AMBIGUOUS_BOUNDARY, UNSUPPORTED_FORMAT,
        STORAGE_ERROR, PERMISSION_DENIED, INTERRUPTED, INTERNAL_ERROR,
        DURATION_UNAVAILABLE, WINDOW_REJECTED, SCAN_LIMIT, EMPTY_SAMPLE, PTS_INVALID
    }

    data class Entry(
        val wallMs: Long, val relativeMs: Long, val stage: Stage, val result: Result,
        val reason: Reason, val durationMs: Long, val video: Detail
    ) {
        fun copyText(): String {
            val localTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date(wallMs))
            val relativeMinutes = String.format(Locale.ROOT, "%.2f", relativeMs / 60_000.0)
            val seconds = String.format(Locale.ROOT, "%.3f", durationMs / 1000.0)
            val detail = buildString {
                append("\n動画長: "); append(video.durationMs?.let { "$it ms" } ?: "不明")
                if (video.windowStartMs != null && video.windowEndMs != null) append("\n走査範囲: ${video.windowStartMs}〜${video.windowEndMs} ms")
                video.scanned?.let { append("\n走査済み数: $it") }
                video.resultCount?.let { append("\n結果数: $it") }
            }
            return "時刻: $localTime\n相対: $relativeMinutes 分\n段階: ${stage.label}\n結果: ${result.label}\n原因コード: ${reason.name}\n所要: $seconds 秒$detail"
        }
    }

    data class Detail(
        val durationMs: Long?, val windowStartMs: Long?, val windowEndMs: Long?,
        val scanned: Int?, val resultCount: Int?
    )

    /** Numeric-only optional details; invalid values become unknown, never clipped into fake evidence. */
    internal fun detail(durationMs: Long? = null, windowStartMs: Long? = null, windowEndMs: Long? = null,
                        scanned: Int? = null, resultCount: Int? = null): Detail {
        val duration = durationMs?.takeIf { it in 1..MAX_ELAPSED_MS }
        val validWindow = windowStartMs != null && windowEndMs != null &&
            windowStartMs >= 0L && windowStartMs < windowEndMs &&
            windowEndMs <= MAX_ELAPSED_MS && (duration == null || windowEndMs <= duration)
        return Detail(duration, if (validWindow) windowStartMs else null, if (validWindow) windowEndMs else null,
            scanned?.takeIf { it in 0..1_000_000 }, resultCount?.takeIf { it in 0..1_000_000 })
    }

    class Token internal constructor(
        internal val stage: Stage, internal val startedElapsedMs: Long,
        internal val runStartedElapsedMs: Long, internal val videoDurationMs: Long?
    ) {
        internal val finished = AtomicBoolean(false)
    }

    private fun elapsed(now: Long, start: Long): Long {
        // A monotonic clock may reset at reboot; never subtract into a negative or overflow.
        return if (now < 0L || start < 0L || now < start) 0L else (now - start).coerceAtMost(MAX_ELAPSED_MS)
    }

    internal fun entry(
        wallMs: Long, nowElapsedMs: Long, runStartedElapsedMs: Long, stage: Stage,
        result: Result, reason: Reason, durationStartedElapsedMs: Long? = null, video: Detail = detail()
    ): Entry {
        val normalizedReason = when (result) {
            Result.STARTED, Result.SUCCESS -> Reason.NONE
            Result.FAILURE -> if (reason == Reason.NONE) Reason.INTERNAL_ERROR else reason
            Result.CANCELED -> if (reason == Reason.NONE) Reason.USER_CANCELLED else reason
            Result.NO_CANDIDATE -> if (reason == Reason.NONE) Reason.NO_BOUNDARY else reason
        }
        return Entry(
            wallMs.coerceAtLeast(0L), elapsed(nowElapsedMs, runStartedElapsedMs),
            stage, result, normalizedReason,
            if (result == Result.STARTED || durationStartedElapsedMs == null) 0L
                else elapsed(nowElapsedMs, durationStartedElapsedMs), video
        )
    }

    internal fun startToken(stage: Stage, nowElapsedMs: Long, runStartedElapsedMs: Long, durationMs: Long? = null): Token =
        Token(stage, nowElapsedMs, runStartedElapsedMs, detail(durationMs).durationMs)

    internal fun finishEntry(
        token: Token, wallMs: Long, nowElapsedMs: Long, result: Result, reason: Reason,
        durationMs: Long? = null, windowStartMs: Long? = null, windowEndMs: Long? = null,
        scanned: Int? = null, resultCount: Int? = null
    ): Entry? {
        if (result == Result.STARTED || !token.finished.compareAndSet(false, true)) return null
        return entry(wallMs, nowElapsedMs, token.runStartedElapsedMs, token.stage, result, reason, token.startedElapsedMs,
            detail(durationMs ?: token.videoDurationMs, windowStartMs, windowEndMs, scanned, resultCount))
    }

    // Oldest first on disk, append order (not wall-clock sort).
    internal fun append(old: List<Entry>, entry: Entry): List<Entry> =
        (old.takeLast(MAX_ENTRIES - 1) + entry)

    internal fun encode(entries: List<Entry>): String =
        entries.takeLast(MAX_ENTRIES).joinToString("\n") {
            listOf(it.wallMs, it.relativeMs, it.stage.name, it.result.name, it.reason.name, it.durationMs,
                it.video.durationMs ?: "", it.video.windowStartMs ?: "", it.video.windowEndMs ?: "",
                it.video.scanned ?: "", it.video.resultCount ?: "")
                .joinToString("\t")
        }

    internal fun decode(text: String): List<Entry> {
        if (text.length > MAX_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return emptyList()
        return text.lineSequence().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 6 && f.size != 11) return@mapNotNull null
            val wall = f[0].toLongOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
            val relative = f[1].toLongOrNull()?.takeIf { it in 0..MAX_ELAPSED_MS } ?: return@mapNotNull null
            val stage = Stage.entries.find { it.name == f[2] } ?: return@mapNotNull null
            val result = Result.entries.find { it.name == f[3] } ?: return@mapNotNull null
            val reason = Reason.entries.find { it.name == f[4] } ?: return@mapNotNull null
            val duration = f[5].toLongOrNull()?.takeIf { it in 0..MAX_ELAPSED_MS } ?: return@mapNotNull null
            // Reject structurally valid but inconsistent records, do not display fabricated outcomes.
            if ((result == Result.STARTED && (duration != 0L || reason != Reason.NONE)) ||
                (result == Result.SUCCESS && reason != Reason.NONE) ||
                (result != Result.STARTED && result != Result.SUCCESS && reason == Reason.NONE)) return@mapNotNull null
            val video = if (f.size == 6) detail() else {
                // Empty is unknown, nonempty nonnumeric or out-of-bounds is rejected.
                val optional = f.drop(6)
                if (optional.any { it.isNotEmpty() && it.toLongOrNull() == null }) return@mapNotNull null
                val d = detail(f[6].toLongOrNull(), f[7].toLongOrNull(), f[8].toLongOrNull(),
                    f[9].toIntOrNull(), f[10].toIntOrNull())
                val encoded = listOf(d.durationMs, d.windowStartMs, d.windowEndMs, d.scanned, d.resultCount).map { it?.toString() ?: "" }
                if (encoded != optional) return@mapNotNull null
                d
            }
            Entry(wall, relative, stage, result, reason, duration, video)
        }.toList().takeLast(MAX_ENTRIES)
    }
}
