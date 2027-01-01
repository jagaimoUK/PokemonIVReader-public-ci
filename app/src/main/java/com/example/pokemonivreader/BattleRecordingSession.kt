package com.example.pokemonivreader

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Activity lifetime only. Neither frames, a file grant nor JSON go into saved state. */
internal class BattleRecordingSession(application: Application) : AndroidViewModel(application) {
    private val app = application
    enum class Phase { IDLE, SCAN, ANALYZE, PICK_FOLDER, WRITE, CLIP }
    var phase by mutableStateOf(Phase.IDLE)
        private set
    val busy get() = phase != Phase.IDLE
    var controller by mutableStateOf<BattleRecordingPause?>(null)
        private set
    var message by mutableStateOf("")
        private set
    var review by mutableStateOf<BattleRecordingReview?>(null)
        private set
    var matches by mutableStateOf<List<BattleBoundaryCandidates.Candidate>?>(null)
        private set
    var reviewMatches by mutableStateOf<List<BattleBoundaryCandidates.ReviewCandidate>>(emptyList())
        private set
    var replayClockReviewCount by mutableStateOf(0)
        private set
    var scannedUntilMs by mutableStateOf(0L)
        private set
    var scanComplete by mutableStateOf(false)
        private set
    private var scanState = BattleScanCheckpoint.State()
    private var checkpointBinding: BattleScanCheckpointDisk.Binding? = null
    private var bindingAttempted = false
    private var eta = BattleScanEta()
    var remainingSeconds by mutableStateOf<Long?>(null)
        private set
    var restoredExportUnknown by mutableStateOf(false)
        private set
    var permitReviewedIndividual by mutableStateOf(false)
        private set
    fun acknowledgePriorSaves() { if (!busy && restoredExportUnknown) permitReviewedIndividual=true }
    // Only the actual verified local source binding can provide a source hash.
    // Current scanner uses requested-time sample PTS and an uncalibrated visual
    // hint. Do not promote either to verified fingerprint/native evidence.
    fun saveList(): BattleTrainerSaveList.ListResult? {
        val hash=checkpointBinding?.source?.sha256 ?: return null
        val rows=matches.orEmpty().map { Triple(it.startMs,it.endMs,BattleTrainerSaveList.Kind.COMPLETE) } +
            reviewMatches.map { Triple(it.startMs,it.endMs,BattleTrainerSaveList.Kind.PARTIAL) }
        val input=rows.distinctBy{it.first to it.second}.map{(from,to,kind)->
            val id="${from}:${to}"
            val hint=scanState.replayHints.firstOrNull{it.startMs==from&&it.endMs==to}
            val clock=hint?.minuteOfDay?.let { BattleReplayDedup.Clock(it,null,BattleReplayDedup.ClockKind.UNKNOWN) }
            BattleReplayDedup.Candidate(id,hash,false,from*1000L,to*1000L,clock,
                kind==BattleTrainerSaveList.Kind.COMPLETE,false,emptyList())
        }
        val decisions=BattleReplayDedup.decide(input).associateBy{it.id}
        val candidates=rows.distinctBy{it.first to it.second}.map{(from,to,kind)->
            val id="${from}:${to}"
            val decision=decisions[id]
            // No independently verified native/visual input exists yet. Even a
            // future unexpected SKIP result is conservatively treated as review.
            val duplicate=if(decision?.action==BattleReplayDedup.Action.KEEP)BattleTrainerSaveList.Duplicate.KEEP
                else BattleTrainerSaveList.Duplicate.AMBIGUOUS
            BattleTrainerSaveList.Candidate(id,hash,from*1000L,to*1000L,kind,emptyList(),duplicate=duplicate)
        }
        return BattleTrainerSaveList.build(candidates)
    }

    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var selectedSavedCount by mutableStateOf(0)
        private set
    enum class SelectionSaveStatus { IDLE, SAVING, SUCCESS, FAILED, CANCELED }
    var selectionSaveStatus by mutableStateOf(SelectionSaveStatus.IDLE)
        private set
    fun selectionRows(): List<BattleSaveSelection.Row> {
        val model=saveList()
        val excluded=model?.excluded?.map{it.candidateId}?.toSet().orEmpty()
        val pending=model?.groups?.flatMap{it.rows}?.filter{it.duplicatePending}?.map{it.id}?.toSet().orEmpty()
        val rows=matches.orEmpty().map { Triple(it.startMs,it.endMs,BattleTrainerSaveList.Kind.COMPLETE) } +
            reviewMatches.map { Triple(it.startMs,it.endMs,BattleTrainerSaveList.Kind.PARTIAL) }
        return rows.distinctBy{it.first to it.second}.map{(from,to,kind)->
            val id="${from}:${to}"
            BattleSaveSelection.Row(id,from*1000L,to*1000L,kind,id in pending,id in excluded)
        }
    }
    private fun reconcileSelection() {
        selectedIds=BattleSaveSelection.reconcile(selectedIds,selectionRows())
    }
    fun toggleSaveSelection(id:String) {
        if(!busy&&scanComplete){selectedIds=BattleSaveSelection.toggle(selectedIds,id,selectionRows());selectedSavedCount=0;selectionSaveStatus=SelectionSaveStatus.IDLE}
    }
    fun selectAllForSave() {
        if(!busy&&scanComplete&&!restoredExportUnknown){selectedIds=BattleSaveSelection.all(selectionRows());selectedSavedCount=0;selectionSaveStatus=SelectionSaveStatus.IDLE}
    }
    fun clearSaveSelection() { if(!busy){ selectedIds=emptySet();selectedSavedCount=0;selectionSaveStatus=SelectionSaveStatus.IDLE } }
    fun toggleSaveGroup(ids:Set<String>) {
        if(busy||!scanComplete||restoredExportUnknown)return
        val allowed=ids.intersect(BattleSaveSelection.eligible(selectionRows()))
        selectedIds=if(allowed.all{it in selectedIds})selectedIds-allowed else selectedIds+allowed
        selectedSavedCount=0
        selectionSaveStatus=SelectionSaveStatus.IDLE
    }
    fun isClipAlreadySaved(row:BattleSaveSelection.Row):Boolean =
        clipSaves.findRequested(row.fromUs,row.toUs)!=null

