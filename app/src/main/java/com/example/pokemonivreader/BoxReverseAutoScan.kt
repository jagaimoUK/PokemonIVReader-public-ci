package com.example.pokemonivreader

import android.os.Handler
import android.os.SystemClock
import com.example.pokemonivreader.overlayqueue.GoHoldWorkflow

/**
 * Box CP reverse scanner:
 * 1. Scrolls down the 3-column box grid while collecting deduplicated CPs.
 * 2. Detects the bottom when scrolling no longer changes the screen.
 * 3. Taps the last valid card on the bottom row.
 * 4. Swipes right (reverse order) back to the first individual while assigning
 *    the collected CPs from tail to head during appraisal capture.
 */
internal class BoxReverseAutoScan(
    private val handler: Handler,
    private val port: Port,
    private val done: (String, Boolean) -> Unit,
) {
    data class BoxPageResult(
        val rows: List<BoxGridCpReader.BoxRow>,
        val lastTapPoint: Pair<Float, Float>?,
        val selection: BoxGridSelection.Marked? = null,
    )
    data class ResumeState(
        val collectedCps: List<Int?>,
        val cpIndex: Int,
        val saved: Int,
        val lastTapPoint: Pair<Float, Float>? = null,
        val unboundedReverse: Boolean = false,
        val lastSavedLabel: String? = null,
    )

    data class ScanSummary(
        val completed: Boolean,
        val reason: StopReason,
        val stage: Stage,
        val reasonDetail: String,
        val savedCount: Int,
        val collectedCount: Int,
        val pagesScanned: Int,
        val scrollAttempts: Int,
        val verificationReport: String,
    )

    enum class StopReason {
        COMPLETED, USER_STOP, FOREGROUND_LOST, BOX_EMPTY, SCROLL_FAILED,
        TAP_FAILED, FRAME_UNAVAILABLE, READ_FAILED, SWIPE_FAILED, CAPTURE_TIMEOUT, INDIVIDUAL_CHANGED,
        BOX_SELECTION_UNRESOLVED
    }

    enum class Stage {
        SCAN_BOX, READING_BOX_PAGE, CLEAR_BOX_SELECTION, WAIT_SCROLL, REVIEW_BOX_CPS, TAP_LAST, WAIT_DETAIL,
        CAPTURE_DETAIL, HOLDING, SWIPE_PREV, WAIT_PREV, STOPPED
    }

    enum class BoxCpDecision { STOP, CONTINUE, RETRY_LIST }

    interface Port {
        fun foreground(): Boolean
        fun frame(): ReaderAutoScan.Frame?
        fun readBoxPage(result: (BoxPageResult) -> Unit)
        fun boxSelection(marked: BoxGridSelection.Marked, after: Long): List<Pair<Float, Float>>? = null
        fun scrollBoxDown(result: (Boolean) -> Unit)
        fun scrollBox(up: Boolean, careful: Boolean, result: (Boolean) -> Unit) {
            if (up) result(false) else scrollBoxDown(result)
        }
        fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit)
        fun openAppraisal(result: (Boolean) -> Unit)
        fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit)
        fun captureDetail(frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                          result: (OverlayIvProcessor.Outcome) -> Unit) = capture(recordId, cpOverride, result)
        fun reviewMissingBoxCps(positions: List<String>, result: (BoxCpDecision) -> Unit) = result(BoxCpDecision.CONTINUE)
        fun readOpenIndividualCp(result: (Int?) -> Unit) = result(null)
        fun holdCurrent(
            expected: ReaderAutoScan.Frame,
            expectedCp: Int?,
            result: (GoHoldWorkflow.Result) -> Unit,
        ) {
            result(
                GoHoldWorkflow.Result(
                    false,
                    GoHoldWorkflow.Stage.DETAIL,
                    GoHoldWorkflow.Reason.CHANGED,
                )
            )
        }
        fun holdStatus(
            recordId: String,
            state: ReaderAutoScan.HoldState,
            result: GoHoldWorkflow.Result?,
        ): Boolean = true
        fun swipeRight(result: (Boolean) -> Unit)
        fun saved(recordId: String) {}
        fun saveCheckpoint(state: ResumeState) {}
        fun clearCheckpoint() {}
        fun hint(message: String)
        fun stopped(stage: Stage, reason: StopReason, saved: Int, collectedCps: Int) {}
        fun finished(summary: ScanSummary) {}
    }

    private var stage = Stage.SCAN_BOX
    private val collector = BoxGridCpReader.Collector()
    private var lastTapPoint: Pair<Float, Float>? = null
    private var collectedCps: List<Int?> = emptyList()
    private var cpIndex = -1
    private var unboundedReverse = false
    private var checkingResumeTarget = false
    private var lastSavedLabel: String? = null

    private var recordId = java.util.UUID.randomUUID().toString()
    private var saved = 0
    private var busy = false
    private var boxReadRetries = 0
    private var detailRetries = 0
    private var appraisalOpens = 0
    private var swipeRetries = 0
    private var pagesScanned = 0
    private var scrollAttempts = 0
    private var bottomConfirmRetries = 0
    private enum class BoxPass { FIRST, UP, DOWN }
    private var boxPass = BoxPass.FIRST
    private var checkingBottom = false
    private var proceedAfterBottomCheck = false
    private var carefulScroll = false
    private val captureHistory = mutableListOf<String>()

    private var scrollBaseline: ReaderAutoScan.Frame? = null
    private var detailBaseline: ReaderAutoScan.Frame? = null
    private var appraisalBeforeHold: ReaderAutoScan.Frame? = null
    private var holdFinishedAt = 0L
    private var candidate: ReaderAutoScan.Frame? = null
    private var actionAt = 0L
    private var unchangedAt = 0L
    private var detailWaitSince = -1L
    private var scanWaitSince = -1L
    private class BoxSelectionRecovery(
        val marked: BoxGridSelection.Marked,
        val started: Long,
        val proceed: () -> Unit,
    ) {
        val tapped = mutableSetOf<Pair<Float, Float>>()
        var afterTap = -1L
    }
    private var boxSelectionRecovery: BoxSelectionRecovery? = null

    private val tick = Runnable { poll() }
    private val captureTimeout = Runnable {
        val message = if (stage == Stage.HOLDING) "pendingタグの操作結果を確認できませんでした"
            else "解析の応答待ちで停止しました"
        stop(message, StopReason.CAPTURE_TIMEOUT)
    }

    private fun now() = SystemClock.elapsedRealtime()

    fun start(resumeState: ResumeState? = null) {
        if (resumeState != null && resumeState.unboundedReverse) {
            collectedCps = resumeState.collectedCps
            cpIndex = -1
            saved = resumeState.saved
            lastTapPoint = resumeState.lastTapPoint
            unboundedReverse = true
            val current = port.frame()
            if (current == null) {
                stop("現在の画面を確認できないため続行できません。評価画面を開いて再試行してください", StopReason.FRAME_UNAVAILABLE)
                return
            }
            detailBaseline = current
            swipeRetries = 0
            detailRetries = 0
            stage = Stage.SWIPE_PREV
            busy = true
            port.hint("未読の残り個体を先頭まで続行中（保存済み ${saved}体）…")
            port.swipeRight { ok ->
                if (stage != Stage.SWIPE_PREV) return@swipeRight
                busy = false
                if (!ok) {
                    stop("右スワイプを実行できませんでした", StopReason.SWIPE_FAILED)
                    return@swipeRight
                }
                actionAt = now()
                unchangedAt = 0L
                candidate = null
                stage = Stage.WAIT_PREV
                schedule(400L)
            }
            if (busy) schedule()
            return
        }
        if (resumeState != null && resumeState.collectedCps.isNotEmpty() &&
            resumeState.cpIndex in resumeState.collectedCps.indices) {
            collectedCps = resumeState.collectedCps
            cpIndex = resumeState.cpIndex
            saved = resumeState.saved
            lastTapPoint = resumeState.lastTapPoint
            lastSavedLabel = resumeState.lastSavedLabel
            unboundedReverse = false
            checkingResumeTarget = true
            detailWaitSince = now()
            appraisalOpens = 0
            detailRetries = 0
            candidate = null
            stage = Stage.WAIT_DETAIL
            val ordinal = collectedCps.size - cpIndex
            val expectedCp = collectedCps.getOrNull(cpIndex)
            port.hint("ボックス読取を再開（$ordinal/${collectedCps.size}体目" +
                (expectedCp?.let { "・CP$it" } ?: "") + "）")
            schedule(0)
            return
        }
        port.hint("ボックスCPを読み取り中…")
        schedule(0)
    }

    fun cancel() {
        stop("ボックスCP読み取りを停止しました", StopReason.USER_STOP)
    }

    private fun schedule(ms: Long = 300L) {
        handler.removeCallbacks(tick)
        if (stage != Stage.STOPPED) handler.postDelayed(tick, ms)
    }

    private fun buildReasonDetail(message: String, reason: StopReason): String {
        if (reason != StopReason.COMPLETED) return message
        if (unboundedReverse) {
            return "右スワイプで先頭付近まで読み取りを完了しました（累計保存 ${saved}体）"
        }
        val suspiciousSinglePage = pagesScanned <= 1 && scrollAttempts >= 1
        val warning = if (suspiciousSinglePage) {
            "\n※1ページ分（${collectedCps.size}件）のみで最下部判定されたため、途中で終わった可能性があります。"
        } else ""
        return "収集したCP ${collectedCps.size}件の先頭（1/${collectedCps.size}）まで読み取りを完了しました。" +
            "（${pagesScanned}ページ・スクロール${scrollAttempts}回確認）$warning"
    }

    private fun buildVerificationReport(reasonDetail: String, reason: StopReason): String = buildString {
        val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
            .format(java.util.Date())
        appendLine("=== ボックスCP読み取り検証リスト ===")
        appendLine("時刻: $ts")
        appendLine("結果: ${reason.name} / $reasonDetail")
        appendLine("保存数: $saved 体 / 収集CP数: ${collectedCps.size} 件 / 読取ページ: $pagesScanned / スクロール: $scrollAttempts 回")
        appendLine("残インデックス: ${if (cpIndex >= 0) "${cpIndex + 1}体残" else "0体残"}")
        appendLine()
        appendLine("[収集CPリスト（上から順 / 計${collectedCps.size}件）]")
        if (collectedCps.isEmpty()) {
            appendLine("（なし）")
        } else {
            collectedCps.forEachIndexed { idx, cp ->
                appendLine("${idx + 1}: ${cp?.let { "CP$it" } ?: "CP不明(null)"}")
            }
        }
        appendLine()
        appendLine("[カンマ区切り（数値のみ）]")
        appendLine(collectedCps.joinToString(", ") { it?.toString() ?: "?" }.ifBlank { "（なし）" })
        appendLine()
        appendLine("[ページ別スキャン履歴]")
        appendLine(collector.formatPageHistory())
        appendLine()
        appendLine("[逆順評価読取の割当履歴（下→上）]")
        if (captureHistory.isEmpty()) {
            appendLine("（なし）")
        } else {
            captureHistory.forEach { appendLine(it) }
        }
    }.trimEnd()

    private fun stop(message: String, reason: StopReason) {
        if (stage == Stage.STOPPED) return
        val stoppedAtStage = stage
        if (reason == StopReason.COMPLETED) {
            runCatching { port.clearCheckpoint() }
        } else if (!unboundedReverse && collectedCps.isNotEmpty() && cpIndex in collectedCps.indices) {
            runCatching { port.saveCheckpoint(ResumeState(collectedCps, cpIndex, saved, lastTapPoint, lastSavedLabel = lastSavedLabel)) }
        }
        if (collectedCps.isEmpty() && collector.rowCount() > 0) {
            collectedCps = collector.flattenedCps()
        }
        val reasonDetail = buildReasonDetail(message, reason)
        val report = buildVerificationReport(reasonDetail, reason)
        runCatching { port.stopped(stoppedAtStage, reason, saved, collectedCps.size) }
        runCatching {
            port.finished(
                ScanSummary(
                    completed = reason == StopReason.COMPLETED,
                    reason = reason,
                    stage = stoppedAtStage,
                    reasonDetail = reasonDetail,
                    savedCount = saved,
                    collectedCount = collectedCps.size,
                    pagesScanned = pagesScanned,
                    scrollAttempts = scrollAttempts,
                    verificationReport = report,
                )
            )
        }
        stage = Stage.STOPPED
        handler.removeCallbacks(tick)
        handler.removeCallbacks(captureTimeout)
        val resumeHint = if (reason != StopReason.COMPLETED && collectedCps.isNotEmpty() && cpIndex in collectedCps.indices) {
            val ordinal = collectedCps.size - cpIndex
            val nextCp = collectedCps[cpIndex]?.let { "CP$it" } ?: "一覧でCP未認識"
            "・次は${ordinal}/${collectedCps.size}体目（$nextCp）"
        } else ""
        done("$message（保存 $saved 体$resumeHint）", reason == StopReason.COMPLETED)
    }

    private fun poll() {
        if (stage == Stage.STOPPED) return
        if (!port.foreground()) {
            stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
            return
        }
        if (stage == Stage.WAIT_DETAIL && now() - detailWaitSince >= DETAIL_TIMEOUT_MS) {
            stop("評価画面を確認できませんでした。GOで対象個体の評価画面を開いてください", StopReason.FRAME_UNAVAILABLE)
            return
        }
        if (stage == Stage.CLEAR_BOX_SELECTION &&
            now() - checkNotNull(boxSelectionRecovery).started >= SCROLL_TIMEOUT_MS) {
            stopBoxSelection()
            return
        }
        if (busy) {
            schedule()
            return
        }
        val rawFrame = port.frame()
        val frame = rawFrame?.takeIf { now() - it.at in 0..900 }

        when (stage) {
            Stage.SCAN_BOX -> {
                val boxFrame = rawFrame
                if (boxFrame == null) {
                    if (scanWaitSince < 0L) scanWaitSince = now()
                    if (now() - scanWaitSince >= SCROLL_TIMEOUT_MS) {
                        stop("ボックス画面を取得できませんでした", StopReason.FRAME_UNAVAILABLE)
                    } else schedule()
                    return
                }
                scanWaitSince = -1L
                stage = Stage.READING_BOX_PAGE
                busy = true
                handler.postDelayed(captureTimeout, 20_000L)
                port.readBoxPage { page ->
                    if (stage != Stage.READING_BOX_PAGE) return@readBoxPage
                    handler.removeCallbacks(captureTimeout)
                    busy = false
                    if (!port.foreground()) {
                        stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                        return@readBoxPage
                    }
                    handleBoxPage(page, boxFrame)
                }
                if (busy) schedule()
            }
            Stage.READING_BOX_PAGE -> schedule()
            Stage.CLEAR_BOX_SELECTION -> continueBoxSelection()
            Stage.WAIT_SCROLL -> {
                if (frame == null || frame.at <= actionAt) {
                    if (now() - actionAt >= SCROLL_TIMEOUT_MS) {
                        stop("スクロール後の画面を確認できません", StopReason.FRAME_UNAVAILABLE)
                    } else schedule()
                    return
                }
                val before = scrollBaseline ?: run {
                    stop("スクロール前の画面を確認できません", StopReason.FRAME_UNAVAILABLE)
                    return
                }
                if (now() - actionAt >= SCROLL_TIMEOUT_MS) {
                    stop("スクロール後のボックス一覧が安定しませんでした", StopReason.FRAME_UNAVAILABLE)
                    return
                }
                if (!before.signature.same(frame.signature)) {
                    unchangedAt = 0L
                    val prev = candidate
                    if (prev != null && prev.signature.same(frame.signature) && frame.at - prev.at >= 350L) {
                        candidate = null
                        stage = Stage.SCAN_BOX
                        schedule(0L)
                    } else {
                        if (prev == null || !prev.signature.same(frame.signature)) candidate = frame
                        schedule()
                    }
                } else {
                    candidate = null
                    if (unchangedAt == 0L) unchangedAt = frame.at
                    if (frame.at - unchangedAt >= 1000L && now() - actionAt >= 1300L) {
                        if (bottomConfirmRetries < 1) {
                            bottomConfirmRetries++
                            port.hint("最下部を確認中…（再スクロール）")
                            performBoxScroll()
                        } else {
                            bottomConfirmRetries = 0
                            if (boxPass == BoxPass.UP) {
                                boxPass = BoxPass.DOWN
                                scrollBaseline = frame
                                performBoxScroll()
                            } else {
                                checkingBottom = true
                                stage = Stage.SCAN_BOX
                                schedule(BOX_RETRY_DELAY_MS)
                            }
                        }
                    } else {
                        schedule()
                    }
                }
            }
            Stage.REVIEW_BOX_CPS -> Unit
            Stage.TAP_LAST -> schedule()
            Stage.WAIT_DETAIL -> {
                if (frame == null) {
                    schedule()
                    return
                }
                if (checkingResumeTarget) {
                    val expectedCp = collectedCps[cpIndex]
                    if (expectedCp != null) {
                        busy = true
                        port.readOpenIndividualCp { observedCp ->
                            if (stage != Stage.WAIT_DETAIL) return@readOpenIndividualCp
                            busy = false
                            if (observedCp != null && observedCp != expectedCp) {
                                stop("再開する個体はCP${expectedCp}です。GOで開いている個体はCP${observedCp}です",
                                    StopReason.INDIVIDUAL_CHANGED)
                            } else {
                                checkingResumeTarget = false
                                schedule(0L)
                            }
                        }
                        if (busy) schedule()
                        return
                    }
                    checkingResumeTarget = false
                }
                if (frame.appraisal) {
                    if (frame.at <= holdFinishedAt) {
                        schedule()
                        return
                    }
                    val prev = candidate
                    if (prev == null || !prev.signature.same(frame.signature)) {
                        candidate = frame
                        schedule()
                        return
                    }
                    if (frame.at - prev.at < 350L) { schedule(); return }
                    candidate = null
                    val beforeHold = appraisalBeforeHold
                    if (beforeHold != null) {
                        if (!ReaderSceneFingerprint.sameAfterHold(beforeHold.signature, frame.signature)) {
                            stop("pending付与後に表示が変わりました。GOで次の個体を開いてください", StopReason.INDIVIDUAL_CHANGED)
                            return
                        }
                        appraisalBeforeHold = null
                        swipeToPrevious(frame)
                        return
                    }
                    if (detailRetries > 0 && detailBaseline?.signature?.same(frame.signature) != true) {
                        stop("再読取の前に表示が変わりました。GOで対象個体を開いてください", StopReason.INDIVIDUAL_CHANGED)
                        return
                    }
                    detailBaseline = frame
                    appraisalOpens = 0
                    captureCurrentDetail(frame)
                    return
                }
                if (appraisalOpens >= MAX_APPRAISAL_OPENS) {
                    stop("評価画面を開けませんでした", StopReason.FRAME_UNAVAILABLE)
                    return
                }
                appraisalOpens++
                busy = true
                port.openAppraisal { ok ->
                    if (stage == Stage.STOPPED) return@openAppraisal
                    busy = false
                    if (stage == Stage.WAIT_DETAIL) schedule(if (ok) 900L else 700L)
                }
                if (busy) schedule()
            }
            Stage.CAPTURE_DETAIL, Stage.HOLDING -> schedule()
            Stage.SWIPE_PREV -> schedule()
            Stage.WAIT_PREV -> {
                if (frame == null || frame.at <= actionAt) {
                    if (now() - actionAt >= SCROLL_TIMEOUT_MS) {
                        stop("右スワイプ後の画面を確認できません", StopReason.FRAME_UNAVAILABLE)
                    } else schedule()
                    return
                }
                val before = detailBaseline ?: run {
                    stop("移動前の画面を確認できません", StopReason.FRAME_UNAVAILABLE)
                    return
                }
                if (!frame.appraisal) {
                    candidate = null
                    unchangedAt = 0L
                    if (now() - actionAt >= SCROLL_TIMEOUT_MS) {
                        stop("右スワイプ後の評価画面を確認できません", StopReason.FRAME_UNAVAILABLE)
                    } else schedule()
                    return
                }
                if (!before.signature.same(frame.signature)) {
                    unchangedAt = 0L
                    val prev = candidate
                    if (prev != null && prev.signature.same(frame.signature) && frame.at - prev.at >= 400L) {
                        candidate = null
                        detailBaseline = frame
                        recordId = java.util.UUID.randomUUID().toString()
                        detailRetries = 0
                        swipeRetries = 0
                        captureCurrentDetail(frame)
                    } else {
                        if (prev == null || !prev.signature.same(frame.signature)) candidate = frame
                        schedule()
                    }
                } else {
                    candidate = null
                    if (unchangedAt == 0L) unchangedAt = frame.at
                    if (frame.at - unchangedAt >= 1400L && now() - actionAt >= 1800L) {
                        if (!unboundedReverse && cpIndex < 0) {
                            stop("先頭まで逆順読み取りを完了しました", StopReason.COMPLETED)
                        } else if (swipeRetries < MAX_SWIPE_RETRIES) {
                            swipeRetries++
                            stage = Stage.SWIPE_PREV
                            busy = true
                            port.hint("右スワイプを再試行中 ($swipeRetries/$MAX_SWIPE_RETRIES)")
                            port.swipeRight { ok ->
                                if (stage != Stage.SWIPE_PREV) return@swipeRight
                                busy = false
                                if (!ok) {
                                    stop("右スワイプを実行できませんでした", StopReason.SWIPE_FAILED)
                                    return@swipeRight
                                }
                                actionAt = now()
                                unchangedAt = 0L
                                candidate = null
                                stage = Stage.WAIT_PREV
                                schedule(400L)
                            }
                            if (busy) schedule()
                        } else if (unboundedReverse) {
                            stop("先頭まで逆順読み取りを完了しました", StopReason.COMPLETED)
                        } else {
                            stop("右スワイプ後の移動を確認できません（残 ${cpIndex + 1}体）", StopReason.SWIPE_FAILED)
                        }
                    } else {
                        schedule()
                    }
                }
            }
            Stage.STOPPED -> Unit
        }
    }

    private fun handleBoxPage(page: BoxPageResult, frame: ReaderAutoScan.Frame) {
        val incompleteRow = page.rows.any { row -> row.cps.take(row.cps.indexOfLast { it != null } + 1).any { it == null } }
        val unread = page.rows.isEmpty() || (checkingBottom &&
            (page.lastTapPoint == null || !collector.repairPage(page.rows, atBottom = true)))
        if (unread || (!checkingBottom && incompleteRow && boxReadRetries == 0)) {
            if (++boxReadRetries < MAX_RETRIES) {
                port.hint("ボックス一覧の表示が落ち着いてから再読取します")
                stage = Stage.SCAN_BOX
                schedule(BOX_RETRY_DELAY_MS)
                return
            }
            if (unread) {
                stop("ボックス一覧を確認できません。下側の通知が消えてから再試行してください", StopReason.BOX_EMPTY)
                return
            }
        }
        val retried = boxReadRetries > 0
        boxReadRetries = 0
        pagesScanned++
        if (checkingBottom) {
            checkingBottom = false
            lastTapPoint = page.lastTapPoint
            beginReverseFromBottom(page.selection)
            return
        }
        if (boxPass == BoxPass.FIRST) collector.appendPage(page.rows) else collector.repairPage(page.rows)
        bottomConfirmRetries = 0
        carefulScroll = retried || incompleteRow || page.rows.last().cps.any { it == null }
        clearBoxSelection(page.selection) {
            scrollBaseline = port.frame() ?: frame
            port.hint(if (boxPass == BoxPass.FIRST) "ボックスCP収集中（${collector.flattenedCps().size}件）"
                else "ボックス一覧をゆっくり再読取中")
            performBoxScroll()
        }
    }

    private fun startBoxRescan() {
        val frame = port.frame() ?: run {
            stop("再読取するボックス一覧を確認できませんでした", StopReason.FRAME_UNAVAILABLE)
            return
        }
        boxPass = BoxPass.UP
        bottomConfirmRetries = 0
        scrollBaseline = frame
        stage = Stage.SCAN_BOX
        performBoxScroll()
    }

    private fun performBoxScroll() {
        scrollAttempts++
        busy = true
        port.scrollBox(up = boxPass == BoxPass.UP, careful = carefulScroll || boxPass != BoxPass.FIRST) { ok ->
            if (stage == Stage.STOPPED) return@scrollBox
            busy = false
            if (!ok) {
                stop("ボックスのスクロールに失敗しました", StopReason.SCROLL_FAILED)
                return@scrollBox
            }
            actionAt = now()
            unchangedAt = 0L
            candidate = null
            stage = Stage.WAIT_SCROLL
            schedule(450L)
        }
        if (busy) schedule()
    }

    private fun beginReverseFromBottom(selection: BoxGridSelection.Marked?) {
        collectedCps = collector.flattenedCps()
        val tap = lastTapPoint
        if (collectedCps.isEmpty() || tap == null) {
            stop("ボックスのCPまたは最終カード位置を特定できませんでした", StopReason.BOX_EMPTY)
            return
        }
        val missing = collectedCps.indices.filter { collectedCps[it] == null }
        if (missing.isEmpty() || proceedAfterBottomCheck) {
            openLastCard(tap, selection)
            return
        }
        stage = Stage.REVIEW_BOX_CPS
        val positions = missing.map { index ->
            BoxReverseCheckpoint.missingCpPosition(collectedCps, index)
        }
        port.reviewMissingBoxCps(positions) { decision ->
            if (stage != Stage.REVIEW_BOX_CPS) return@reviewMissingBoxCps
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@reviewMissingBoxCps
            }
            when (decision) {
                BoxCpDecision.STOP -> stop("評価の読み取りを開始せず停止しました", StopReason.USER_STOP)
                BoxCpDecision.CONTINUE -> {
                    // The list may have shifted while the dialog was visible.
                    proceedAfterBottomCheck = true
                    checkingBottom = true
                    stage = Stage.SCAN_BOX
                    schedule(350L)
                }
                BoxCpDecision.RETRY_LIST -> startBoxRescan()
            }
        }
    }

    private fun openLastCard(tap: Pair<Float, Float>, selection: BoxGridSelection.Marked?) {
        cpIndex = collectedCps.lastIndex
        runCatching { port.saveCheckpoint(ResumeState(collectedCps, cpIndex, saved, lastTapPoint, lastSavedLabel = lastSavedLabel)) }
        clearBoxSelection(selection) { tapLastCard(tap) }
    }

    private fun clearBoxSelection(marked: BoxGridSelection.Marked?, proceed: () -> Unit) {
        if (marked == null) {
            proceed()
            return
        }
        boxSelectionRecovery = BoxSelectionRecovery(marked, now(), proceed)
        stage = Stage.CLEAR_BOX_SELECTION
        port.hint("ボックスの選択済み個体を解除します")
        continueBoxSelection()
    }

    private fun continueBoxSelection() {
        val recovery = checkNotNull(boxSelectionRecovery)
        if (port.frame()?.appraisal == true) {
            stopBoxSelection()
            return
        }
        val selected = port.boxSelection(recovery.marked, recovery.afterTap)
        if (selected == null || selected.any { it in recovery.tapped }) {
            // Use only the running capture stream. Never tap a selection twice on
            // a frame where a previous tap has not yet taken effect.
            schedule()
            return
        }
        if (selected.any { it !in recovery.marked.points }) {
            stopBoxSelection()
            return
        }
        val point = selected.firstOrNull()
        if (point == null) {
            if (recovery.tapped.isEmpty()) {
                stopBoxSelection()
                return
            }
            boxSelectionRecovery = null
            recovery.proceed()
            return
        }
        recovery.tapped += point
        busy = true
        port.tapPoint(point.first, point.second) { ok ->
            if (stage != Stage.CLEAR_BOX_SELECTION) return@tapPoint
            busy = false
            if (!ok) stopBoxSelection()
            else {
                recovery.afterTap = now()
                schedule(0)
            }
        }
        if (busy) schedule()
    }

    private fun stopBoxSelection() =
        stop("ボックスの選択を解除できませんでした。GOで薄緑の選択を解除してください", StopReason.BOX_SELECTION_UNRESOLVED)

    private fun tapLastCard(tap: Pair<Float, Float>) {
        stage = Stage.TAP_LAST
        port.hint("最下部到達（計${collectedCps.size}体）・最後の個体を開きます")
        busy = true
        port.tapPoint(tap.first, tap.second) { ok ->
            if (stage != Stage.TAP_LAST) return@tapPoint
            busy = false
            if (!ok) {
                stop("最後の個体をタップできませんでした", StopReason.TAP_FAILED)
                return@tapPoint
            }
            detailWaitSince = now()
            appraisalOpens = 0
            candidate = null
            stage = Stage.WAIT_DETAIL
            schedule(1000L)
        }
        if (busy) schedule()
    }

    private fun captureCurrentDetail(current: ReaderAutoScan.Frame) {
        stage = Stage.CAPTURE_DETAIL
        val expectedCp = if (unboundedReverse) null else collectedCps.getOrNull(cpIndex)
        val ordinal = if (unboundedReverse) saved + 1 else collectedCps.size - cpIndex
        port.hint(
            if (unboundedReverse) "続きを逆順読取 累計${ordinal}体目"
            else "逆順読取 $ordinal/${collectedCps.size}体目" + (expectedCp?.let { " (CP$it)" } ?: "")
        )
        busy = true
        handler.postDelayed(captureTimeout, 30_000L)
        port.captureDetail(current, recordId, expectedCp) { outcome ->
            if (stage != Stage.CAPTURE_DETAIL) return@captureDetail
            handler.removeCallbacks(captureTimeout)
            busy = false
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@captureDetail
            }
            val resolvedCp = expectedCp ?: outcome.displayCp?.takeIf { outcome.cpCandidates.size <= 1 }
            if (!unboundedReverse && expectedCp == null && resolvedCp != null) {
                collectedCps = collectedCps.toMutableList().apply { this[cpIndex] = resolvedCp }
            }
            if (outcome.phase != OverlayIvProcessor.Phase.SAVED) {
                detailRetries++
                if (detailRetries < MAX_RETRIES) {
                    port.hint("評価を再読取中（${outcome.text}）")
                    stage = Stage.WAIT_DETAIL
                    detailWaitSince = now()
                    candidate = null
                    schedule(700L)
                    return@captureDetail
                }
                stage = Stage.HOLDING
                port.hint("評価解析に失敗したため #pending タグを付けてスキップします…")
                busy = true
                handler.postDelayed(captureTimeout, GoHoldWorkflow.SCANNER_TIMEOUT_MS)
                port.holdCurrent(current, resolvedCp) { holdOutcome ->
                    if (stage != Stage.HOLDING) return@holdCurrent
                    handler.removeCallbacks(captureTimeout)
                    busy = false
                    if (!port.foreground()) {
                        stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                        return@holdCurrent
                    }
                    if (holdOutcome.tagged) {
                        port.holdStatus(recordId, ReaderAutoScan.HoldState.TAGGED, holdOutcome)
                        captureHistory.add(
                            "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                                "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> FAILED(${outcome.phase.name}) / #pending付与スキップ"
                        )
                        advanceAfterDetail(current, reopenAfterHold = true)
                    } else {
                        port.holdStatus(recordId, ReaderAutoScan.HoldState.TAG_FAILED, holdOutcome)
                        captureHistory.add(
                            "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                                "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> FAILED(${outcome.phase.name}) / HOLD_FAILED(${holdOutcome.stage.name}/${holdOutcome.reason.name})"
                        )
                        stop(
                            "評価の解析に失敗し、#pendingタグも付けられませんでした（${holdOutcome.stage.name}/${holdOutcome.reason.name}）\n${outcome.text}",
                            StopReason.READ_FAILED,
                        )
                    }
                }
                if (busy) schedule()
                return@captureDetail
            }
            captureHistory.add(
                "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                    "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> SAVED(結果=${outcome.displayCp?.let { "CP$it" } ?: "未認識"})"
            )
            saved++
            val name = outcome.speciesName?.takeIf { it.isNotBlank() && it != "要確認" }
            lastSavedLabel = listOfNotNull("${ordinal}体目", name, resolvedCp?.let { "CP$it" }).joinToString("・")
            port.saved(recordId)
            advanceAfterDetail(current)
        }
        if (busy) schedule()
    }

    private fun advanceAfterDetail(current: ReaderAutoScan.Frame, reopenAfterHold: Boolean = false) {
        if (!unboundedReverse) {
            cpIndex--
            if (cpIndex < 0) {
                stop("ボックスCP逆順読み取りを完了しました", StopReason.COMPLETED)
                return
            }
            runCatching { port.saveCheckpoint(ResumeState(collectedCps, cpIndex, saved, lastTapPoint, lastSavedLabel = lastSavedLabel)) }
        }
        if (reopenAfterHold) {
            appraisalBeforeHold = current
            holdFinishedAt = now()
            detailWaitSince = holdFinishedAt
            appraisalOpens = 0
            candidate = null
            stage = Stage.WAIT_DETAIL
            port.hint("pending付与済み・次の個体へ移動する準備中")
            schedule()
        } else swipeToPrevious(current)
    }

    private fun swipeToPrevious(current: ReaderAutoScan.Frame) {
        detailBaseline = current
        swipeRetries = 0
        stage = Stage.SWIPE_PREV
        busy = true
        port.swipeRight { ok ->
            if (stage != Stage.SWIPE_PREV) return@swipeRight
            busy = false
            if (!ok) {
                stop("右スワイプを実行できませんでした", StopReason.SWIPE_FAILED)
                return@swipeRight
            }
            actionAt = now()
            unchangedAt = 0L
            candidate = null
            stage = Stage.WAIT_PREV
            schedule(400L)
        }
        if (busy) schedule()
    }

    companion object {
        private const val BOX_RETRY_DELAY_MS = 1_400L
        private const val MAX_RETRIES = 3
        private const val MAX_SWIPE_RETRIES = 2
        private const val MAX_APPRAISAL_OPENS = 7
        private const val SCROLL_TIMEOUT_MS = 10_000L
        private const val DETAIL_TIMEOUT_MS = 15_000L
    }
}
