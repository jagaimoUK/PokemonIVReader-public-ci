package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattleLocalDiagnosticLogTest {
    private val log = BattleLocalDiagnosticLog
    private val stage = BattleLocalDiagnosticLog.Stage.BOUNDARY
    private val started = BattleLocalDiagnosticLog.Result.STARTED
    private val success = BattleLocalDiagnosticLog.Result.SUCCESS
    private val failure = BattleLocalDiagnosticLog.Result.FAILURE
    private val canceled = BattleLocalDiagnosticLog.Result.CANCELED
    private val none = BattleLocalDiagnosticLog.Reason.NONE

    @Test fun finiteHistoryAppendOrder() {
        var rows = emptyList<BattleLocalDiagnosticLog.Entry>()
        for (i in 0..74) rows = log.append(rows, log.entry(1000L-i, i*1000L, 0, stage, success, none))
        assertEquals(50, rows.size)
        assertEquals(975L, rows.first().wallMs)
        assertEquals(926L, rows.last().wallMs)
        assertEquals(rows, log.decode(log.encode(rows)))
        assertTrue(log.encode(rows).toByteArray().size <= log.MAX_BYTES)
    }
    @Test fun startFinishDurationAndRelativeMinutes() {
        val token = log.startToken(stage, 60_000L, 0L, 120_000L)
        val row = log.finishEntry(token, 1000L, 61_234L, success, none)!!
        assertEquals(61_234L, row.relativeMs)
        assertEquals(1234L, row.durationMs)
        assertEquals(120_000L, row.video.durationMs)
        assertTrue(row.copyText().contains("相対: 1.02 分"))
        assertTrue(row.copyText().contains("所要: 1.234 秒"))
        assertTrue(row.copyText().contains("動画長: 120000 ms"))
    }
    @Test fun canceledFailureNormalized() {
        val a = log.entry(1, 10, 0, stage, canceled, none)
        val b = log.entry(2, 20, 0, stage, failure, none)
        val c = log.entry(3, 30, 0, stage, BattleLocalDiagnosticLog.Result.NO_CANDIDATE, none)
        assertEquals(BattleLocalDiagnosticLog.Reason.USER_CANCELLED, a.reason)
        assertEquals(BattleLocalDiagnosticLog.Reason.INTERNAL_ERROR, b.reason)
        assertEquals(BattleLocalDiagnosticLog.Reason.NO_BOUNDARY, c.reason)
        assertTrue(a.copyText().contains("取消・中断"))
    }
    @Test fun explicitReasonAndOnlyOneTerminal() {
        val token = log.startToken(stage, 100, 0)
        assertNull(log.finishEntry(token, 1, 101, started, none))
        val row = log.finishEntry(token, 1, 102, failure, BattleLocalDiagnosticLog.Reason.NO_VIDEO_TRACK)!!
        assertEquals(BattleLocalDiagnosticLog.Reason.NO_VIDEO_TRACK, row.reason)
        assertNull(log.finishEntry(token, 1, 103, canceled, none))
    }
    @Test fun monotonicRollbackAndBoundedDuration() {
        val row = log.entry(-1, 0, 400, stage, success, none, 400)
        assertEquals(0L, row.wallMs)
        assertEquals(0L, row.relativeMs)
        assertEquals(0L, row.durationMs)
        val huge = log.entry(1, Long.MAX_VALUE, 0, stage, failure, none, 0)
        assertEquals(86_400_000L, huge.relativeMs)
        assertEquals(86_400_000L, huge.durationMs)
    }
    @Test fun rejectInjectedStringsMalformedUnknownReason() {
        val injected = "1\t2\tBOUNDARY\tFAILURE\tcontent://private/video.mp4\t3"
        val bad = "1\t2\tBOUNDARY\tSTARTED\tNONE\t3"
        assertTrue(log.decode(injected).isEmpty())
        assertTrue(log.decode(bad).isEmpty())
        assertTrue(log.decode("1\t2\tBOUNDARY\tFAILURE\tNONE\t3").isEmpty())
        assertTrue(log.decode("x".repeat(log.MAX_BYTES + 1)).isEmpty())
    }
    @Test fun safeDetailsAndWindowValidation() {
        val token = log.startToken(stage, 1, 0, 1000)
        val e = log.finishEntry(token, 1, 20, failure, BattleLocalDiagnosticLog.Reason.WINDOW_REJECTED,
            windowStartMs=100, windowEndMs=900, scanned=12, resultCount=0)!!
        assertEquals(1000L, e.video.durationMs)
        assertEquals(100L, e.video.windowStartMs)
        assertEquals(900L, e.video.windowEndMs)
        assertEquals(12, e.video.scanned)
        assertEquals(0, e.video.resultCount)
        assertEquals(listOf(e), log.decode(log.encode(listOf(e))))
        val bad = log.detail(500, 300, 900, -1, 1000001)
        assertNull(bad.windowStartMs);assertNull(bad.windowEndMs);assertNull(bad.scanned);assertNull(bad.resultCount)
        assertNull(log.detail(Long.MAX_VALUE).durationMs)
        assertNull(log.detail(500, 300, null).windowStartMs)
        assertTrue(log.decode("1\t2\tBOUNDARY\tFAILURE\tWINDOW_REJECTED\t3\t500\t300\t900\t0\t0").isEmpty())
    }
    @Test fun optionalDetailsNeverLeakPath() {
        val row = log.entry(10, 20, 0, stage, failure, BattleLocalDiagnosticLog.Reason.SOURCE_UNAVAILABLE)
        val copy = row.copyText()
        assertTrue(copy.contains("動画長: 不明"))
        assertFalse(copy.contains("content://"))
        assertFalse(copy.contains("/storage/"))
        assertFalse(copy.contains("http"))
        assertEquals(listOf(row), log.decode(log.encode(listOf(row))))
    }
    @Test fun legacySixFieldRecordsDecodeSafely() {
        assertEquals(1, log.decode("1\t2\tBOUNDARY\tSUCCESS\tNONE\t3").size)
        val e=log.decode("1\t2\tBOUNDARY\tSUCCESS\tNONE\t3").single()
        assertNull(e.video.durationMs)
    }
}