    var checkpointWarning by mutableStateOf("")
        private set
    var output by mutableStateOf<Uri?>(null)
    var autoSaved by mutableStateOf(0)
        private set
    val autoComplete get() = scanComplete && matches?.let { it.isNotEmpty() && it.size == autoSaved } == true
    private val clipSaves = BattleClipSaveLedger<Uri>()
    private data class ReviewKey(val source: Uri, val folder: Uri, val sha256: String)
    private val reviewSaves = BattleReviewSaveLedger<ReviewKey>()
    private var task: Job? = null
    private data class Pending(val source: Uri, val bytes: ByteArray, val partial: Boolean = false)
    private var pending: Pending? = null
    private var analyzed: Pending? = null

    fun restoredAfterProcessDeath() {
        if (!busy && review == null && message.isEmpty()) {
            message = "前回の処理を復元できません。保存先を確認し、必要なら再分析してください。試合の保存選択はやり直してください。"
        }
    }

    fun reset(newSource: Boolean = false) {
        if (busy) return
        review = null
        analyzed = null
        message = ""
        output = null
        if (newSource) {
            matches = null
            reviewMatches = emptyList()
            replayClockReviewCount=0
            selectedIds=emptySet()
            selectedSavedCount=0
            selectionSaveStatus=SelectionSaveStatus.IDLE
            scanState = BattleScanCheckpoint.State()
            checkpointBinding = null
            bindingAttempted = false
            eta = BattleScanEta()
            remainingSeconds = null
            checkpointWarning = ""
            restoredExportUnknown = false
            permitReviewedIndividual = false
            scannedUntilMs = 0L
            scanComplete = false
            autoSaved = 0
            clipSaves.clear()
            reviewSaves.clear()
        }
    }

    fun stop() {
        controller?.pause()
        if (phase == Phase.SCAN) cancel()
    }

    fun cancel() {
        task?.cancel()
    }

