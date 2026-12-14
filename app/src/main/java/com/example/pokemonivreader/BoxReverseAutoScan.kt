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
    data class BoxSlotReference(
        val imagePath: String,
        val targetRect: FloatArray,
        val labelRect: FloatArray,
        val capturedAtMs: Long,
        val observedStatus: BoxSlotStatus.Observation? = null,
    ) {
        val statusHint: BoxSlotStatus get() = observedStatus?.hint ?: BoxSlotStatus.UNKNOWN
    }

    data class BoxReferenceSnapshot(
        val imagePath: String,
        val capturedAtMs: Long,
        val slotTargetRects: Map<Pair<Int, Int>, FloatArray>,
        val slotLabelRects: Map<Pair<Int, Int>, FloatArray>,
    )

    data class BoxAttemptLog(
        val attemptId: String,
        val sessionId: String,
        val kind: String,
        val stage: Stage,
        val reason: String,
        val collected: Int,
        val missing: Int,
        val saved: Int,
        val nextIndex: Int,
        val trace: String,
        val failed: Boolean,
        val userStop: Boolean = false,
    )

    data class BoxPageResult(
        val rows: List<BoxGridCpReader.BoxRow>,
        val lastTapPoint: Pair<Float, Float>?,
        val selection: BoxGridSelection.Marked? = null,
        val cardTapPoint: (Int, Int) -> Pair<Float, Float>? = { _, _ -> null },
        val recover: ((Set<BoxGridCpReader.Slot>, (BoxPageResult) -> Unit) -> Unit)? = null,
        val rowTolerance: Int = 12,
        val frame: ReaderAutoScan.Frame? = null,
        val diagnostics: List<String> = emptyList(),
        val referenceSnapshot: BoxReferenceSnapshot? = null,
        val bottomButtonZoneY: Int = Int.MAX_VALUE,
        val statuses: Map<BoxGridCpReader.Slot, BoxSlotStatus.Observation> = emptyMap(),
    )
    data class SavedSlotRecord(val cp: Int, val recordId: String)

    data class ResumeState(
        val collectedCps: List<Int?>,
        val cpIndex: Int,
        val saved: Int,
        val lastTapPoint: Pair<Float, Float>? = null,
        val unboundedReverse: Boolean = false,
        val lastSavedLabel: String? = null,
        val collectingCps: Boolean = false,
        val collectionComplete: Boolean = true,
        val uncollectedPage: Boolean = false,
        val readSlots: Set<Int>? = null,
        val pendingPage: Boolean = false,
        val excludedSlots: Set<Int> = emptySet(),
        val slotStatuses: Map<Int, BoxSlotStatus.Observation> = emptyMap(),
        val savedRecords: Map<Int, SavedSlotRecord> = emptyMap(),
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
        BOX_SELECTION_UNRESOLVED, BOX_INCOMPLETE, CP_RESET
    }

    enum class Stage {
        SCAN_BOX, READING_BOX_PAGE, CLEAR_BOX_SELECTION, WAIT_SCROLL, REVIEW_BOX_CPS, TAP_LAST, WAIT_DETAIL,
        CAPTURE_DETAIL, REVIEW_DETAIL, HOLDING, SWIPE_PREV, WAIT_PREV, STOPPED
    }

    data class DetailReviewRequest(
        val recordId: String,
        val diagnosticText: String,
        val displayIv: String?,
        val displayCp: Int?,
        val ordinal: Int,
        val totalCount: Int,
        val cpCandidates: List<Int> = emptyList(),
        val formCandidates: List<Pair<String, String>> = emptyList(),
    )

    sealed interface DetailReviewDecision {
        data class Resolved(val speciesName: String?, val resolvedCp: Int? = null) : DetailReviewDecision
        data class SkipWithPending(val autoPendingForSession: Boolean = false) : DetailReviewDecision
        data object Stop : DetailReviewDecision
    }

    sealed interface BoxCpDecision {
        data object Stop : BoxCpDecision
        data object Recollect : BoxCpDecision
        data object ContinueCollection : BoxCpDecision
        data object StartIv : BoxCpDecision
        data object Reset : BoxCpDecision
        data object RestartFromBeginning : BoxCpDecision
        data class EnterCp(val index: Int, val cp: Int) : BoxCpDecision
        data class EditCp(val index: Int, val cp: Int) : BoxCpDecision
        data class ClearCp(val index: Int) : BoxCpDecision
        data class RecollectStatus(val index: Int) : BoxCpDecision
        data class SetStatus(val index: Int, val status: BoxSlotStatus) : BoxCpDecision
        data class ToggleExclude(val index: Int, val exclude: Boolean) : BoxCpDecision
    }

    data class MissingCp(val index: Int, val label: String)

    data class BoxCpReview(
        val missing: List<MissingCp>,
        val message: String?,
        val canContinueCollection: Boolean,
        val title: String? = null,
        val collectedCps: List<Int?> = emptyList(),
        val savedCount: Int = 0,
        val focusIndex: Int? = null,
        val referenceForIndex: ((Int) -> BoxSlotReference?)? = null,
        val diagnosticLog: String? = null,
        val onOpenLogs: (() -> Unit)? = null,
        val excludedSlots: Set<Int> = emptySet(),
        val readSlots: Set<Int> = emptySet(),
        // Independent of optional reference JPEGs; this is saved-plan evidence, not final IV classification.
        val slotStatuses: Map<Int, BoxSlotStatus.Observation> = emptyMap(),
        val unverifiedStatusSlots: Set<Int> = emptySet(),
        val savedRecordSlots: Set<Int> = emptySet(),
        val savedHistoryStatuses: Map<Int, BoxSlotStatus> = emptyMap(),
    ) {
        fun badgeLabel(index: Int): String? = BoxSlotStatus.displayBadge(
            collectedCps = collectedCps,
            index = index,
            excludedSlots = excludedSlots,
            savedHistoryStatuses = savedHistoryStatuses,
            slotStatuses = slotStatuses,
            unverifiedStatusSlots = unverifiedStatusSlots,
        )
    }

    interface Port {
        fun foreground(): Boolean
        fun frame(): ReaderAutoScan.Frame?
        fun readBoxPage(result: (BoxPageResult) -> Unit)
        fun boxSelection(marked: BoxGridSelection.Marked, after: Long): List<Pair<Float, Float>>? = null
        fun canRepositionBox(): Boolean = false
        fun scrollBoxDown(result: (Boolean) -> Unit)
        fun scrollBox(up: Boolean, careful: Boolean, result: (Boolean) -> Unit) {
            if (up) result(false) else scrollBoxDown(result)
        }
        fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit)
        fun openAppraisal(result: (Boolean) -> Unit)
        fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit)
        fun captureDetail(frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                          result: (OverlayIvProcessor.Outcome) -> Unit) = capture(recordId, cpOverride, result)
        fun captureBoxDetail(frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                             boxStatus: ShadowRecognizer.BoxEvidence?, result: (OverlayIvProcessor.Outcome) -> Unit) =
            captureDetail(frame, recordId, cpOverride, result)
        fun recaptureBoxPage(result: (BoxPageResult) -> Unit) = readBoxPage(result)
        fun readManualBoxPage(result: (BoxPageResult) -> Unit) = readBoxPage(result)
        fun readCachedBoxPage(result: (BoxPageResult?) -> Unit) = result(null)
        fun resetCpList(): Boolean = false
        fun reviewBoxCps(review: BoxCpReview, result: (BoxCpDecision) -> Unit) = result(BoxCpDecision.Stop)
        fun dismissBoxCpReview() {}
        fun reviewDetail(request: DetailReviewRequest, result: (DetailReviewDecision) -> Unit) =
            result(DetailReviewDecision.SkipWithPending())
        fun dismissDetailReview() {}
        fun showReturnToBox(available: Boolean) {}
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
        fun unholdCurrent(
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
        fun captureProvisionalReceipt(record: BoxProvisionalCapture.Row?) {}
        fun saveCheckpoint(state: ResumeState) {}
        fun archiveCheckpoint(state: ResumeState): Boolean = true
        fun archiveCompletedCheckpoint(state: ResumeState): Boolean = true
        fun updateSavedStatus(record: SavedSlotRecord, status: BoxSlotStatus, manual: Boolean): Boolean = false
        fun savedHistoryStatuses(links: Map<Int, SavedSlotRecord>): Map<Int, BoxSlotStatus> = emptyMap()
        fun clearCheckpoint() {}
        fun hint(message: String)
        fun stopped(stage: Stage, reason: StopReason, saved: Int, collectedCps: Int) {}
        fun finished(summary: ScanSummary) {}
        fun recordBoxAttempt(attempt: BoxAttemptLog) {}
        fun latestBoxDiagnosticLog(): String? = null
        fun openBoxLogs() {}
    }

    private val sessionId = java.util.UUID.randomUUID().toString().take(8)
    private var activeAttemptId = newAttemptId()
    private val attemptSteps = ArrayDeque<String>()
    private val slotReferences = mutableMapOf<Int, BoxSlotReference>()
    private val slotStatusEvidence = mutableMapOf<Int, BoxSlotStatus.Observation>()
    private val savedRecords = mutableMapOf<Int, SavedSlotRecord>()

    private fun validSavedRecords(cps: List<Int?> = collectedCps): Map<Int, SavedSlotRecord> =
        validateSavedRecords(cps, readSlots, savedRecords)

    private fun rememberSavedRecord(cp: Int?, id: String) {
        if (!unboundedReverse && !uncollectedPage && boxPositionVerified && cp != null &&
            collectedCps.getOrNull(cpIndex) == cp && collectedCps.count { it == cp } == 1 && id.isNotBlank()) {
            savedRecords[cpIndex] = SavedSlotRecord(cp, id)
        }
    }
    // A stored plan preserves evidence, not proof that the currently open detail is its slot.
    private var boxPositionVerified = false
    private var reopenedBadgeCps = emptySet<Int>()
    private val freshBadgeSlots = mutableMapOf<Int, Int>()

    private fun markReopenedBadges(cps: List<Int?>) {
        reopenedBadgeCps = BoxSlotStatus.duplicateBadgeCps(cps, slotStatusEvidence)
        freshBadgeSlots.clear()
    }

    private fun restoreSlotEvidence(cps: List<Int?>, evidence: Map<Int, BoxSlotStatus.Observation>) {
        slotStatusEvidence.clear()
        slotStatusEvidence.putAll(BoxSlotStatus.checkpointEvidence(cps, evidence))
        markReopenedBadges(cps)
        boxPositionVerified = false
    }

    private fun newAttemptId(): String = java.util.UUID.randomUUID().toString().take(8)

    private fun beginAttempt(mode: String): String {
        activeAttemptId = newAttemptId()
        attemptSteps.clear()
        addAttemptStep("attempt=$activeAttemptId mode=$mode")
        return activeAttemptId
    }

    private fun addAttemptStep(line: String) {
        if (attemptSteps.size == 24) attemptSteps.removeFirst()
        attemptSteps.addLast(line)
    }

    private fun emitAttempt(kind: String, attemptStage: Stage, reason: String, failed: Boolean, userStop: Boolean = false) {
        val missingCount = unresolvedMissingCount()
        addAttemptStep("state collected=${collectedCps.size} missing=$missingCount saved=$saved nextIdx=$cpIndex complete=$collectionComplete")
        runCatching {
            port.recordBoxAttempt(
                BoxAttemptLog(
                    attemptId = activeAttemptId,
                    sessionId = sessionId,
                    kind = kind,
                    stage = attemptStage,
                    reason = reason,
                    collected = collectedCps.size,
                    missing = missingCount,
                    saved = saved,
                    nextIndex = cpIndex,
                    trace = attemptSteps.joinToString("\n"),
                    failed = failed,
                    userStop = userStop,
                )
            )
        }
    }

    private var stage = Stage.SCAN_BOX
    private val collector = BoxGridCpReader.Collector()
    private var lastTapPoint: Pair<Float, Float>? = null
    private var collectedCps: List<Int?> = emptyList()
    private var cpIndex = -1
    private var unboundedReverse = false
    private var checkingResumeTarget = false
    private var checkedResumeViewport = false
    private var lastSavedLabel: String? = null

    private var recordId = java.util.UUID.randomUUID().toString()
    private var saved = 0
    private var busy = false
    private var detailRetries = 0
    private var appraisalOpens = 0
    private var swipeRetries = 0
    private var pagesScanned = 0
    private var scrollAttempts = 0
    private var bottomConfirmRetries = 0
    private var sameTailPageStreak = 0
    private var checkingBottom = false
    private var collectingCps = true
    private var collectionComplete = false
    private var uncollectedPage = false
    private var currentPage: BoxPageResult? = null
    private var currentPageFrame: ReaderAutoScan.Frame? = null
    private var currentPageOffset: Int? = null
    private var unplacedCurrentPage = false
    private var reviewAfterUnplacedPage = false
    private var returnRequested = false
    private var reviewGeneration = 0
    private var autoPendingAfterReview = false
    private var pendingCandidatePlan: ResumeState? = null
    private var expectedTotalCount: Int? = null
    private val attempted = mutableSetOf<Int>()
    private val readSlots = mutableSetOf<Int>()
    private val excludedSlots = mutableSetOf<Int>()
    private var carefulScroll = false
    private val captureHistory = mutableListOf<String>()
    private val boxOcrHistory = ArrayDeque<String>()

    private fun recordBoxOcr(lines: List<String>) {
        for (line in lines) {
            val tagged = "[attempt=$activeAttemptId] $line"
            if (boxOcrHistory.size == 96) boxOcrHistory.removeFirst()
            boxOcrHistory.addLast(tagged)
            addAttemptStep(line)
        }
    }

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

    fun start(
        resumeState: ResumeState? = null,
        candidatePlan: ResumeState? = null,
        expectedTotalCount: Int? = null,
    ) {
        pendingCandidatePlan = null
        this.expectedTotalCount = expectedTotalCount?.takeIf { it > 0 }
        if (resumeState != null && resumeState.unboundedReverse) {
            collectedCps = resumeState.collectedCps
            cpIndex = -1
            saved = resumeState.saved
            lastTapPoint = resumeState.lastTapPoint
            unboundedReverse = true
            collectingCps = false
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
        if (resumeState != null && (resumeState.collectingCps || resumeState.cpIndex in resumeState.collectedCps.indices)) {
            collectedCps = resumeState.collectedCps
            cpIndex = resumeState.cpIndex
            saved = resumeState.saved
            lastTapPoint = resumeState.lastTapPoint
            lastSavedLabel = resumeState.lastSavedLabel
            unboundedReverse = false
            collectionComplete = resumeState.collectionComplete
            uncollectedPage = resumeState.uncollectedPage
            reviewAfterUnplacedPage = resumeState.pendingPage
            val oldSuffix = (cpIndex + 1 until collectedCps.size).toSet()
            readSlots.addAll(resumeState.readSlots ?: oldSuffix.takeIf { it.size == saved }.orEmpty())
            excludedSlots.clear()
            excludedSlots.addAll(resumeState.excludedSlots.filter {
                it in collectedCps.indices && collectedCps[it] == null && it !in readSlots
            })
            collector.restore(collectedCps, readSlots)
            restoreSlotEvidence(collectedCps, resumeState.slotStatuses)
            savedRecords.clear()
            savedRecords.putAll(validateSavedRecords(collectedCps, readSlots, resumeState.savedRecords))
            // Saved gaps have already reached the user or were interrupted during recovery.
            attempted.addAll(collectedCps.indices.filter { collectedCps[it] == null && it !in excludedSlots })
            collectingCps = resumeState.collectingCps || collectedCps.getOrNull(cpIndex).let { cp ->
                (cp == null && cpIndex !in excludedSlots) || (cp != null && collectedCps.count { it == cp } > 1)
            }
            if (collectingCps) {
                val hasMissing = hasUnresolvedMissingCps()
                if (!hasMissing && !uncollectedPage && !reviewAfterUnplacedPage) {
                    if (collectionComplete && nextPendingIndex() < 0) {
                        if (savedRecords.isNotEmpty()) {
                            reviewBoxCps("保存済みの区分を訂正できます。同じBOX一覧を表示してください。", "保存済み区分の確認・訂正")
                            return
                        }
                        stop("ボックスCP逆順読み取りを完了しました", StopReason.COMPLETED)
                        return
                    }
                    restoreCollectionPosition()
                    return
                }
                val target = nextPendingIndex().takeIf { it >= 0 }?.let {
                    "\n個体値読み取りの次の目印: " + BoxReverseCheckpoint.missingCpPosition(collectedCps, it)
                }.orEmpty()
                val guide = "Pokémon GOで同じボックス一覧を開き、目印が見える画面から再収集してください。$target"
                val lastRow = collectedCps.takeLast((collectedCps.size - 1).mod(3) + 1)
                if (lastRow.lastOrNull() == null && lastRow.any { it != null } &&
                    !uncollectedPage && !reviewAfterUnplacedPage) {
                    restoreCollectionPosition(repairEmptyTailOnly = true, fallbackGuide = guide)
                } else reviewBoxCps(guide)
                return
            }
            port.showReturnToBox(true)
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
        pendingCandidatePlan = candidatePlan?.takeIf { !it.unboundedReverse && it.collectedCps.isNotEmpty() }
        port.hint("ボックスCPを読み取り中…")
        schedule(0)
    }

    fun requestBoxCollection() {
        if (unboundedReverse || collectingCps || stage == Stage.STOPPED) return
        returnRequested = true
        if (!busy && stage != Stage.TAP_LAST && stage != Stage.SWIPE_PREV) returnToBox()
    }

    private fun returnToBox() {
        markReopenedBadges(collectedCps)
        boxPositionVerified = false
        returnRequested = false
        collectingCps = true
        currentPage = null
        currentPageFrame = null
        currentPageOffset = null
        unplacedCurrentPage = false
        sameTailPageStreak = 0
        collector.restore(collectedCps, readSlots)
        candidate = null
        checkingResumeTarget = false
        appraisalBeforeHold = null
        detailRetries = 0
        recordId = java.util.UUID.randomUUID().toString()
        reviewBoxCps("Pokémon GOで個体画面を閉じ、同じボックス一覧を開いてください。")
    }

    private fun hasUnresolvedMissingCps(): Boolean =
        collectedCps.indices.any { collectedCps[it] == null && it !in excludedSlots }

    private fun unresolvedMissingCount(): Int =
        collectedCps.indices.count { collectedCps[it] == null && it !in excludedSlots }

    private fun applyExcludeToggle(index: Int, exclude: Boolean) {
        if (index !in collectedCps.indices) return
        if (exclude) {
            if (index in readSlots) return
            if (collectedCps[index] != null) {
                if (!collector.editCp(index, null)) return
                collectedCps = collector.flattenedCps()
            }
            clearSlotStatus(index)
            excludedSlots.add(index)
            while (true) {
                val current = collector.flattenedCps()
                val lastIdx = current.lastIndex
                if (lastIdx < 0) break
                if (lastIdx in excludedSlots && current[lastIdx] == null && lastIdx !in readSlots) {
                    if (!collector.dropLastSlot()) break
                    excludedSlots.remove(lastIdx)
                    slotReferences.remove(lastIdx)
                } else break
            }
            collectedCps = collector.flattenedCps()
            attempted.removeAll { it >= collectedCps.size }
        } else {
            excludedSlots.remove(index)
        }
        cpIndex = nextPendingIndex()
        runCatching { saveProgress() }
    }

    private fun saveProgress() {
        if (unboundedReverse) return
        val validExcluded = excludedSlots.filterTo(mutableSetOf()) {
            it in collectedCps.indices && collectedCps[it] == null && it !in readSlots
        }
        port.saveCheckpoint(ResumeState(collectedCps, cpIndex, saved, lastTapPoint,
            lastSavedLabel = lastSavedLabel, collectingCps = collectingCps,
            collectionComplete = collectionComplete, uncollectedPage = uncollectedPage,
            readSlots = readSlots.toSet(), pendingPage = reviewAfterUnplacedPage || unplacedCurrentPage,
            excludedSlots = validExcluded,
            slotStatuses = BoxSlotStatus.checkpointEvidence(collectedCps, slotStatusEvidence),
            savedRecords = validSavedRecords()))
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
        if (boxOcrHistory.isNotEmpty()) {
            appendLine("[BOX認識工程（座標・件数）]")
            boxOcrHistory.forEach { appendLine(it) }
            appendLine()
        }
        appendLine("[収集CPリスト（上から順 / 計${collectedCps.size}件）]")
        if (collectedCps.isEmpty()) {
            appendLine("（なし）")
        } else {
            collectedCps.forEachIndexed { idx, cp ->
                val text = when {
                    idx in excludedSlots -> "× 空き枠(除外)"
                    cp != null -> "CP$cp"
                    else -> "CP不明(null)"
                }
                appendLine("${idx + 1}: $text")
            }
        }
        appendLine()
        appendLine("[カンマ区切り（数値のみ）]")
        appendLine(collectedCps.mapIndexed { idx, cp ->
            when {
                idx in excludedSlots -> "×"
                cp != null -> cp.toString()
                else -> "?"
            }
        }.joinToString(", ").ifBlank { "（なし）" })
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
        stage = Stage.STOPPED
        handler.removeCallbacks(tick)
        handler.removeCallbacks(captureTimeout)
        if (stoppedAtStage == Stage.REVIEW_DETAIL) {
            runCatching { port.dismissDetailReview() }
        }
        if (reason == StopReason.COMPLETED) {
            val links = validSavedRecords()
            if (links.isNotEmpty()) {
                val completedPlan = ResumeState(collectedCps, -1, saved, lastTapPoint,
                    lastSavedLabel = lastSavedLabel, collectingCps = true, collectionComplete = true,
                    readSlots = readSlots.toSet(), excludedSlots = excludedSlots.toSet(),
                    slotStatuses = BoxSlotStatus.checkpointEvidence(collectedCps, slotStatusEvidence), savedRecords = links)
                if (runCatching { port.archiveCompletedCheckpoint(completedPlan) }.getOrDefault(false)) {
                    runCatching { port.clearCheckpoint() }
                } else {
                    runCatching { port.saveCheckpoint(completedPlan) }
                }
            } else runCatching { port.clearCheckpoint() }
        } else if (reason != StopReason.CP_RESET &&
            (collectedCps.isNotEmpty() || uncollectedPage || unplacedCurrentPage)) {
            runCatching { saveProgress() }
        }
        val reasonDetail = buildReasonDetail(message, reason)
        val report = buildVerificationReport(reasonDetail, reason)
        addAttemptStep("stop stage=${stoppedAtStage.name} reason=${reason.name}")
        if (reason != StopReason.CP_RESET) {
            val eventKind = if (reason == StopReason.COMPLETED) "BOX_COMPLETE" else "BOX_STOP"
            emitAttempt(
                kind = eventKind,
                attemptStage = stoppedAtStage,
                reason = reason.name,
                failed = reason != StopReason.COMPLETED,
                userStop = reason == StopReason.USER_STOP,
            )
        }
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
        val resumeHint = if (reason != StopReason.COMPLETED && collectedCps.isNotEmpty() && cpIndex in collectedCps.indices) {
            val ordinal = collectedCps.size - cpIndex
            val nextCp = collectedCps[cpIndex]?.let { "CP$it" } ?: "一覧でCP未認識"
            "・次は${ordinal}/${collectedCps.size}体目（$nextCp）"
        } else ""
        done("$message（保存 $saved 体$resumeHint）", reason == StopReason.COMPLETED)
    }

    private fun poll() {
        if (stage == Stage.STOPPED) return
        if (stage == Stage.REVIEW_BOX_CPS || stage == Stage.REVIEW_DETAIL) return
        if (!port.foreground()) {
            stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
            return
        }
        if (returnRequested && !busy) {
            returnToBox()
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
                        addAttemptStep("capture mode=auto status=frame_unavailable")
                        stop("ボックス画面を取得できませんでした", StopReason.FRAME_UNAVAILABLE)
                    } else schedule()
                    return
                }
                scanWaitSince = -1L
                stage = Stage.READING_BOX_PAGE
                busy = true
                beginAttempt("auto_page_${pagesScanned + 1}")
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
                if (!before.sameBoxViewport(frame)) {
                    unchangedAt = 0L
                    val prev = candidate
                    if (prev != null && prev.signature.same(frame.signature) && frame.at - prev.at >= 350L) {
                        candidate = null
                        nudge?.let { return readNudgedPage(it, frame) }
                        stage = Stage.SCAN_BOX
                        schedule(0L)
                    } else {
                        if (prev == null || !prev.signature.same(frame.signature)) candidate = frame
                        schedule()
                    }
                } else {
                    candidate = null
                    if (unchangedAt == 0L) unchangedAt = frame.at
                    if (frame.at - unchangedAt >= 600L && now() - actionAt >= 750L) {
                        if (nudge != null) return nudgeReview("unchanged")
                        if (hasReliableBottomProof(frame) ||
                            (sameTailPageStreak >= 1 && currentPage != null && currentPageOffset != null &&
                                !unplacedCurrentPage && !uncollectedPage && !hasUnresolvedMissingCps() &&
                                collector.reachesTail(currentPage!!.rows, currentPageOffset!!) &&
                                (visibleTarget() != null || nextPendingIndex() < 0))) {
                            bottomConfirmRetries = 0
                            sameTailPageStreak = 0
                            checkingBottom = false
                            collectionComplete = true
                            runCatching { saveProgress() }
                            startIvFromPage()
                        } else if (bottomConfirmRetries < 1 && sameTailPageStreak == 0) {
                            bottomConfirmRetries++
                            port.hint("最下部を確認中…（再スクロール）")
                            performBoxScroll()
                        } else {
                            bottomConfirmRetries = 0
                            checkingBottom = true
                            stage = Stage.SCAN_BOX
                            schedule(0L)
                        }
                    } else {
                        schedule()
                    }
                }
            }
            Stage.REVIEW_BOX_CPS, Stage.REVIEW_DETAIL -> Unit
            Stage.TAP_LAST -> schedule()
            Stage.WAIT_DETAIL -> {
                if (frame == null) {
                    schedule()
                    return
                }
                if (checkingResumeTarget) {
                    // The previous reader lease and its screen buffers are released at Stop.
                    // The saved plan retains badge evidence but no live association with an open detail.
                    if (!frame.appraisal && !checkedResumeViewport && slotStatusEvidence.isNotEmpty()) {
                        checkedResumeViewport = true
                        restoreCollectionPosition(onCacheMiss = {
                            stage = Stage.WAIT_DETAIL
                            schedule(0)
                        })
                        return
                    }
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
                                if (slotStatusEvidence[cpIndex]?.badge() != null)
                                    addAttemptStep("resume_box_status=stored_position_unverified")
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
                            stop("#pending更新後に表示が変わりました。GOで次の個体を開いてください", StopReason.INDIVIDUAL_CHANGED)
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
                            // A visually identical same-CP detail may already have advanced.
                            boxPositionVerified = false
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

    private fun hasBottomButtonRow(page: BoxPageResult): Boolean {
        if (page.rows.size < 3 || page.bottomButtonZoneY == Int.MAX_VALUE) return false
        val last = page.rows.last()
        return last.centerY >= page.bottomButtonZoneY &&
            (last.cps.getOrNull(1) == null || last.cps.getOrNull(2) == null)
    }

    private fun trimBottomButtonRow(page: BoxPageResult): BoxPageResult {
        // A bottom confirmation must not extend a complete, anchored count with
        // a hypothetical row supported only by the controls in the button band.
        confirmedControlTail(page)?.let { return it }
        if (checkingBottom || !hasBottomButtonRow(page)) return page
        return withoutBottomRow(page)
    }

    private fun withoutBottomRow(page: BoxPageResult): BoxPageResult {
        val last = page.rows.last()
        val trimmed = page.rows.dropLast(1)
        val trimmedLast = trimmed.last()
        val nextTap = page.cardTapPoint(trimmed.lastIndex, (trimmedLast.occupiedCount - 1).coerceAtLeast(0))
        val wrappedRecover = page.recover?.let { baseRecover ->
            { slots: Set<BoxGridCpReader.Slot>, done: (BoxPageResult) -> Unit ->
                val validSlots = slots.filterTo(mutableSetOf()) { it.row in trimmed.indices }
                if (validSlots.isEmpty()) done(page.copy(rows = trimmed, lastTapPoint = nextTap, recover = null))
                else baseRecover(validSlots) { recovered ->
                    done(recovered.copy(rows = recovered.rows.take(trimmed.size), lastTapPoint = nextTap, recover = null))
                }
            }
        }
        addAttemptStep("trim_bottom_button_row y=${last.centerY} zone=${page.bottomButtonZoneY} rows=${page.rows.size}->${trimmed.size}")
        return page.copy(rows = trimmed, lastTapPoint = nextTap, recover = wrappedRecover)
    }

    // Recognized CPs, CP labels, and ambiguous/changed viewports are not removable
    // by this path. Only an inferred edge after the uniquely matched plan tail is.
    private fun confirmedControlTail(page: BoxPageResult): BoxPageResult? {
        if (uncollectedPage || !hasBottomButtonRow(page)) return null
        val last = page.rows.last()
        if (!last.inferredEdge || last.cps.any { it != null }) return null
        if (!collectionComplete && expectedTotalCount != collectedCps.size) return null
        if (expectedTotalCount?.let { it != collectedCps.size } == true ||
            collectedCps.isEmpty() || collectedCps.any { it == null }) return null
        val prefix = page.rows.dropLast(1)
        val offset = collector.locatePage(prefix) ?: return null
        if (!collector.reachesTail(prefix, offset)) return null
        val anchors = prefix.flatMapIndexed { row, r ->
            r.cps.mapIndexedNotNull { col, cp ->
                cp?.takeIf { collectedCps.getOrNull((offset + row) * 3 + col) == it }
            }
        }
        if (anchors.size < 4 || anchors.distinct().size < 3 ||
            prefix.last().cps.count { it != null } < 2) return null
        return withoutBottomRow(page)
    }

    // Manual/cached recovery must not extend an unfinished plan with the same
    // bottom-button row that auto collection deferred. Keep real known rows
    // and confirmed bottom pages eligible for the existing repair logic.
    private fun trimRecollectionPage(page: BoxPageResult): BoxPageResult {
        confirmedControlTail(page)?.let { return it }
        if (collectionComplete || checkingBottom || !hasBottomButtonRow(page)) return page
        if (collector.locatePage(page.rows, allowOverrideOccupied = true) != null ||
            collector.locatePageAllowingMinorConflicts(page.rows, allowOverrideOccupied = true) != null) {
            return page
        }
        return trimBottomButtonRow(page)
    }

    private fun handleBoxPage(rawPage: BoxPageResult, frame: ReaderAutoScan.Frame) {
        pagesScanned++
        recordBoxOcr(rawPage.diagnostics)
        val page = trimBottomButtonRow(rawPage)
        val actualFrame = page.frame ?: frame
        val candidatePlan = pendingCandidatePlan
        if (candidatePlan != null) {
            pendingCandidatePlan = null
            val restoredOffset = tryRestoreCandidate(candidatePlan, page)
            if (restoredOffset != null) {
                sameTailPageStreak = 0
                usePage(page, actualFrame, restoredOffset)
                val missing = missingOnPage(page, restoredOffset)
                if (missing.isEmpty() || page.recover == null) {
                    if (missing.isNotEmpty() || page.rows.isEmpty()) recapture(page, actualFrame, missing)
                    else afterCandidateRestored(page, restoredOffset)
                } else {
                    recoverMissingSlots(page, actualFrame, restoredOffset, missing)
                }
                return
            }
            // A mismatching plan is still the active persisted plan until its
            // archive succeeds. Do not let the new collection overwrite it.
            if (!runCatching { port.archiveCheckpoint(candidatePlan) }.getOrDefault(false)) {
                stop("以前のCP計画を履歴に退避できませんでした。現在の計画を保持して停止します。", StopReason.BOX_INCOMPLETE)
                return
            }
        }
        val prevRowCount = collector.rowCount()
        val prevOffset = currentPageOffset
        val wasAtTail = prevOffset != null && currentPage != null && collector.reachesTail(currentPage!!.rows, prevOffset)
        val placed = placePage(page, actualFrame)
        if (placed != null) {
            addAttemptStep("align method=${if (checkingBottom) "bottom_check" else "append"} offset=$placed")
            usePage(page, actualFrame, placed)
            val unchangedTailAfterScroll = scrollAttempts > 0 && !checkingBottom &&
                collector.rowCount() == prevRowCount &&
                placed == prevOffset &&
                wasAtTail &&
                collector.reachesTail(page.rows, placed)
            if (unchangedTailAfterScroll) {
                sameTailPageStreak++
                addAttemptStep("tail_unchanged streak=$sameTailPageStreak")
                if (sameTailPageStreak >= 2 || hasReliableBottomProof(actualFrame)) {
                    checkingBottom = true
                }
            } else if (collector.rowCount() > prevRowCount || placed != prevOffset) {
                sameTailPageStreak = 0
            }
        } else {
            sameTailPageStreak = 0
            val diag = if (page.rows.isEmpty()) "empty_rows" else collector.diagnoseLocateFailure(page.rows, allowExtend = !uncollectedPage)
            addAttemptStep("align method=${if (checkingBottom) "bottom_check" else "append"} result=rejected:$diag")
        }
        val missing = missingOnPage(page, placed)
        if (missing.isEmpty() || page.recover == null) {
            if (placed == null) usePage(page, actualFrame, null)
            if (missing.isNotEmpty() || page.rows.isEmpty()) recapture(page, actualFrame, missing)
            else afterRecovery()
            return
        }
        recoverMissingSlots(page, actualFrame, placed, missing)
    }

    private fun missingOnPage(page: BoxPageResult, offset: Int?): MutableSet<BoxGridCpReader.Slot> =
        BoxGridCpReader.missingSlots(page.rows).filterTo(mutableSetOf()) { slot ->
            if (offset == null) true else {
                val index = (offset + slot.row) * 3 + slot.column
                index in collectedCps.indices && collectedCps[index] == null && index !in excludedSlots && attempted.add(index)
            }
        }

    private fun tryRestoreCandidate(candidate: ResumeState, page: BoxPageResult): Int? {
        if (page.rows.isEmpty()) return null
        val oldSuffix = (candidate.cpIndex + 1 until candidate.collectedCps.size).toSet()
        val savedSlots = candidate.readSlots ?: oldSuffix.takeIf { it.size == candidate.saved }.orEmpty()
        val probe = BoxGridCpReader.Collector()
        probe.restore(candidate.collectedCps, savedSlots)
        val offset = probe.locatePage(page.rows, allowExtend = !candidate.collectionComplete)
        if (offset == null) return null
        collector.restore(candidate.collectedCps, savedSlots)
        collector.repairPage(page.rows, offset)
        saved = candidate.saved
        lastSavedLabel = candidate.lastSavedLabel
        collectionComplete = candidate.collectionComplete
        uncollectedPage = candidate.uncollectedPage
        reviewAfterUnplacedPage = candidate.pendingPage
        readSlots.clear()
        readSlots.addAll(savedSlots)
        val restored = collector.flattenedCps()
        restoreSlotEvidence(restored, candidate.slotStatuses)
        savedRecords.clear()
        savedRecords.putAll(validateSavedRecords(restored, readSlots, candidate.savedRecords))
        excludedSlots.clear()
        excludedSlots.addAll(candidate.excludedSlots.filter {
            it in restored.indices && restored[it] == null && it !in savedSlots
        })
        attempted.clear()
        attempted.addAll(restored.indices.filter { restored[it] == null && it !in excludedSlots })
        checkingBottom = false
        return offset
    }

    private fun afterCandidateRestored(page: BoxPageResult, offset: Int) {
        if (!hasUnresolvedMissingCps() && !uncollectedPage && !reviewAfterUnplacedPage) {
            if (collectionComplete) {
                if (nextPendingIndex() < 0 || visibleTarget() != null) {
                    startIvFromPage()
                } else {
                    val target = nextPendingIndex().takeIf { it >= 0 }?.let {
                        BoxReverseCheckpoint.missingCpPosition(collectedCps, it)
                    } ?: "末尾"
                    reviewBoxCps(
                        "保存済みのボックスCP計画と一致しました。個体値読み取りを始める枠（$target）を表示してください。",
                        title = "ボックスCP収集完了（未認識 0件）",
                    )
                }
                return
            }
            if (!collector.reachesTail(page.rows, offset)) {
                reviewBoxCps(collectionPositionGuide())
                return
            }
        }
        afterRecovery()
    }

    private fun recoverMissingSlots(
        page: BoxPageResult,
        actualFrame: ReaderAutoScan.Frame,
        placed: Int?,
        missing: Set<BoxGridCpReader.Slot>,
    ) {
        val recover = page.recover ?: return
        if (placed == null) {
            reviewAfterUnplacedPage = true
            runCatching { saveProgress() }
        }
        busy = true
        handler.postDelayed(captureTimeout, 20_000L)
        recover.invoke(missing) { recovered ->
            if (stage != Stage.READING_BOX_PAGE) return@invoke
            handler.removeCallbacks(captureTimeout)
            busy = false
            recordBoxOcr(recovered.diagnostics)
            val offset = if (placed != null) {
                recordBoxOcr(listOf("partial_applied=${applyRecovery(recovered, placed, missing)}"))
                placed
            } else placePage(recovered, actualFrame)
            usePage(recovered, actualFrame, offset)
            val remaining = missing.filterTo(mutableSetOf()) { slot ->
                recovered.rows[slot.row].cps.getOrNull(slot.column) == null
            }
            if (remaining.isEmpty()) afterRecovery()
            else recapture(recovered, actualFrame, remaining)
        }
    }

    private fun placePage(page: BoxPageResult, frame: ReaderAutoScan.Frame): Int? {
        if (page.rows.isEmpty()) return null
        if (checkingBottom) {
            val offset = sameScreenOffset(page, frame) ?: collector.locatePage(page.rows, allowExtend = true)
            return offset?.takeIf { it + page.rows.size >= collector.rowCount() }?.also {
                collector.repairPage(page.rows, it)
            }
        }
        collector.appendPage(page.rows, requireOverlap = collector.rowCount() > 0 && !uncollectedPage,
            sameScreen = currentPageOffset != null && currentPageFrame?.sameBoxViewport(frame) == true)
        return collector.lastPageOffset.takeIf { it >= 0 }
    }

    private fun sameScreenOffset(
        page: BoxPageResult,
        frame: ReaderAutoScan.Frame?,
        fillingOnly: Boolean = false,
        allowMinorConflicts: Boolean = false,
    ): Int? {
        val original = currentPage ?: return null
        val offset = currentPageOffset ?: return null
        if (frame == null || currentPageFrame?.sameBoxViewport(frame) != true) return null
        return offset.takeIf {
            collector.recaptureMismatch(
                original.rows,
                page.rows,
                offset,
                page.rowTolerance,
                fillingOnly = fillingOnly,
                allowMinorConflicts = allowMinorConflicts,
            ) == null
        }
    }

    private fun applyRecovery(page: BoxPageResult, offset: Int, slots: Set<BoxGridCpReader.Slot>): Int =
        slots.count { slot ->
            val cp = page.rows.getOrNull(slot.row)?.cps?.getOrNull(slot.column) ?: return@count false
            collector.fill((offset + slot.row) * 3 + slot.column, cp)
        }

    private fun clearSlotStatus(index: Int) {
        freshBadgeSlots.remove(index)
        slotStatusEvidence.remove(index)
        slotReferences[index]?.let { slotReferences[index] = it.copy(observedStatus = null) }
    }

    private fun usePage(page: BoxPageResult, frame: ReaderAutoScan.Frame?, offset: Int?) {
        currentPage = page.copy(recover = null)
        currentPageFrame = frame
        currentPageOffset = offset
        unplacedCurrentPage = offset == null
        reviewAfterUnplacedPage = unplacedCurrentPage
        collectedCps = collector.flattenedCps()
        excludedSlots.removeAll { it !in collectedCps.indices || collectedCps[it] != null || it in readSlots }
        attempted.removeAll { it >= collectedCps.size }
        lastTapPoint = if (offset == null) null else page.lastTapPoint
        cpIndex = nextPendingIndex()
        slotReferences.keys.retainAll(collectedCps.indices)
        slotStatusEvidence.keys.retainAll(collectedCps.indices)
        slotStatusEvidence.entries.removeAll { (index, observation) -> collectedCps[index] != observation.cp }
        freshBadgeSlots.keys.retainAll(collectedCps.indices)
        freshBadgeSlots.entries.removeAll { (index, cp) -> collectedCps[index] != cp }
        savedRecords.keys.retainAll(validSavedRecords().keys)
        val snap = page.referenceSnapshot
        if (offset != null) {
            for (row in page.rows.indices) {
                for (col in 0..2) {
                    val idx = (offset + row) * 3 + col
                    if (idx !in collectedCps.indices) continue
                    val cp = collectedCps[idx]
                    val pageCp = page.rows[row].cps.getOrNull(col)
                    val existing = slotStatusEvidence[idx]?.takeIf { it.cp == cp }
                    val observed = page.statuses[BoxGridCpReader.Slot(row, col)]
                        ?.takeIf { it.cp == cp && it.cp == pageCp }
                    val hint = observed?.takeIf { it.evidence.isNotEmpty() }?.let {
                        val reopening = it.cp in reopenedBadgeCps && freshBadgeSlots[idx] != it.cp
                        val earlier = existing.takeUnless { prev ->
                            reopening && prev?.badge() != ShadowRecognizer.BoxEvidence.CONFLICT
                        }
                        if (it.badge() != null) freshBadgeSlots[idx] = it.cp
                        it.withEarlier(earlier).also { combined ->
                            slotStatusEvidence[idx] = combined
                        }
                    }
                    val target = snap?.slotTargetRects?.get(row to col)
                    val label = snap?.slotLabelRects?.get(row to col)
                    if (snap != null && target != null && label != null) {
                        slotReferences[idx] = BoxSlotReference(snap.imagePath, target, label, snap.capturedAtMs, hint)
                    }
                }
            }
        }
        if (collectedCps.isNotEmpty() || unplacedCurrentPage) runCatching { saveProgress() }
    }

    private fun recapture(page: BoxPageResult, frame: ReaderAutoScan.Frame, missing: Set<BoxGridCpReader.Slot>) {
        val offset = currentPageOffset
        busy = true
        handler.postDelayed(captureTimeout, 20_000L)
        port.recaptureBoxPage { rawFresh ->
            if (stage != Stage.READING_BOX_PAGE) return@recaptureBoxPage
            handler.removeCallbacks(captureTimeout)
            busy = false
            val fresh = trimBottomButtonRow(rawFresh)
            val latest = fresh.frame ?: port.frame()
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@recaptureBoxPage
            }
            recordBoxOcr(fresh.diagnostics.map { "recapture $it" })
            if (latest == null || !frame.sameBoxViewport(latest)) {
                recordBoxOcr(listOf("recapture_rejected=viewport"))
            } else if (offset != null) {
                val mismatch = collector.recaptureMismatch(page.rows, fresh.rows, offset, page.rowTolerance, fillingOnly = true)
                if (mismatch == null) {
                    val applied = applyRecovery(fresh, offset, missing)
                    val mergedRows = page.rows.toMutableList()
                    for ((row, column) in missing) {
                        val cp = fresh.rows[row].cps.getOrNull(column) ?: continue
                        mergedRows[row] = mergedRows[row].fill(column, cp)
                    }
                    // The existing recapture has passed viewport/row/CP identity checks.
                    // Preserve new positive badge evidence for all matching CPs, not
                    // only the CP-missing slots. Absence on a fresh frame is not a veto.
                    val mergedStatuses = page.statuses.toMutableMap()
                    fresh.statuses.forEach { (slot, observed) ->
                        if (mergedRows.getOrNull(slot.row)?.cps?.getOrNull(slot.column) == observed.cp &&
                            fresh.rows.getOrNull(slot.row)?.cps?.getOrNull(slot.column) == observed.cp &&
                            observed.badge() != null) {
                            mergedStatuses[slot] = observed.withEarlier(mergedStatuses[slot])
                        }
                    }
                    usePage(page.copy(
                        rows = mergedRows,
                        selection = fresh.selection,
                        cardTapPoint = { row, column -> page.cardTapPoint(row, column) ?: fresh.cardTapPoint(row, column) },
                        statuses = mergedStatuses,
                    ), latest, offset)
                    recordBoxOcr(listOf("recapture_applied=$applied"))
                } else {
                    recordBoxOcr(listOf("recapture_rejected=$mismatch"))
                }
            } else if (fresh.rows.isNotEmpty()) {
                val placed = placePage(fresh, latest)
                if (placed != null) usePage(fresh, latest, placed)
                else recordBoxOcr(listOf("recapture_rejected=placement"))
            }
            val remaining = offset != null && missing.any {
                collectedCps.getOrNull((offset + it.row) * 3 + it.column) == null
            }
            afterRecovery(remaining || unplacedCurrentPage,
                allowNudge = fresh.selection == null && latest != null && latest === currentPageFrame)
        }
        if (busy) schedule()
    }

    // A corrective scroll is not proof of progress or bottom. Re-locate the
    // moved rows before touching the plan, even when we return to the same spot.
    private data class Nudge(val up: Boolean, val offset: Int?)
    private var nudge: Nudge? = null
    private var lastNudgeKnown = 0
    private var nudges = 0
    private var forwardOrigin: Int? = null

    private fun canNudge(frame: ReaderAutoScan.Frame): Boolean =
        !frame.appraisal && frame.boxViewport != null && now() - frame.at in 0..900 &&
            port.foreground() && port.canRepositionBox()

    private fun tryNudge(): Boolean {
        if (stage != Stage.READING_BOX_PAGE || !collectingCps || uncollectedPage || nudges >= 6 ||
            excludedSlots.isNotEmpty() || readSlots.isNotEmpty() || nudge != null) return false
        val page = currentPage ?: return false
        val observed = currentPageFrame ?: return false
        val live = port.frame() ?: return false
        val known = collectedCps.count { it != null }
        if (known <= lastNudgeKnown || observed.appraisal || observed.boxViewport == null ||
            page.selection != null || !observed.sameBoxViewport(live) || !canNudge(live) ||
            page.rows.count { row -> row.cps.count { it != null } >= 2 } < 2) return false
        val offset = currentPageOffset
        val up = if (offset == null) {
            // Only undo a known forward scroll; never search for an unknown BOX.
            if (forwardOrigin == null || scrollBaseline?.sameBoxViewport(live) != false ||
                observed.at <= actionAt || checkingBottom) return false
            true
        } else {
            if (!collector.reachesTail(page.rows, offset)) return false
            val gap = collectedCps.indices.firstOrNull { collectedCps[it] == null &&
                it / 3 - offset in page.rows.indices } ?: return false
            val relativeRow = gap / 3 - offset
            val upper = relativeRow * 2 < page.rows.lastIndex
            if (upper && relativeRow == 0 && offset == 0) return false
            // At a proven bottom a further forward gesture cannot expose the
            // tail. Re-establish overlap above, then re-enter the last row once.
            (upper || collectionComplete) && offset > 0
        }
        if (collectionComplete && (!up || expectedTotalCount?.let { it != collectedCps.size } == true)) return false
        lastNudgeKnown = known
        startNudge(Nudge(up, offset), live)
        return true
    }

    private fun startNudge(move: Nudge, before: ReaderAutoScan.Frame) {
        nudge = move
        nudges++
        checkingBottom = false
        sameTailPageStreak = 0
        bottomConfirmRetries = 0
        scrollBaseline = before
        addAttemptStep("box_nudge up=" + move.up + " count=$nudges")
        port.hint("ボックスの読み取り位置を調整中…")
        performBoxScroll(move)
    }

    private fun nudgeReview(reason: String) {
        nudge = null
        if (reason !in setOf("unchanged", "unresolved", "tail_not_visible")) {
            currentPageFrame = null
            currentPageOffset = null
            lastTapPoint = null
            unplacedCurrentPage = true
            reviewAfterUnplacedPage = true
        }
        addAttemptStep("box_nudge stopped=$reason")
        emitAttempt("BOX_PAGE", Stage.READING_BOX_PAGE,
            if (unplacedCurrentPage) "PLACEMENT_FAILED" else "MISSING_CP", failed = true)
        reviewBoxCps("自動調整で位置またはCPを確認できませんでした。取得済みのCPは保持しています。")
    }

    private fun readNudgedPage(move: Nudge, settled: ReaderAutoScan.Frame) {
        if (!canNudge(settled)) return nudgeReview("screen")
        stage = Stage.READING_BOX_PAGE
        busy = true
        handler.postDelayed(captureTimeout, 20_000L)
        port.recaptureBoxPage { raw ->
            if (stage != Stage.READING_BOX_PAGE || nudge !== move) return@recaptureBoxPage
            handler.removeCallbacks(captureTimeout)
            busy = false
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@recaptureBoxPage
            }
            val fresh = raw.frame
            val live = port.frame()
            if (fresh == null || live == null || fresh.at < settled.at || fresh.appraisal ||
                fresh.boxViewport == null || !settled.sameBoxViewport(fresh) ||
                !fresh.sameBoxViewport(live) || !canNudge(live) || raw.selection != null) {
                return@recaptureBoxPage nudgeReview("changed")
            }
            val page = if (collectionComplete) confirmedControlTail(raw) ?: raw else trimBottomButtonRow(raw)
            val rows = page.rows
            val offset = collector.locatePage(rows, allowExtend = !collectionComplete)
                ?: return@recaptureBoxPage nudgeReview("alignment")
            val origin = move.offset
            if ((origin != null && (if (move.up) origin - offset else offset - origin) !in 0..2) ||
                (origin == null && offset < (forwardOrigin ?: Int.MAX_VALUE))) {
                return@recaptureBoxPage nudgeReview("direction")
            }
            val anchors = rows.flatMapIndexed { r, row ->
                row.cps.mapIndexedNotNull { c, cp -> cp?.takeIf { collectedCps.getOrNull((offset + r) * 3 + c) == it } }
            }
            val end = offset + rows.size
            val size = collector.rowCount()
            val overlap = minOf(size - offset, rows.size)
            val newRows = rows.drop(overlap)
            if (anchors.size < 4 || anchors.distinct().size < 3 ||
                (end >= size && rows[overlap - 1].occupiedCount != (collectedCps.size - 1) % 3 + 1) ||
                (end > size && (collectionComplete || (move.up && origin != null) || collectedCps.size % 3 != 0 ||
                    collectedCps.indices.any { i -> collectedCps[i] == null &&
                        rows.getOrNull(i / 3 - offset)?.cps?.getOrNull(i % 3) == null } ||
                    newRows.any { it.occupiedCount == 0 || it.cps.take(it.occupiedCount).any { cp -> cp == null } } ||
                    newRows.dropLast(1).any { it.occupiedCount != 3 } ||
                    expectedTotalCount?.let { (end - 1) * 3 + rows.last().occupiedCount > it } == true))) {
                return@recaptureBoxPage nudgeReview("weak_or_tail")
            }
            // Strict alignment only, no manual corrections or truncation. A new
            // suffix must be fully recognized. Saved/excluded slots block entry.
            if (end > size) collector.repairPage(rows, offset)
            else rows.forEachIndexed { r, row ->
                row.cps.forEachIndexed { c, cp -> if (cp != null) collector.fill((offset + r) * 3 + c, cp) }
            }
            usePage(page, fresh, offset)
            addAttemptStep("box_nudge matched=$offset remaining=" + unresolvedMissingCount())
            if (!collector.reachesTail(rows, offset)) {
                val onlyLastRowMissing = collectedCps.indices.none { collectedCps[it] == null && it / 3 < end }
                if (move.up && end == size - 1 && nudges < 6 && onlyLastRowMissing && canNudge(live)) {
                    startNudge(Nudge(false, offset), live)
                } else nudgeReview("tail_not_visible")
                return@recaptureBoxPage
            }
            if (hasUnresolvedMissingCps()) return@recaptureBoxPage nudgeReview("unresolved")
            nudge = null
            emitAttempt("BOX_PAGE", Stage.READING_BOX_PAGE, "REPOSITIONED", failed = false)
            afterRecovery()
        }
        if (busy) schedule()
    }

    private fun afterRecovery(needsReview: Boolean = false, allowNudge: Boolean = true) {
        if (!port.foreground()) {
            stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
            return
        }
        if (checkingBottom && !unplacedCurrentPage) {
            val atTail = currentPage?.let { page ->
                currentPageOffset?.let { collector.reachesTail(page.rows, it) }
            } == true
            checkingBottom = false
            if (atTail) {
                collectionComplete = true
                runCatching { saveProgress() }
            }
        }
        val hasMissing = hasUnresolvedMissingCps()
        val shouldReview = needsReview || unplacedCurrentPage ||
            (collectionComplete && (hasMissing || uncollectedPage))
        if (shouldReview) {
            if (allowNudge && tryNudge()) return
            if (unplacedCurrentPage) reviewAfterUnplacedPage = true
            emitAttempt(
                kind = "BOX_PAGE",
                attemptStage = Stage.READING_BOX_PAGE,
                reason = if (unplacedCurrentPage) "PLACEMENT_FAILED" else "MISSING_CP",
                failed = true,
            )
            reviewBoxCps(
                if (unplacedCurrentPage) "一覧の位置を確認できません。周囲のCPが見える画面で再読み取りできます。" else null
            )
        } else if (collectionComplete) {
            startIvFromPage()
        } else {
            continueCollection()
        }
    }

    private fun continueCollection(recoverPosition: Boolean = false) {
        val page = currentPage
        val frame = port.frame()
        if (page == null || frame == null || currentPageFrame?.sameBoxViewport(frame) != true ||
            unplacedCurrentPage || currentPageOffset?.let { collector.reachesTail(page.rows, it) } != true) {
            if (recoverPosition) restoreCollectionPosition() else reviewBoxCps(collectionPositionGuide())
            return
        }
        if (checkingBottom) {
            afterRecovery()
            return
        }
        scrollFrom(page, frame)
    }

    private fun scrollFrom(page: BoxPageResult, frame: ReaderAutoScan.Frame) {
        runCatching { saveProgress() }
        bottomConfirmRetries = 0
        carefulScroll = page.rows.lastOrNull()?.let { it.occupiedCount < 3 || it.cps.any { cp -> cp == null } } ?: true
        stage = Stage.SCAN_BOX
        clearBoxSelection(page.selection) {
            scrollBaseline = port.frame() ?: frame
            port.hint("ボックスCP収集中（${collectedCps.count { it != null }}件）")
            performBoxScroll()
        }
    }

    private fun restoreCollectionPosition(
        repairEmptyTailOnly: Boolean = false,
        fallbackGuide: String? = null,
        onCacheMiss: (() -> Unit)? = null,
    ) {
        stage = Stage.READING_BOX_PAGE
        handler.postDelayed(captureTimeout, 20_000L)
        port.readCachedBoxPage { rawPage ->
            if (stage != Stage.READING_BOX_PAGE) return@readCachedBoxPage
            handler.removeCallbacks(captureTimeout)
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@readCachedBoxPage
            }
            val page = rawPage?.let { if (repairEmptyTailOnly) it else trimRecollectionPage(it) }
            val frame = page?.frame
            val currentFrame = port.frame()
            val offset = page?.let { collector.locatePage(it.rows) }
            val ready = page != null && frame != null && currentFrame?.sameBoxViewport(frame) == true && offset != null &&
                when {
                    repairEmptyTailOnly -> collector.canRepairEmptyTail(page.rows, offset)
                    onCacheMiss != null -> collectionComplete && frame.at >= detailWaitSince &&
                        !currentFrame.appraisal && page.rows.flatMapIndexed { row, boxRow ->
                            boxRow.cps.filterIndexed { column, cp ->
                                cp != null && cp == collectedCps.getOrNull((offset + row) * 3 + column)
                            }
                        }.distinct().size > 1
                    collectionComplete -> true
                    else -> collector.reachesTail(page.rows, offset) || collector.canRepairEmptyTail(page.rows, offset)
                }
            if (ready) {
                val matchedPage = page!!
                val matchedFrame = frame!!
                val matchedOffset = offset!!
                collector.repairPage(matchedPage.rows, matchedOffset)
                usePage(matchedPage, matchedFrame, matchedOffset)
                if (collectionComplete) {
                    if (canAutoStartAfterRepair()) startIvFromPage()
                    else reviewBoxCps(fallbackGuide ?: collectionPositionGuide())
                } else if (checkingBottom) {
                    afterRecovery()
                } else {
                    scrollFrom(matchedPage, matchedFrame)
                }
            } else if (onCacheMiss != null) {
                onCacheMiss()
            } else {
                reviewBoxCps(fallbackGuide ?: collectionPositionGuide())
            }
        }
    }

    private fun collectionPositionGuide(): String {
        val tail = collectedCps.lastIndex
        val anchor = if (tail >= 0) {
            "末尾の目印は ${BoxReverseCheckpoint.missingCpPosition(collectedCps, tail)} です。"
        } else ""
        return "$anchor\nPokémon GOで同じBOXと並び順を表示し、ミニマップの目印と前後のCPが見える位置で「この画面を再読み取り」を押してください。".trimStart()
    }

    private fun performBoxScroll(move: Nudge? = null) {
        scrollAttempts++
        busy = true
        if (move == null) forwardOrigin = currentPageOffset
        else handler.postDelayed(captureTimeout, SCROLL_TIMEOUT_MS)
        port.scrollBox(up = move?.up ?: false, careful = move != null || carefulScroll) { ok ->
            if (stage == Stage.STOPPED || move !== nudge || !busy) return@scrollBox
            if (move != null) handler.removeCallbacks(captureTimeout)
            busy = false
            if (!ok) {
                if (move != null) return@scrollBox nudgeReview("gesture")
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

    private fun reviewBoxCps(message: String? = null, title: String? = null, persist: Boolean = true) {
        stage = Stage.REVIEW_BOX_CPS
        collectingCps = true
        port.showReturnToBox(false)
        if (persist) runCatching { saveProgress() }
        val generation = ++reviewGeneration
        val missing = collectedCps.indices.filter { collectedCps[it] == null && it !in excludedSlots }.map {
            MissingCp(it, BoxReverseCheckpoint.missingCpPosition(collectedCps, it))
        }
        val resolvedTitle = title ?: when {
            missing.isNotEmpty() -> "ボックスCP未認識 ${missing.size}件"
            unplacedCurrentPage || reviewAfterUnplacedPage -> "ボックスの位置確認（未認識 0件）"
            uncollectedPage || !collectionComplete -> "ボックスCP収集の再開（未認識 0件）"
            else -> "ボックスCP収集完了（未認識 0件）"
        }
        val focusIndex = missing.lastOrNull()?.index
            ?: nextPendingIndex().takeIf { it >= 0 }
            ?: collectedCps.lastIndex.takeIf { it >= 0 }
        port.reviewBoxCps(
            BoxCpReview(
                missing = missing,
                message = message,
                canContinueCollection = !collectionComplete,
                title = resolvedTitle,
                collectedCps = collectedCps.toList(),
                savedCount = saved,
                focusIndex = focusIndex,
                referenceForIndex = { idx ->
                    slotReferences[idx]?.let {
                        val observed = it.observedStatus
                        if (observed != null && (unplacedCurrentPage || observed.cp != collectedCps.getOrNull(idx))) {
                            it.copy(observedStatus = null)
                        } else it
                    }
                },
                diagnosticLog = port.latestBoxDiagnosticLog(),
                onOpenLogs = { port.openBoxLogs() },
                excludedSlots = excludedSlots.toSet(),
                readSlots = readSlots.toSet(),
                slotStatuses = BoxSlotStatus.checkpointEvidence(collectedCps, slotStatusEvidence),
                savedRecordSlots = validSavedRecords().keys,
                savedHistoryStatuses = port.savedHistoryStatuses(validSavedRecords()),
                unverifiedStatusSlots = slotStatusEvidence.filter { (index, observation) ->
                    // A detector miss is not contrary evidence. Keep the minimap
                    // stable only while the original alignment still supports this slot.
                    unplacedCurrentPage ||
                        (observation.cp in reopenedBadgeCps && freshBadgeSlots[index] != observation.cp)
                }.keys.toSet(),
            )
        ) { decision ->
            if (stage != Stage.REVIEW_BOX_CPS || reviewGeneration != generation) return@reviewBoxCps
            // Editing the local plan must not depend on GO window focus.
            val operatesGo = when (decision) {
                BoxCpDecision.Recollect, is BoxCpDecision.RecollectStatus,
                BoxCpDecision.ContinueCollection, BoxCpDecision.StartIv,
                BoxCpDecision.RestartFromBeginning -> true
                BoxCpDecision.Stop, BoxCpDecision.Reset, is BoxCpDecision.SetStatus,
                is BoxCpDecision.EnterCp, is BoxCpDecision.EditCp,
                is BoxCpDecision.ClearCp, is BoxCpDecision.ToggleExclude -> false
            }
            if (operatesGo && !port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@reviewBoxCps
            }
            port.dismissBoxCpReview()
            when (decision) {
                BoxCpDecision.Stop -> cancel()
                BoxCpDecision.Recollect -> recollectCurrentPage()
                is BoxCpDecision.RecollectStatus -> recollectSlotStatus(decision.index)
                is BoxCpDecision.SetStatus -> setManualSlotStatus(decision.index, decision.status)
                BoxCpDecision.ContinueCollection -> if (!collectionComplete) continueCollection(recoverPosition = true)
                BoxCpDecision.StartIv -> startIvFromPage()
                BoxCpDecision.Reset -> {
                    if (runCatching { port.resetCpList() }.getOrDefault(false)) {
                        slotReferences.clear()
                        slotStatusEvidence.clear()
                        savedRecords.clear()
                        excludedSlots.clear()
                        collectedCps = emptyList()
                        cpIndex = -1
                        stop("CPリストをリセットしました", StopReason.CP_RESET)
                    } else reviewBoxCps("CPリストをリセットできませんでした。")
                }
                BoxCpDecision.RestartFromBeginning -> restartFromBeginning()
                is BoxCpDecision.EnterCp -> {
                    if (decision.index in collectedCps.indices && decision.cp in 10..99999 &&
                        collector.fill(decision.index, decision.cp)) {
                        excludedSlots.remove(decision.index)
                        collectedCps = collector.flattenedCps()
                        cpIndex = nextPendingIndex()
                        runCatching { saveProgress() }
                        val canAutoContinue = !collectionComplete && !uncollectedPage && !unplacedCurrentPage &&
                            !hasUnresolvedMissingCps() && currentPage != null
                        if (port.foreground() && canAutoStartAfterRepair()) startIvFromPage()
                        else if (canAutoContinue && port.foreground()) continueCollection(recoverPosition = true)
                        else reviewBoxCps()
                    } else reviewBoxCps("CPを確認してください。")
                }
                is BoxCpDecision.EditCp -> {
                    if (decision.index in collectedCps.indices && decision.cp in 10..99999 &&
                        collector.editCp(decision.index, decision.cp)) {
                        clearSlotStatus(decision.index)
                        excludedSlots.remove(decision.index)
                        collectedCps = collector.flattenedCps()
                        cpIndex = nextPendingIndex()
                        runCatching { saveProgress() }
                        val canAutoContinue = !collectionComplete && !uncollectedPage && !unplacedCurrentPage &&
                            !hasUnresolvedMissingCps() && currentPage != null
                        if (port.foreground() && canAutoStartAfterRepair()) startIvFromPage()
                        else if (canAutoContinue && port.foreground()) continueCollection(recoverPosition = true)
                        else reviewBoxCps()
                    } else reviewBoxCps("保存済みの枠または不正なCPは変更できません。")
                }
                is BoxCpDecision.ClearCp -> {
                    if (decision.index in collectedCps.indices && collector.editCp(decision.index, null)) {
                        clearSlotStatus(decision.index)
                        excludedSlots.remove(decision.index)
                        collectedCps = collector.flattenedCps()
                        cpIndex = nextPendingIndex()
                        runCatching { saveProgress() }
                        reviewBoxCps()
                    } else reviewBoxCps("保存済みの枠は変更できません。")
                }
                is BoxCpDecision.ToggleExclude -> {
                    applyExcludeToggle(decision.index, decision.exclude)
                    val canAutoContinue = !collectionComplete && !uncollectedPage && !unplacedCurrentPage &&
                        !hasUnresolvedMissingCps() && currentPage != null
                    if (port.foreground() && canAutoStartAfterRepair()) startIvFromPage()
                    else if (canAutoContinue && port.foreground()) continueCollection(recoverPosition = true)
                    else reviewBoxCps()
                }
            }
        }
    }

    private fun restartFromBeginning() {
        if (collectedCps.isNotEmpty()) {
            val archived = runCatching {
                port.archiveCheckpoint(
                    ResumeState(
                        collectedCps, cpIndex, saved, lastTapPoint,
                        lastSavedLabel = lastSavedLabel, collectingCps = collectingCps,
                        collectionComplete = collectionComplete, uncollectedPage = uncollectedPage,
                        readSlots = readSlots.toSet(), pendingPage = reviewAfterUnplacedPage || unplacedCurrentPage,
                        excludedSlots = excludedSlots.toSet(),
                        slotStatuses = BoxSlotStatus.checkpointEvidence(collectedCps, slotStatusEvidence),
                        savedRecords = validSavedRecords(),
                    )
                )
            }.getOrDefault(false)
            if (!archived) {
                reviewBoxCps("CP計画を履歴に退避できませんでした。現在の計画を保持しました。", persist = false)
                return
            }
        }
        if (runCatching { port.clearCheckpoint() }.isFailure) {
            reviewBoxCps("CP計画をリセットできませんでした。現在の計画を保持しました。", persist = false)
            return
        }
        collector.restore(emptyList())
        slotReferences.clear()
        slotStatusEvidence.clear()
        savedRecords.clear()
        markReopenedBadges(emptyList())
        excludedSlots.clear()
        readSlots.clear()
        attempted.clear()
        captureHistory.clear()
        boxOcrHistory.clear()
        collectedCps = emptyList()
        cpIndex = -1
        saved = 0
        lastTapPoint = null
        lastSavedLabel = null
        collectingCps = true
        collectionComplete = false
        uncollectedPage = false
        unplacedCurrentPage = false
        reviewAfterUnplacedPage = false
        checkingBottom = false
        pendingCandidatePlan = null
        currentPage = null
        currentPageFrame = null
        currentPageOffset = null
        pagesScanned = 0
        scrollAttempts = 0
        nudge = null
        lastNudgeKnown = 0
        nudges = 0
        forwardOrigin = null
        bottomConfirmRetries = 0
        sameTailPageStreak = 0
        scanWaitSince = -1L
        candidate = null
        busy = false
        stage = Stage.SCAN_BOX
        port.hint("最初からボックスCPを読み取り中…")
        schedule(0L)
    }

    private fun missingTargetGuide(indices: List<Int>, offset: Int, rowCount: Int): String {
        val last = offset + rowCount - 1
        val target = indices.minByOrNull { index ->
            val row = index / 3
            when {
                row < offset -> offset - row
                row > last -> row - last
                else -> 0
            }
        } ?: return "ミニマップの赤枠を目印にしてください。"
        val row = target / 3
        val rows = collectedCps.chunked(3)
        fun anchor(above: Boolean): String? {
            val candidates = if (above) (row - 1 downTo 0) else (row + 1 until rows.size)
            val nearby = candidates.firstOrNull { i -> rows[i].any { it != null } } ?: return null
            val cps = rows[nearby].mapIndexedNotNull { c, cp ->
                cp?.let { "${listOf("左", "中", "右")[c]}CP$it" }
            }
            return "${nearby + 1}行目 ${cps.joinToString("／")}"
        }
        val anchors = listOfNotNull(anchor(true), anchor(false)).joinToString("、")
        val direction = if (row < offset) "上側" else "下側"
        return "保存計画の${row + 1}行目（表示範囲より$direction）が未認識です。目印: " +
            anchors.ifEmpty { "周囲の既知CPなし" } + "（同じCPの並びがある場合は前後も照合してください）"
    }

    // Explicit user action only. Never alter CPs, saved records or scan order.
    private fun recollectSlotStatus(index: Int) {
        val cp = collectedCps.getOrNull(index)
        val linked = validSavedRecords()[index]
        if (cp == null || index in excludedSlots || (index in readSlots && linked == null)) {
            reviewBoxCps("履歴と一意に対応する枠を選択してください。対応不明の保存済み個体は履歴から訂正できます。")
            return
        }
        stage = Stage.READING_BOX_PAGE
        busy = true
        beginAttempt("manual_status_recollect")
        handler.postDelayed(captureTimeout, 20_000L)
        port.readManualBoxPage { raw ->
            if (stage != Stage.READING_BOX_PAGE) return@readManualBoxPage
            handler.removeCallbacks(captureTimeout)
            busy = false
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@readManualBoxPage
            }
            recordBoxOcr(raw.diagnostics)
            val page = trimRecollectionPage(raw)
            val frame = page.frame ?: port.frame()
            val offset = collector.locatePage(page.rows)
            val slot = offset?.let { BoxGridCpReader.Slot(index / 3 - it, index % 3) }
            val observed = slot?.let { page.statuses[it] }
            val matches = offset != null && slot != null && frame != null &&
                page.rows.getOrNull(slot.row)?.cps?.getOrNull(slot.column) == cp &&
                collectedCps.getOrNull(index) == cp
            if (!matches || offset == null) {
                reviewBoxCps("対象枠と周囲のCPが一意に一致しません。対象が見える同じBOXを表示してください。")
                return@readManualBoxPage
            }
            // Refresh only the selected slot's status. The existing collector is unchanged.
            val before = slotStatusEvidence[index]
            if (linked != null) {
                val status = observed?.takeIf { it.cp == cp }?.hint
                val earlier = before?.hint
                if (status !in setOf(BoxSlotStatus.SHADOW, BoxSlotStatus.PURIFIED) ||
                    before?.manualStatus != null ||
                    (earlier in setOf(BoxSlotStatus.SHADOW, BoxSlotStatus.PURIFIED) && earlier != status) ||
                    !port.updateSavedStatus(linked, checkNotNull(status), manual = false)) {
                    reviewBoxCps("保存済み区分は変更しませんでした。未検出・矛盾・手動指定・履歴の状態を確認してください。")
                    return@readManualBoxPage
                }
            }
            val statuses = if (slot != null && observed != null && observed.cp == cp && observed.badge() != null)
                mapOf(slot to observed) else emptyMap()
            usePage(page.copy(statuses = statuses), frame, offset)
            val confirmed = slotStatusEvidence[index]?.badge()
            addAttemptStep("status_recollect slot=$index result=${confirmed?.name ?: "NONE"}")
            emitAttempt("BOX_RECOLLECT", Stage.READING_BOX_PAGE, if (statuses.isEmpty()) "NO_PROGRESS" else "OK",
                failed = statuses.isEmpty())
            val note = when {
                statuses.isEmpty() -> "区分マークを検出できませんでした。以前の証拠を保持しました。"
                confirmed == ShadowRecognizer.BoxEvidence.CONFLICT -> "区分の証拠が矛盾しています。手動で指定できます。"
                before?.manualStatus != null -> "手動指定を保持しました。"
                linked != null -> "保存済み履歴の区分を更新しました。"
                else -> "区分マークを再確認しました。"
            }
            reviewBoxCps(note)
        }
        if (busy) schedule()
    }

    private fun setManualSlotStatus(index: Int, status: BoxSlotStatus) {
        val cp = collectedCps.getOrNull(index)
        val linked = validSavedRecords()[index]
        if (cp == null || index in excludedSlots || (index in readSlots && linked == null)) {
            reviewBoxCps("履歴と一意に対応する枠を選択してください。")
            return
        }
        // A reopened duplicate is not identified by CP alone. Require the
        // selected card to be on a uniquely aligned page before manual assignment.
        val duplicate = collectedCps.count { it == cp } > 1
        val page = currentPage
        val offset = currentPageOffset
        val onPlacedPage = !unplacedCurrentPage && page != null && offset != null &&
            page.rows.getOrNull(index / 3 - offset)?.cps?.getOrNull(index % 3) == cp
        if (unplacedCurrentPage || (duplicate && !onPlacedPage)) {
            reviewBoxCps("対象枠の位置が未確認です。先に区分を再読み取りしてください。")
            return
        }
        if (linked != null && !port.updateSavedStatus(linked, status, manual = true)) {
            reviewBoxCps("履歴の区分を更新できませんでした。以前の状態を保持しました。")
            return
        }
        if (status == BoxSlotStatus.UNKNOWN) clearSlotStatus(index)
        else {
            slotStatusEvidence[index] = BoxSlotStatus.Observation(cp, emptySet(), status)
            if (onPlacedPage || !duplicate) freshBadgeSlots[index] = cp
            slotReferences[index]?.let { slotReferences[index] = it.copy(observedStatus = slotStatusEvidence[index]) }
        }
        reviewBoxCps("CP$cp の区分を${status.label}に変更しました。")
    }

    private fun recollectCurrentPage() {
        stage = Stage.READING_BOX_PAGE
        busy = true
        beginAttempt("manual_recollect")
        handler.postDelayed(captureTimeout, 20_000L)
        port.readManualBoxPage { rawPage ->
            if (stage != Stage.READING_BOX_PAGE) return@readManualBoxPage
            handler.removeCallbacks(captureTimeout)
            busy = false
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@readManualBoxPage
            }
            recordBoxOcr(rawPage.diagnostics)
            val page = trimRecollectionPage(rawPage)
            val missingBeforeIndices = collectedCps.indices.filter { collectedCps[it] == null && it !in excludedSlots }
            val before = missingBeforeIndices.size
            val latest = page.frame ?: port.frame()

            fun finishManualPage(finalPage: BoxPageResult, offset: Int) {
                fun onPage(index: Int) = index / 3 - offset in finalPage.rows.indices
                val priorTargetOnScreen = missingBeforeIndices.any(::onPage)
                val corrections = collector.repairPageWithCorrections(
                    finalPage.rows,
                    offset,
                    allowOverrideOccupied = true,
                    // A page without the requested gap is not a reason to
                    // rewrite already known CPs in a possibly damaged plan.
                    overwriteConflicts = before == 0 || priorTargetOnScreen,
                )
                if (corrections.isNotEmpty()) {
                    addAttemptStep(
                        "recollect_corrected=${corrections.joinToString(",") { "${it.index + 1}:${it.oldCp}->${it.newCp}" }}"
                    )
                }
                reviewAfterUnplacedPage = false
                sameTailPageStreak = 0
                usePage(finalPage, latest, offset)
                // Recollection can extend the plan. Count actual fills separately
                // from new gaps, without letting new targets authorize overwrites.
                val missingAfter = collectedCps.indices.filter { collectedCps[it] == null && it !in excludedSlots }
                val remaining = missingAfter.size
                val filled = missingBeforeIndices.count { collectedCps.getOrNull(it) != null }
                val anyTargetOnScreen = priorTargetOnScreen || missingAfter.any(::onPage)
                val correctedCount = corrections.size
                val resultReason = when {
                    remaining == 0 -> "OK"
                    filled > 0 || correctedCount > 0 -> "PARTIAL_OK"
                    !anyTargetOnScreen -> "TARGET_NOT_VISIBLE"
                    else -> "NO_PROGRESS"
                }
                addAttemptStep("recollect offset=$offset filled=$filled corrected=$correctedCount missing=$before->$remaining onScreen=$anyTargetOnScreen result=$resultReason")
                emitAttempt("BOX_RECOLLECT", Stage.READING_BOX_PAGE, resultReason, failed = filled == 0 && correctedCount == 0 && remaining > 0)
                if (checkingBottom && collector.reachesTail(finalPage.rows, offset)) {
                    checkingBottom = false
                    collectionComplete = true
                    runCatching { saveProgress() }
                }
                val canAutoContinue = !collectionComplete && !uncollectedPage && !unplacedCurrentPage &&
                    !hasUnresolvedMissingCps()
                if (canAutoStartAfterRepair()) {
                    if (correctedCount > 0) port.hint("CPを${correctedCount}件修正して評価読取を開始します")
                    startIvFromPage()
                } else if (canAutoContinue) {
                    if (correctedCount > 0) port.hint("CPを${correctedCount}件修正して収集を再開します")
                    continueCollection(recoverPosition = true)
                } else {
                    val filledMsg = if (filled > 0) "${filled}件のCPを補完しました。" else null
                    val correctedMsg = if (correctedCount > 0) {
                        val details = corrections.take(3).joinToString("、") { "CP${it.oldCp}→CP${it.newCp}" }
                        "${correctedCount}件のCPを修正しました（$details）。"
                    } else null
                    val prefixMsg = listOfNotNull(correctedMsg, filledMsg).joinToString("\n").takeIf { it.isNotEmpty() }
                    val note = when {
                        remaining == 0 && uncollectedPage ->
                            listOfNotNull(prefixMsg, "未収集の続きが残っています。収集を続けるか、このまま個体値読み取りを開始できます。").joinToString("\n")
                        remaining == 0 && !collectionComplete ->
                            listOfNotNull(prefixMsg, "未認識のCPはありません。収集を続けるか、個体値読み取りを開始できます。").joinToString("\n")
                        filled > 0 || correctedCount > 0 ->
                            listOfNotNull(prefixMsg, if (remaining > 0) "残りの赤枠を表示して再読み取りできます。" else null).joinToString("\n")
                        remaining == 0 -> "未認識のCPはありません。"
                        !anyTargetOnScreen ->
                            "表示中の範囲に対象の未認識枠が含まれていません。\n" +
                                missingTargetGuide(missingAfter, offset, finalPage.rows.size) +
                                "\nミニマップの目印周辺を表示して「この画面を再読み取り」を押してください。"
                        else ->
                            "対象枠のCPを読み取れませんでした（拡大・補正後も未認識）。通知や重なりを外すか少し動かして「この画面を再読み取り」、または「CP手入力」を行ってください。"
                    }
                    reviewBoxCps(note)
                }
            }

            fun resolveOffset(candidatePage: BoxPageResult): Int? =
                if (collector.rowCount() == 0 && candidatePage.rows.isNotEmpty() && !collectionComplete) {
                    collector.appendPage(candidatePage.rows)
                    collector.lastPageOffset
                } else {
                    sameScreenOffset(candidatePage, latest, fillingOnly = true)
                        ?: collector.locatePage(candidatePage.rows, allowExtend = !collectionComplete, allowOverrideOccupied = true)
                        ?: sameScreenOffset(candidatePage, latest, fillingOnly = true, allowMinorConflicts = true)
                        ?: collector.locatePageAllowingMinorConflicts(
                            candidatePage.rows,
                            allowExtend = !collectionComplete,
                            allowOverrideOccupied = true,
                        )
                }

            fun failPlacement(candidatePage: BoxPageResult) {
                val diag = if (candidatePage.rows.isEmpty()) "empty_rows"
                else collector.diagnoseLocateFailure(candidatePage.rows, allowExtend = !collectionComplete)
                addAttemptStep("align method=manual_locate result=rejected:$diag")
                emitAttempt("BOX_RECOLLECT", Stage.READING_BOX_PAGE, "PLACEMENT_FAILED", failed = true)
                val guidance = when {
                    candidatePage.rows.isEmpty() ->
                        "画面からCPを読み取れませんでした。Pokémon GOで対象のBOX一覧を表示し、障害物を避けて再試行してください。"
                    diag.startsWith("ambiguous") ->
                        "同じCPの並びが複数あるため位置を特定できません。周囲の異なるCPが2行以上見える位置へスクロールして再試行してください。"
                    diag == "conflict" ->
                        "保存済みのCPと一致しないため反映を保留しました。同じBOX・同じ並び順を表示して再試行してください。"
                    else ->
                        "位置を一意に特定できません（$diag）。赤枠と前後の既知CPが2件以上見える範囲を表示して再試行してください。"
                }
                reviewBoxCps(guidance)
            }

            if (page.rows.isEmpty()) {
                failPlacement(page)
                return@readManualBoxPage
            }

            val initialOffset = resolveOffset(page)
            if (initialOffset == null) {
                val pageMissing = BoxGridCpReader.missingSlots(page.rows)
                val recover = page.recover
                if (recover != null && pageMissing.isNotEmpty()) {
                    busy = true
                    handler.postDelayed(captureTimeout, 20_000L)
                    recover.invoke(pageMissing) { recovered ->
                        if (stage != Stage.READING_BOX_PAGE) return@invoke
                        handler.removeCallbacks(captureTimeout)
                        busy = false
                        if (!port.foreground()) {
                            stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                            return@invoke
                        }
                        recordBoxOcr(recovered.diagnostics)
                        val recoveredOffset = resolveOffset(recovered)
                        if (recoveredOffset == null) failPlacement(recovered)
                        else {
                            addAttemptStep("align method=recover_then_locate offset=$recoveredOffset")
                            finishManualPage(recovered, recoveredOffset)
                        }
                    }
                    if (busy) schedule()
                    return@readManualBoxPage
                }
                failPlacement(page)
                return@readManualBoxPage
            }

            addAttemptStep("align method=manual_locate offset=$initialOffset")
            val targetSlots = buildSet {
                addAll(BoxGridCpReader.missingSlots(page.rows))
                for (r in page.rows.indices) {
                    for (c in 0..2) {
                        val idx = (initialOffset + r) * 3 + c
                        if (idx in collectedCps.indices && collectedCps[idx] == null && idx !in excludedSlots &&
                            page.rows[r].cps.getOrNull(c) == null
                        ) {
                            add(BoxGridCpReader.Slot(r, c))
                        }
                    }
                }
            }
            val recover = page.recover
            if (recover != null && targetSlots.isNotEmpty()) {
                busy = true
                handler.postDelayed(captureTimeout, 20_000L)
                recover.invoke(targetSlots) { recovered ->
                    if (stage != Stage.READING_BOX_PAGE) return@invoke
                    handler.removeCallbacks(captureTimeout)
                    busy = false
                    if (!port.foreground()) {
                        stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                        return@invoke
                    }
                    recordBoxOcr(recovered.diagnostics)
                    finishManualPage(recovered, initialOffset)
                }
                if (busy) schedule()
                return@readManualBoxPage
            }
            finishManualPage(page, initialOffset)
        }
    }

    private fun canAutoStartAfterRepair(): Boolean {
        if (!collectionComplete || uncollectedPage || hasUnresolvedMissingCps()) return false
        if (nextPendingIndex() < 0) return true
        val frame = port.frame() ?: return false
        return currentPageFrame?.sameBoxViewport(frame) == true && visibleTarget() != null
    }

    private fun hasReliableBottomProof(frame: ReaderAutoScan.Frame): Boolean {
        val page = currentPage ?: return false
        val offset = currentPageOffset ?: return false
        if (unplacedCurrentPage || uncollectedPage || page.rows.isEmpty()) return false
        if (currentPageFrame?.sameBoxViewport(frame) != true) return false
        if (hasUnresolvedMissingCps() || !collector.reachesTail(page.rows, offset)) return false
        if (visibleTarget() == null && nextPendingIndex() >= 0) return false
        val partialLastRow = page.rows.last().occupiedCount in 1..2
        val matchesExpectedCount = expectedTotalCount?.let { it > 0 && collectedCps.size == it } == true
        return partialLastRow || matchesExpectedCount
    }

    private fun nextPendingIndex(): Int =
        collectedCps.indices.lastOrNull { it !in readSlots && it !in excludedSlots } ?: -1

    private fun visibleTarget(): Pair<Float, Float>? {
        val page = currentPage ?: return null
        val offset = currentPageOffset ?: return null
        val index = nextPendingIndex()
        if (index < 0) return null
        val row = index / 3 - offset
        if (row !in page.rows.indices) return null
        return page.cardTapPoint(row, index % 3)
            ?: page.lastTapPoint?.takeIf { row == page.rows.lastIndex && index % 3 == page.rows.last().occupiedCount - 1 }
    }

    private fun startIvFromPage() {
        if (nextPendingIndex() < 0 && collectionComplete && !uncollectedPage && !hasUnresolvedMissingCps()) {
            stop("ボックスCP逆順読み取りを完了しました", StopReason.COMPLETED)
            return
        }
        val current = port.frame()
        val tap = visibleTarget()
        if (tap == null || current == null || current.appraisal || currentPageFrame?.sameBoxViewport(current) != true) {
            val target = nextPendingIndex().takeIf { it >= 0 }?.let { BoxReverseCheckpoint.missingCpPosition(collectedCps, it) }
            reviewBoxCps("Pokémon GOで個体値読み取りを始める枠${target?.let { "（$it）" } ?: ""}を表示し、現在の画面から再収集してください。")
            return
        }
        cpIndex = nextPendingIndex()
        collectingCps = false
        runCatching { saveProgress() }
        clearBoxSelection(currentPage?.selection) {
            port.showReturnToBox(true)
            tapLastCard(tap)
        }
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
        port.hint("個体値読み取りを開始します（一覧 ${collectedCps.size}体）")
        busy = true
        boxPositionVerified = false
        port.tapPoint(tap.first, tap.second) { ok ->
            if (stage != Stage.TAP_LAST) return@tapPoint
            busy = false
            if (!ok) {
                stop("最後の個体をタップできませんでした", StopReason.TAP_FAILED)
                return@tapPoint
            }
            // The tap was on a placed BOX slot; WAIT_DETAIL still requires a stable detail.
            boxPositionVerified = true
            detailWaitSince = now()
            appraisalOpens = 0
            candidate = null
            stage = Stage.WAIT_DETAIL
            schedule(1000L)
        }
        if (busy) schedule()
    }

    private fun compactSavedLabel(label: String): String {
        val parts = label.split("・")
        val concise = parts.filter { it.endsWith("体目") || it.startsWith("CP") ||
            it in setOf("シャドウ", "リトレーン", "区分未確認") }
        return concise.joinToString("・").ifBlank { label }
    }

    private fun captureCurrentDetail(current: ReaderAutoScan.Frame) {
        stage = Stage.CAPTURE_DETAIL
        if (!unboundedReverse && (cpIndex in readSlots || cpIndex in excludedSlots)) {
            advanceAfterDetail(current)
            return
        }
        val expectedCp = if (unboundedReverse || uncollectedPage) null else collectedCps.getOrNull(cpIndex)
        val ordinal = if (unboundedReverse) saved + 1 else collectedCps.size - cpIndex
        val status = if (collectionComplete && !uncollectedPage && !unplacedCurrentPage && expectedCp != null)
            BoxSlotStatus.forReverseCapture(slotStatusEvidence, collectedCps, cpIndex,
                boxPositionVerified, reopenedBadgeCps, freshBadgeSlots) else null
        val currentLabel = if (unboundedReverse) "続きを逆順読取 累計${ordinal}体目"
            else "逆順読取 $ordinal/${collectedCps.size}体目" + (expectedCp?.let { " (CP$it)" } ?: "")
        val boxLabel = when (status) {
            ShadowRecognizer.BoxEvidence.SHADOW -> "BOX：シャドウ"
            ShadowRecognizer.BoxEvidence.PURIFIED -> "BOX：リトレーン"
            else -> null
        }
        val compactCurrent = listOfNotNull(currentLabel, boxLabel).joinToString(" ")
        port.hint(listOfNotNull(compactCurrent, lastSavedLabel?.let { "直前：${compactSavedLabel(it)}" }).joinToString("\n"))
        busy = true
        handler.postDelayed(captureTimeout, 30_000L)
        port.captureBoxDetail(current, recordId, expectedCp, status) { outcome ->
            if (stage != Stage.CAPTURE_DETAIL) return@captureBoxDetail
            val planBadge = slotStatusEvidence[cpIndex]?.badge()
            val statusTrace = "box_status slot=${if (unboundedReverse) "unbounded" else cpIndex.toString()} " +
                "plan=${planBadge?.name ?: "NONE"} verified=$boxPositionVerified " +
                "complete=$collectionComplete uncollected=$uncollectedPage unplaced=$unplacedCurrentPage " +
                "passed=${status?.name ?: "NONE"} method=${outcome.shadowMethod ?: "UNAVAILABLE"}"
            addAttemptStep(statusTrace)
            handler.removeCallbacks(captureTimeout)
            busy = false
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@captureBoxDetail
            }
            val resolvedCp = expectedCp ?: outcome.displayCp?.takeIf { outcome.cpCandidates.size <= 1 }
            if (!unboundedReverse && !uncollectedPage && expectedCp == null && resolvedCp != null &&
                cpIndex in collectedCps.indices) {
                collectedCps = collectedCps.toMutableList().apply { this[cpIndex] = resolvedCp }
            }
            if (outcome.phase != OverlayIvProcessor.Phase.SAVED && !outcome.boxStatusReviewOnly) {
                val canReviewImmediately = !autoPendingAfterReview &&
                    outcome.phase == OverlayIvProcessor.Phase.REVIEW &&
                    outcome.recordId.isNotBlank() &&
                    resolvedCp != null &&
                    outcome.formCandidates.size > 1
                if (canReviewImmediately) {
                    reviewUnresolvedDetail(
                        current = current,
                        outcome = outcome,
                        expectedCp = expectedCp,
                        resolvedCp = resolvedCp,
                        ordinal = ordinal,
                    )
                    return@captureBoxDetail
                }
                detailRetries++
                if (detailRetries < MAX_RETRIES) {
                    port.hint(listOfNotNull("評価を再読取中（${outcome.text}）", boxLabel).joinToString(" "))
                    stage = Stage.WAIT_DETAIL
                    detailWaitSince = now()
                    candidate = null
                    schedule(700L)
                    return@captureBoxDetail
                }
                if (!autoPendingAfterReview && outcome.phase == OverlayIvProcessor.Phase.REVIEW &&
                    outcome.recordId.isNotBlank()
                ) {
                    reviewUnresolvedDetail(
                        current = current,
                        outcome = outcome,
                        expectedCp = expectedCp,
                        resolvedCp = resolvedCp,
                        ordinal = ordinal,
                    )
                    return@captureBoxDetail
                }
                startHoldCurrent(current, outcome, expectedCp, resolvedCp)
                if (busy) schedule()
                return@captureBoxDetail
            }
            val resultLabel = if (outcome.boxStatusReviewOnly) "BOX_STATUS_PENDING" else "SAVED"
            captureHistory.add(
                "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                    "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> $resultLabel(結果=${outcome.displayCp?.let { "CP$it" } ?: "未認識"}) / $statusTrace"
            )
            saved++
            if (!unboundedReverse && !uncollectedPage) readSlots.add(cpIndex)
            if (outcome.recordId.isBlank() || outcome.recordId == recordId) rememberSavedRecord(resolvedCp, recordId)
            val name = outcome.speciesName?.takeIf { it.isNotBlank() && it != "要確認" }
            val savedStatus = when {
                outcome.boxStatusReviewOnly -> "区分未確認"
                outcome.shadowState == ShadowRecognizer.State.SHADOW -> "シャドウ"
                outcome.shadowState == ShadowRecognizer.State.PURIFIED -> "リトレーン"
                else -> null
            }
            lastSavedLabel = listOfNotNull("${ordinal}体目", name, resolvedCp?.let { "CP$it" }, savedStatus).joinToString("・")
            if (!outcome.boxStatusReviewOnly) port.saved(recordId)
            else port.captureProvisionalReceipt(
                outcome.savedProvisional?.takeIf {
                    outcome.added && outcome.phase == OverlayIvProcessor.Phase.REVIEW &&
                        outcome.shadowState == ShadowRecognizer.State.UNKNOWN
                }?.let { provisional ->
                    BoxProvisionalCapture.capture(cpIndex, expectedCp, outcome.displayCp, recordId,
                        provisional.recordId, provisional.dex,
                        !unboundedReverse && collectionComplete && !uncollectedPage &&
                            !unplacedCurrentPage && boxPositionVerified, durableProvisional = true)
                }
            )
            port.hint("$currentLabel\n" + if (outcome.boxStatusReviewOnly)
                "仮保存：${compactSavedLabel(lastSavedLabel.orEmpty())}" else "保存済み：${compactSavedLabel(lastSavedLabel.orEmpty())}")
            if (outcome.pendingTagVisible && !outcome.boxStatusReviewOnly) {
                startUnholdCurrent(current, expectedCp, resolvedCp)
                if (busy) schedule()
            } else {
                advanceAfterDetail(current)
            }
        }
        if (busy) schedule()
    }

    private fun reviewUnresolvedDetail(
        current: ReaderAutoScan.Frame,
        outcome: OverlayIvProcessor.Outcome,
        expectedCp: Int?,
        resolvedCp: Int?,
        ordinal: Int,
    ) {
        stage = Stage.REVIEW_DETAIL
        port.hint("個体名の確認・見本登録待ち（${ordinal}体目）")
        val generation = ++reviewGeneration
        val request = DetailReviewRequest(
            recordId = outcome.recordId,
            diagnosticText = outcome.text,
            displayIv = outcome.displayIv,
            displayCp = resolvedCp,
            ordinal = ordinal,
            totalCount = if (unboundedReverse) saved + 1 else collectedCps.size,
            cpCandidates = outcome.cpCandidates,
            formCandidates = outcome.formCandidates,
        )
        port.reviewDetail(request) { decision ->
            if (stage != Stage.REVIEW_DETAIL || reviewGeneration != generation) return@reviewDetail
            port.dismissDetailReview()
            if (decision == DetailReviewDecision.Stop) {
                cancel()
                return@reviewDetail
            }
            fun proceed(attempt: Int) {
                if (stage != Stage.REVIEW_DETAIL || reviewGeneration != generation) return
                if (!port.foreground()) {
                    // Overlay search input or IME dismissal can transiently hold focus for a frame or two.
                    if (attempt < 8) {
                        handler.postDelayed({ proceed(attempt + 1) }, 60L)
                        return
                    }
                    stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                    return
                }
                when (decision) {
                    is DetailReviewDecision.Resolved -> {
                        val finalCp = decision.resolvedCp ?: resolvedCp
                        if (!unboundedReverse && !uncollectedPage && expectedCp == null && finalCp != null &&
                            cpIndex in collectedCps.indices
                        ) {
                            collectedCps = collectedCps.toMutableList().apply { this[cpIndex] = finalCp }
                        }
                        val name = decision.speciesName?.takeIf { it.isNotBlank() && it != "要確認" }
                        captureHistory.add(
                            "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                                "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> USER_TAUGHT(${name ?: "訂正"} / ${finalCp?.let { "CP$it" } ?: "未認識"})"
                        )
                        detailRetries = 0
                        saved++
                        if (!unboundedReverse && !uncollectedPage) readSlots.add(cpIndex)
                        rememberSavedRecord(finalCp, request.recordId)
                        lastSavedLabel = listOfNotNull("${ordinal}体目", name, finalCp?.let { "CP$it" }).joinToString("・")
                        port.saved(request.recordId)
                        if (outcome.pendingTagVisible) {
                            startUnholdCurrent(current, expectedCp, finalCp)
                            if (busy) schedule()
                        } else {
                            advanceAfterDetail(current)
                        }
                    }
                    is DetailReviewDecision.SkipWithPending -> {
                        if (decision.autoPendingForSession) autoPendingAfterReview = true
                        startHoldCurrent(current, outcome, expectedCp, resolvedCp)
                        if (busy) schedule()
                    }
                    DetailReviewDecision.Stop -> cancel()
                }
            }
            proceed(0)
        }
    }

    private fun startHoldCurrent(
        current: ReaderAutoScan.Frame,
        outcome: OverlayIvProcessor.Outcome,
        expectedCp: Int?,
        resolvedCp: Int?,
    ) = executeHoldTransition(
        current = current,
        hint = "評価解析に失敗したため #pending タグを付けてスキップします…",
        run = { done -> port.holdCurrent(current, resolvedCp, done) },
        onResult = { holdOutcome ->
            port.holdStatus(
                recordId,
                if (holdOutcome.tagged) ReaderAutoScan.HoldState.TAGGED else ReaderAutoScan.HoldState.TAG_FAILED,
                holdOutcome,
            )
            if (holdOutcome.tagged) {
                captureHistory.add(
                    "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                        "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> FAILED(${outcome.phase.name}) / #pending付与スキップ"
                )
                advanceAfterDetail(current, reopenAfterHold = true, holdRemoved = false)
            } else {
                captureHistory.add(
                    "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                        "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> FAILED(${outcome.phase.name}) / HOLD_FAILED(${holdOutcome.stage.name}/${holdOutcome.reason.name})"
                )
                stop(
                    "評価の解析に失敗し、#pendingタグも付けられませんでした（${holdOutcome.stage.name}/${holdOutcome.reason.name}）\n${outcome.text}",
                    StopReason.READ_FAILED,
                )
            }
        },
    )

    private fun startUnholdCurrent(
        current: ReaderAutoScan.Frame,
        expectedCp: Int?,
        resolvedCp: Int?,
    ) = executeHoldTransition(
        current = current,
        hint = "保存完了・#pending タグを自動解除しています…",
        run = { done -> port.unholdCurrent(current, resolvedCp, done) },
        onResult = { holdOutcome ->
            if (holdOutcome.tagged) {
                captureHistory.add(
                    "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                        "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> UNHOLD(#pending解除)"
                )
                advanceAfterDetail(current, reopenAfterHold = true, holdRemoved = true)
            } else {
                captureHistory.add(
                    "#${captureHistory.size + 1} (idx=${if (unboundedReverse) "OCR" else cpIndex.toString()}): " +
                        "割当=${expectedCp?.let { "CP$it" } ?: "OCR"} -> UNHOLD_FAILED(${holdOutcome.stage.name}/${holdOutcome.reason.name})"
                )
                stop(
                    "個体は保存済みですが #pending タグを解除できませんでした（${holdOutcome.stage.name}/${holdOutcome.reason.name}）",
                    StopReason.READ_FAILED,
                )
            }
        },
    )

    private fun executeHoldTransition(
        current: ReaderAutoScan.Frame,
        hint: String,
        run: (((GoHoldWorkflow.Result) -> Unit) -> Unit),
        onResult: (GoHoldWorkflow.Result) -> Unit,
    ) {
        stage = Stage.HOLDING
        port.hint(hint)
        busy = true
        handler.postDelayed(captureTimeout, GoHoldWorkflow.SCANNER_TIMEOUT_MS)
        run { holdOutcome ->
            if (stage != Stage.HOLDING) return@run
            handler.removeCallbacks(captureTimeout)
            busy = false
            if (!port.foreground()) {
                stop("GOが前面でなくなったため停止しました", StopReason.FOREGROUND_LOST)
                return@run
            }
            onResult(holdOutcome)
        }
    }

    private fun advanceAfterDetail(
        current: ReaderAutoScan.Frame,
        reopenAfterHold: Boolean = false,
        holdRemoved: Boolean = false,
    ) {
        if (!unboundedReverse) {
            val previousIndex = cpIndex
            do {
                cpIndex--
            } while (cpIndex >= 0 && cpIndex in excludedSlots)
            if (cpIndex != previousIndex - 1) boxPositionVerified = false
            if (cpIndex < 0) {
                if (collectionComplete && !uncollectedPage && !hasUnresolvedMissingCps() &&
                    collectedCps.indices.all { it in readSlots || it in excludedSlots }) {
                    stop("ボックスCP逆順読み取りを完了しました", StopReason.COMPLETED)
                } else {
                    cpIndex = nextPendingIndex()
                    collectingCps = true
                    stop("未認識・未収集または未保存の個体があります。取得済みの結果を保持しました", StopReason.BOX_INCOMPLETE)
                }
                return
            }
            runCatching { saveProgress() }
        }
        if (returnRequested) {
            returnToBox()
            return
        }
        if (reopenAfterHold) {
            appraisalBeforeHold = current
            holdFinishedAt = now()
            detailWaitSince = holdFinishedAt
            appraisalOpens = 0
            candidate = null
            stage = Stage.WAIT_DETAIL
            port.hint(if (holdRemoved) "#pending解除済み・次の個体へ移動する準備中" else "pending付与済み・次の個体へ移動する準備中")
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
        internal fun validateSavedRecords(cps: List<Int?>, read: Set<Int>, records: Map<Int, SavedSlotRecord>): Map<Int, SavedSlotRecord> {
            val cpCounts = cps.filterNotNull().groupingBy { it }.eachCount()
            val ids = records.values.groupingBy { it.recordId }.eachCount()
            return records.filter { (index, link) ->
                index in read && cps.getOrNull(index) == link.cp && cpCounts[link.cp] == 1 &&
                    link.recordId.isNotBlank() && ids[link.recordId] == 1
            }
        }
        private const val MAX_RETRIES = 3
        private const val MAX_SWIPE_RETRIES = 2
        private const val MAX_APPRAISAL_OPENS = 7
        private const val SCROLL_TIMEOUT_MS = 10_000L
        private const val DETAIL_TIMEOUT_MS = 15_000L
    }
}
