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
    var output by mutableStateOf<Uri?>(null)
    var autoSaved by mutableStateOf(0)
        private set
    val autoComplete get() = matches?.let { it.isNotEmpty() && it.size == autoSaved } == true
    private val clipSaves = BattleClipSaveLedger<Uri>()
    private data class ReviewKey(val source: Uri, val folder: Uri, val sha256: String)
    private val reviewSaves = BattleReviewSaveLedger<ReviewKey>()
    private var task: Job? = null
    private data class Pending(val source: Uri, val bytes: ByteArray)
    private var pending: Pending? = null
    private var analyzed: Pending? = null

    fun restoredAfterProcessDeath() {
        if (!busy && review == null && message.isEmpty()) {
            message = "前回の処理を復元できません。保存先を確認し、必要なら再分析してください。"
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

    private fun run(phase: Phase, caption: String, failure: String, work: suspend () -> String) {
        if (busy) return
        this.phase = phase
        message = caption
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                message = work()
            } catch (_: CancellationException) {
                message = when (phase) {
                    Phase.WRITE -> "分析ファイルの保存を中止しました。"
                    Phase.CLIP -> "切り出しを中止しました。別保存済みの動画と元動画は残ります。"
                    else -> "分析を中止しました。"
                }
            } catch (e: BattleClipPublishUncertain) {
                message = e.message.orEmpty()
            } catch (e: BattleClipBoundaryConflict) {
                message = e.message.orEmpty()
            } catch (e: BattleReviewPublishUncertain) {
                message = e.message.orEmpty()
            } catch (e: RecordingInputError) {
                message = e.guidance
            } catch (_: SecurityException) {
                message = if (phase == Phase.WRITE) "保存先と元録画の権限を確認してください。"
                    else "録画の権限がありません。「録画を選ぶ」から開き直してください。"
            } catch (_: FileNotFoundException) {
                message = if (phase == Phase.WRITE) "保存先または元録画を開けません。選び直してください。"
                    else "録画を開けません。「録画を選ぶ」から開き直してください。"
            } catch (_: Exception) {
                message = failure
            } finally {
                task = null
                controller = null
                this@BattleRecordingSession.phase = Phase.IDLE
            }
        }
        task = job
        job.start()
    }

    private suspend fun scan(source: Uri, info: BattleClipSource) = withContext(Dispatchers.IO) {
        BattleClipScanner.scan(app, source, info.durationUs / 1000) { progress ->
            withContext(Dispatchers.Main) { message = "対戦区間を探しています… $progress%" }
        }
    }

    fun detect(source: Uri, info: BattleClipSource) =
        run(Phase.SCAN, "対戦区間を探しています…", "開始と終了を指定して分析してください。") {
            val found = scan(source, info)
            matches = found
            reconcileAutoSaved()
            if (found.isEmpty()) "対戦区間が見つかりません。開始と終了を指定してください。" else "${found.size}試合の開始と終了を自動検出しました。候補の切替・手動調整、別保存ができます。"
        }

    fun analyze(source: Uri, info: BattleClipSource, start: Long, end: Long) =
        run(Phase.ANALYZE, "録画の時刻を確認中…", "映像を分析できません。端末に保存した対応形式の録画を選んでください。") {
            val auto = matches.orEmpty().any { it.startMs * 1000 == start && it.endMs * 1000 == end }
            val pause = BattleRecordingPause()
            controller = pause
            val (result, payload) = withContext(Dispatchers.IO) {
                val result = BattleRecordingAnalyzer.analyze(app, source, info, start, end, auto, pause) { percent ->
                    withContext(Dispatchers.Main) {
                        message = if (percent >= 85) "元録画を照合中… $percent%" else "選んだ範囲を分析中… $percent%"
                    }
                }
                result to Pending(source, result.toJson().toByteArray(Charsets.UTF_8))
            }
            review = result
            analyzed = payload
            "観測候補を元の録画で確認してください。"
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
                return@run "$existing は保存済みです。厳選アプリで試合の「録画を振り返る」から開いてください。"
            }
            // The IO block can commit even if its return to Main is cancelled.
            var published: String? = null
            var unknown = false
            try {
                withContext(Dispatchers.IO) {
                    try {
                        published = BattleReviewExport.save(app.contentResolver, data.source, tree, data.bytes)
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
            "$saved を保存しました。厳選アプリで試合の「録画を振り返る」から開いてください。"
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

    fun saveClip(source: Uri, info: BattleClipSource, selected: BattleClipPlan?) =
        run(Phase.CLIP, "試合を別保存中…", "別保存を続けられません。空き容量と形式を確認してください。保存済みの動画は残ります。") {
            if (selected != null) {
                val reused = savePlan(source, info, selected)
                return@run if (reused) "この範囲は保存済みです。保存した動画を再生できます。"
                    else "Movies / GO Clips に別保存しました。"
            }
            val ranges = matches ?: scan(source, info)
            matches = ranges
            reconcileAutoSaved()
            if (ranges.isEmpty()) return@run "開始と結果を確認できませんでした。手動で切り出してください。"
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