    private fun run(
        phase: Phase, caption: String, failure: String,
        durationMs: Long? = null,
        logStage: BattleLocalDiagnosticLog.Stage? = when (phase) {
            Phase.ANALYZE -> BattleLocalDiagnosticLog.Stage.ANALYSIS
            Phase.WRITE -> BattleLocalDiagnosticLog.Stage.JSON_SAVE
            Phase.CLIP -> BattleLocalDiagnosticLog.Stage.CLIP_SAVE
            else -> null
        },
        work: suspend () -> String,
    ) {
        if (busy) return
        this.phase = phase
        message = caption
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val token = logStage?.let { BattleLocalDiagnosticLog.start(app, it, durationMs = durationMs) }
            var result = BattleLocalDiagnosticLog.Result.SUCCESS
            var reason = BattleLocalDiagnosticLog.Reason.NONE
            try {
                message = work()
            } catch (_: CancellationException) {
                result = BattleLocalDiagnosticLog.Result.CANCELED
                reason = BattleLocalDiagnosticLog.Reason.USER_CANCELLED
                message = when (phase) {
                    Phase.SCAN -> "区間検出を中止しました。走査済みの範囲は残ります。"
                    Phase.WRITE -> "分析ファイルの保存を中止しました。"
                    Phase.CLIP -> "切り出しを中止しました。別保存済みの動画と元動画は残ります。"
                    else -> "分析を中止しました。"
                }
            } catch (e: BattleClipPublishUncertain) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.STORAGE_ERROR
                message = e.message.orEmpty()
            } catch (e: BattleClipBoundaryConflict) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.AMBIGUOUS_BOUNDARY
                message = e.message.orEmpty()
            } catch (e: BattleReviewPublishUncertain) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.STORAGE_ERROR
                message = e.message.orEmpty()
            } catch (e: RecordingInputError) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.INVALID_SOURCE
                message = e.guidance
            } catch (e: BattleClipScanner.ScanFailure) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.SCAN_LIMIT
                message = e.guidance
            } catch (_: SecurityException) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.PERMISSION_DENIED
                message = if (phase == Phase.WRITE) "保存先と元録画の権限を確認してください。"
                    else "録画の権限がありません。「録画を選ぶ」から開き直してください。"
            } catch (_: FileNotFoundException) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.SOURCE_UNAVAILABLE
                message = if (phase == Phase.WRITE) "保存先または元録画を開けません。選び直してください。"
                    else "録画を開けません。「録画を選ぶ」から開き直してください。"
            } catch (_: Exception) {
                result = BattleLocalDiagnosticLog.Result.FAILURE
                reason = BattleLocalDiagnosticLog.Reason.INTERNAL_ERROR
                message = failure
            } finally {
                token?.let { BattleLocalDiagnosticLog.finish(app, it, result, reason, durationMs = durationMs) }
                task = null
                controller = null
                this@BattleRecordingSession.phase = Phase.IDLE
            }
        }
        task = job
        job.start()
    }

    private suspend fun scan(source: Uri, info: BattleClipSource): List<BattleBoundaryCandidates.Candidate> {
        val duration = info.durationUs / 1000L
        if (duration <= 0L) {
            BattleLocalDiagnosticLog.event(app, BattleLocalDiagnosticLog.Stage.BOUNDARY,
                BattleLocalDiagnosticLog.Result.FAILURE, BattleLocalDiagnosticLog.Reason.DURATION_UNAVAILABLE)
            throw BattleClipScanner.ScanFailure("録画の長さを確認できません。", BattleClipScanner.ScanFailureKind.WINDOW_REJECTED)
        }
        if (!bindingAttempted) {
            val binding = withContext(Dispatchers.IO) {
                BattleScanCheckpointDisk.bind(app,source,duration) { progress ->
                    withContext(Dispatchers.Main) { message = "元録画を照合中… $progress%" }
                }
            }
            checkpointBinding = binding
            bindingAttempted = true
            if (binding == null) checkpointWarning = "この録画では再起動後の続行情報を保存できません。処理中の範囲は保持します。"
            else {
                val restored = withContext(Dispatchers.IO) { BattleScanCheckpointDisk.load(app,binding) }
                if (restored != null) {
                    scanState = restored;scannedUntilMs = restored.scannedUntilMs
                    restoredExportUnknown = restored.exportMayHaveOccurred
                    matches = restored.confirmed;reviewMatches = restored.review
                    replayClockReviewCount=BattleReplayHintCollector.sameClockReviewCount(restored.replayHints)
                    scanComplete = scannedUntilMs == duration;reconcileAutoSaved();reconcileSelection()
                }
            }
        }
        val window = BattleScanWindowPlanner.nextWindow(duration, scannedUntilMs) ?: return matches.orEmpty()
        val windowStarted = System.nanoTime()
        val previousProgress = scannedUntilMs
        val token = BattleLocalDiagnosticLog.start(app, BattleLocalDiagnosticLog.Stage.BOUNDARY, durationMs = duration)
        var resultCode = BattleLocalDiagnosticLog.Result.FAILURE
        var reason = BattleLocalDiagnosticLog.Reason.INTERNAL_ERROR
        var samples: Int? = null
        var foundCount: Int? = null
        try {
            val result = withContext(Dispatchers.IO) {
                checkpointBinding?.let { if (!BattleScanCheckpointDisk.matches(app,source,it))
                    throw RecordingInputError("元録画が変わりました。録画を選び直してください。") }
                BattleClipScanner.scanWindow(app, source, duration, window) { progress ->
                    withContext(Dispatchers.Main) {
                        message = "対戦区間を探しています… この範囲 $progress%"
                        remainingSeconds = eta.remainingSeconds(duration-scannedUntilMs,(System.nanoTime()-windowStarted).coerceAtLeast(0)/1_000_000L)
                    }
                }.also {
                    checkpointBinding?.let { b -> if (!BattleScanCheckpointDisk.matches(app,source,b))
                        throw RecordingInputError("元録画が変わりました。録画を選び直してください。") }
                }
            }
            samples = result.observations.size
            // Commit a window only after successful completion. Retain prior windows
            // and absolute original times on cancellation/failure.
            val committed = BattleScanCheckpoint.advance(scanState, result.observations, window, duration)
            val found = committed.confirmed
            val reviewOnly = committed.review
            checkpointBinding?.let { b ->
                val saved = withContext(Dispatchers.IO) { BattleScanCheckpointDisk.save(app,b,committed) }
                checkpointWarning = if (saved) "" else "今回の続行情報を保存できません。以前の保存済み進捗は残ります。"
            }
            scanState = committed
            matches = found
            reviewMatches = reviewOnly
            replayClockReviewCount=BattleReplayHintCollector.sameClockReviewCount(committed.replayHints)
            scannedUntilMs = window.end
            eta.record(scannedUntilMs-previousProgress,(System.nanoTime()-windowStarted).coerceAtLeast(0)/1_000_000L)
            remainingSeconds=eta.remainingSeconds(duration-scannedUntilMs)
            scanComplete = scannedUntilMs == duration
            reconcileAutoSaved()
            reconcileSelection()
            foundCount = found.size
            resultCode = if (found.isEmpty()) BattleLocalDiagnosticLog.Result.NO_CANDIDATE else BattleLocalDiagnosticLog.Result.SUCCESS
            reason = when {
                result.observations.isEmpty() -> BattleLocalDiagnosticLog.Reason.EMPTY_SAMPLE
                found.isEmpty() && reviewOnly.isNotEmpty() -> BattleLocalDiagnosticLog.Reason.AMBIGUOUS_BOUNDARY
                found.isEmpty() -> BattleLocalDiagnosticLog.Reason.NO_BOUNDARY
                else -> BattleLocalDiagnosticLog.Reason.NONE
            }
            return found
        } catch (e: CancellationException) {
            remainingSeconds = null
            resultCode = BattleLocalDiagnosticLog.Result.CANCELED
            reason = BattleLocalDiagnosticLog.Reason.USER_CANCELLED
            throw e
        } catch (e: BattleClipScanner.ScanFailure) {
            reason = when (e.kind) {
                BattleClipScanner.ScanFailureKind.TIMEOUT -> BattleLocalDiagnosticLog.Reason.TIMEOUT
                BattleClipScanner.ScanFailureKind.UNSUPPORTED_FORMAT -> BattleLocalDiagnosticLog.Reason.UNSUPPORTED_FORMAT
                BattleClipScanner.ScanFailureKind.WINDOW_REJECTED -> BattleLocalDiagnosticLog.Reason.WINDOW_REJECTED
            }
            throw e
        } catch (e: SecurityException) {
            reason = BattleLocalDiagnosticLog.Reason.PERMISSION_DENIED
            throw e
        } catch (e: FileNotFoundException) {
            reason = BattleLocalDiagnosticLog.Reason.SOURCE_UNAVAILABLE
            throw e
        } finally {
            BattleLocalDiagnosticLog.finish(app, token, resultCode, reason, durationMs = duration,
                windowStartMs = window.start, windowEndMs = window.end, scanned = samples, resultCount = foundCount)
        }
    }

    fun detect(source: Uri, info: BattleClipSource) =
        run(Phase.SCAN, "対戦区間を探しています…", "この範囲の検出を続けられません。以前の確定範囲は残ります。") {
            var found = matches.orEmpty()
            // Keep processing only while this foreground operation is active.
            // Every window has its own capped decoder/OCR and absolute progress.
            // Cancellation or a failed window leaves all committed state intact.
            while (!scanComplete) found = scan(source, info)
            val remaining = if (!scanComplete) " 未走査の範囲があります。「次の範囲を探す」で続けられます。" else ""
            val review = if (reviewMatches.isNotEmpty()) " 要確認候補 ${reviewMatches.size}件。映像を確認・調整して個別保存できます。" else ""
            if (found.isEmpty()) "この走査範囲では試合の開始と終了を確定できませんでした。$review$remaining 手動指定も利用できます。"
            else "${found.size}試合の開始と終了を自動検出しました。$review$remaining"
        }

    fun analyze(source: Uri, info: BattleClipSource, start: Long, end: Long, partialKind: BattlePartialReviewEnvelope.EndKind? = null) =
        run(Phase.ANALYZE, "録画の時刻を確認中…", "映像を分析できません。端末に保存した対応形式の録画を選んでください。", durationMs = info.durationUs / 1000L) {
            val auto = matches.orEmpty().any { it.startMs * 1000 == start && it.endMs * 1000 == end }
            val partial = if (auto) null else partialKind ?: reviewMatches.firstOrNull {
                it.startMs * 1000L == start && it.endMs * 1000L == end
            }?.let { BattlePartialReviewEnvelope.kindFor(it) }
            val pause = BattleRecordingPause()
            controller = pause
            val (result, payload) = withContext(Dispatchers.IO) {
                val result = BattleRecordingAnalyzer.analyze(app, source, info, start, end, auto, pause) { percent ->
                    withContext(Dispatchers.Main) {
                        message = if (percent >= 85) "元録画を照合中… $percent%" else "選んだ範囲を分析中… $percent%"
                    }
                }
                val inner = result.toJson()
                val bytes = if (partial == null) inner.toByteArray(Charsets.UTF_8) else BattlePartialReviewEnvelope.wrap(inner, partial)
                result to Pending(source, bytes, partial != null)
            }
            review = result
            analyzed = payload
            if (partial == null) "観測候補を元の録画で確認してください。" else "部分録画の観測です。初手・勝敗・選出順は未確定です。"
        }

    fun prepare(source: Uri, result: BattleRecordingReview): Boolean {
        if (busy || review !== result) return false
        pending = analyzed?.takeIf { it.source == source } ?: return false
        phase = Phase.PICK_FOLDER
        message = "端末内の保存先フォルダを選んでください。"
        return true
    }

    fun folder(tree: Uri?, unavailable: Boolean = false) {
        val data = pending ?: return
        pending = null
        phase = Phase.IDLE
        if (tree == null) {
            BattleLocalDiagnosticLog.event(app, BattleLocalDiagnosticLog.Stage.JSON_SAVE,
                if (unavailable) BattleLocalDiagnosticLog.Result.FAILURE else BattleLocalDiagnosticLog.Result.CANCELED,
                if (unavailable) BattleLocalDiagnosticLog.Reason.SOURCE_UNAVAILABLE else BattleLocalDiagnosticLog.Reason.USER_CANCELLED)
            message = if (unavailable) "保存先を開けませんでした。" else "保存を取り消しました。分析結果は保持しています。"
            return
        }
        run(Phase.WRITE, "分析ファイルを保存中…", "保存できません。端末の空き容量と保存先を確認してください。") {
            val hash = MessageDigest.getInstance("SHA-256").digest(data.bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            val key = ReviewKey(data.source, tree, hash)
            if (reviewSaves.uncertain(key)) throw BattleReviewPublishUncertain()
            reviewSaves.find(key)?.let { existing ->
                if (!withContext(Dispatchers.IO) {
                    BattleReviewExport.matchesSaved(app.contentResolver, tree, existing, data.bytes)
                }) throw BattleReviewPublishUncertain()
                return@run if (data.partial) "$existing は部分録画として保存済みです。正式試合への登録はできません。" else "$existing は保存済みです。厳選アプリで試合の「録画を振り返る」から開いてください。"
            }
            // The IO block can commit even if its return to Main is cancelled.
            var published: String? = null
            var unknown = false
            try {
                withContext(Dispatchers.IO) {
                    try {
                        published = BattleReviewExport.save(app.contentResolver, data.source, tree, data.bytes, partial = data.partial)
                    } catch (e: BattleReviewPublishUncertain) {
                        unknown = true
                        throw e
                    }
                }
            } catch (e: Exception) {
                if (unknown) {
                    reviewSaves.markUncertain(key)
                    throw BattleReviewPublishUncertain()
                }
                if (e !is CancellationException || published == null) throw e
            }
            val saved = checkNotNull(published)
            reviewSaves.record(key, saved)
            if (data.partial) "$saved を部分録画として端末に保存しました。正式試合への登録はできません。" else "$saved を保存しました。厳選アプリで試合の「録画を振り返る」から開いてください。"
        }
    }

    private fun reconcileAutoSaved() {
        autoSaved = matches.orEmpty().count {
            clipSaves.findRequested(it.startMs * 1000, it.endMs * 1000) != null
        }
    }

    private fun recordClip(plan: BattleClipPlan, uri: Uri) {
        clipSaves.record(plan, uri)
        output = uri
        reconcileAutoSaved()
    }

    private suspend fun verifySavedClip(uri: Uri): Uri {
        if (!withContext(Dispatchers.IO) { BattleClipExporter.isPublishedClip(app, uri) })
            throw BattleClipPublishUncertain()
        return uri
    }

    private suspend fun savePlan(source: Uri, info: BattleClipSource, plan: BattleClipPlan): Boolean {
        if (clipSaves.uncertain(plan)) throw BattleClipPublishUncertain()
        clipSaves.find(plan)?.let { existing ->
            recordClip(plan, verifySavedClip(existing))
            return true
        }
        var published: Uri? = null
        var unknown = false
        try {
            withContext(Dispatchers.IO) {
                try {
                    published = BattleClipExporter.export(app, source, info, plan)
                } catch (e: BattleClipPublishUncertain) {
                    unknown = true
                    throw e
                }
            }
        } catch (e: Exception) {
            // Retain a successful result even if the IO->Main acknowledgement
            // was cancelled. Unknown publication must never be blindly retried.
            if (unknown) {
                clipSaves.markUncertain(plan)
                throw BattleClipPublishUncertain()
            }
            published?.let { recordClip(plan, it) }
            throw e
        }
        recordClip(plan, checkNotNull(published))
        return false
    }

    private suspend fun checkpointBeforeExport(source:Uri) {
        val binding=checkpointBinding ?: return
        if(!withContext(Dispatchers.IO){BattleScanCheckpointDisk.matches(app,source,binding)})
            throw RecordingInputError("元録画が変わりました。録画を選び直してください。")
        if (scanState.exportMayHaveOccurred) return
        val intent=scanState.copy(exportMayHaveOccurred=true)
        val written=withContext(Dispatchers.IO){BattleScanCheckpointDisk.save(app,binding,intent)}
        if(!written)throw RecordingInputError("別保存の再開情報を書けません。安全のため新しい別保存を開始しません。")
        scanState=intent
    }

    /** Explicit selected-video export, not analysis JSON or official game registration. */
    fun saveSelected(source:Uri,info:BattleClipSource) {
        if(busy)return
        val chosen=BattleSaveSelection.targets(selectedIds,selectionRows())
        if(!scanComplete || chosen.isEmpty()) {
            message="全体の検出後、別保存する試合を選んでください。"
            return
        }
        selectionSaveStatus=SelectionSaveStatus.SAVING
        run(Phase.CLIP,"選択した動画を別保存中…","選択した別保存を続けられません。保存済みの動画は残ります。",
            durationMs=info.durationUs/1000L,logStage=BattleLocalDiagnosticLog.Stage.CLIP_SAVE) {
            try {
            if(restoredExportUnknown && (!permitReviewedIndividual || chosen.size!=1))throw BattleClipPublishUncertain()
            checkpointBeforeExport(source)
            selectedSavedCount=0
            for(row in chosen) {
                message="選択した動画を別保存中… ${selectedSavedCount} / ${chosen.size}"
                if(clipSaves.uncertainRequested(row.fromUs,row.toUs))throw BattleClipPublishUncertain()
                val prior=clipSaves.findRequested(row.fromUs,row.toUs)
                if(prior!=null)output=verifySavedClip(prior)
                else {
                    val plan=withContext(Dispatchers.IO){BattleClipExporter.boundaries(app,source,info,row.fromUs,row.toUs)}
                    savePlan(source,info,plan)
                }
                selectedSavedCount++
            }
            selectionSaveStatus=SelectionSaveStatus.SUCCESS
            "選択した ${selectedSavedCount}件を Movies / GO Clips に別保存しました。"
            } catch(e:CancellationException) {
                selectionSaveStatus=SelectionSaveStatus.CANCELED
                throw e
            } catch(e:Exception) {
                selectionSaveStatus=SelectionSaveStatus.FAILED
                throw e
            }
        }
    }

    fun saveClip(source: Uri, info: BattleClipSource, selected: BattleClipPlan?) =
        run(Phase.CLIP, "試合を別保存中…", "別保存を続けられません。空き容量と形式を確認してください。保存済みの動画は残ります。",
            durationMs = info.durationUs / 1000L,
            logStage = if (selected != null || scanComplete && matches.orEmpty().isNotEmpty()) BattleLocalDiagnosticLog.Stage.CLIP_SAVE else null) {
            if (restoredExportUnknown && (selected == null || !permitReviewedIndividual))
                throw BattleClipPublishUncertain()
            if (selected != null) {
                checkpointBeforeExport(source)
                val reused = savePlan(source, info, selected)
                return@run if (reused) "この範囲は保存済みです。保存した動画を再生できます。"
                    else "Movies / GO Clips に別保存しました。"
            }
            val ranges = if (scanComplete) matches.orEmpty() else scan(source, info)
            if (restoredExportUnknown) throw BattleClipPublishUncertain()
            if (!scanComplete) return@run "まだ未走査の範囲があります。「次の範囲を探す」で検出を続けてください。確定済みの範囲は残ります。"
            if (ranges.isEmpty()) return@run "開始と結果を確認できませんでした。要確認候補または手動で切り出してください。"
            checkpointBeforeExport(source)
            for (candidate in ranges) {
                message = "試合を別保存中… $autoSaved / ${ranges.size}"
                val start = candidate.startMs * 1000L
                val end = candidate.endMs * 1000L
                if (clipSaves.uncertainRequested(start, end)) throw BattleClipPublishUncertain()
                val previous = clipSaves.findRequested(start, end)
                if (previous != null) {
                    output = verifySavedClip(previous)
                    continue
                }
                val plan = withContext(Dispatchers.IO) { BattleClipExporter.boundaries(app, source, info, start, end) }
                savePlan(source, info, plan)
            }
            "${autoSaved}試合を Movies / GO Clips に別保存しました。"
        }
}
