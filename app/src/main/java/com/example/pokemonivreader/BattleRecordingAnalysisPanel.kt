package com.example.pokemonivreader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RecordingRange(val start: Long, val end: Long)

private fun BattleRecordingReview.range() = RecordingRange(startUs, endUs)

@Composable
internal fun BattleRecordingAnalysisPanel(
    source: Uri,
    info: BattleClipSource,
    startUs: Long?,
    endUs: Long?,
    ready: Boolean,
    busy: Boolean,
    matches: List<BattleBoundaryCandidates.Candidate>?,
    onDetected: (List<BattleBoundaryCandidates.Candidate>) -> Unit,
    onWorking: (Boolean) -> Unit,
    onSelect: (Long, Long) -> Unit,
    onJump: (Long) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val selectedRange = if (startUs != null && endUs != null && startUs < endUs) RecordingRange(startUs, endUs) else null
    val currentRange by rememberUpdatedState(selectedRange)
    var review by remember { mutableStateOf<BattleRecordingReview?>(null) }
    var pendingExport by remember { mutableStateOf<BattleRecordingReview?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var messageRange by remember { mutableStateOf<RecordingRange?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var taskRange by remember { mutableStateOf<RecordingRange?>(null) }
    var controller by remember { mutableStateOf<BattleRecordingPause?>(null) }
    val pauseState = controller?.state?.collectAsState()?.value

    LaunchedEffect(selectedRange) {
        if (taskRange != null && taskRange != selectedRange) task?.cancel()
        if (review?.range() != selectedRange) review = null
        if (pendingExport?.range() != selectedRange) pendingExport = null
        if (messageRange != null && messageRange != selectedRange) {
            message = ""
            messageRange = null
        }
    }

    fun report(text: String, range: RecordingRange? = null) {
        if (range != null && range != currentRange) return
        messageRange = range
        message = text
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { output ->
        val data = pendingExport
        pendingExport = null
        if (output != null && data != null && data.range() == currentRange) {
            exporting = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        require(output != source)
                        val json = data.toJson().toByteArray(Charsets.UTF_8)
                        requireNotNull(context.contentResolver.openOutputStream(output, "wt")).use {
                            it.write(json)
                        }
                    }
                    report("分析ファイルを保存しました。厳選アプリで試合の「録画を振り返る」を開き、このJSONを選んでください。", data.range())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    report("分析ファイルを保存できませんでした。保存先や空き容量を確認してください。", data.range())
                } finally {
                    exporting = false
                }
            }
        }
    }

    fun runAnalysis(
        caption: String,
        failure: String,
        range: RecordingRange? = null,
        pause: BattleRecordingPause? = null,
        action: suspend (suspend (Int) -> Unit) -> Unit,
    ) {
        if (task != null) return
        report("$caption…", range)
        taskRange = range
        controller = pause
        onWorking(true)
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action { report("$caption… $it%", range) }
            } catch (_: CancellationException) {
                report("分析を中止しました。", range)
            } catch (_: SecurityException) {
                report("録画を読み取る権限がありません。「録画を選ぶ」から開き直してください。", range)
            } catch (_: FileNotFoundException) {
                report("録画を開けません。「録画を選ぶ」から開き直してください。", range)
            } catch (_: Exception) {
                report(failure, range)
            }
        }
        task = next
        next.invokeOnCompletion {
            scope.launch {
                if (task === next) {
                    task = null
                    taskRange = null
                    controller = null
                    onWorking(false)
                }
            }
        }
        next.start()
    }

    Button(enabled = !busy && task == null, onClick = {
        runAnalysis("対戦区間を探しています", "対戦区間を探せませんでした。開始と終了を指定して分析できます。") { report ->
            val candidates = withContext(Dispatchers.IO) {
                BattleClipScanner.scan(context, source, info.durationUs / 1000) { progress ->
                    withContext(Dispatchers.Main) { report(progress) }
                }
            }
            onDetected(candidates)
            report(if (candidates.isEmpty()) "対戦の開始と結果を確認できませんでした。開始と終了を指定して分析できます。"
                else "分析する試合を選んでください。")
        }
    }) { Text("対戦区間を見つける") }

    matches.orEmpty().forEachIndexed { index, match ->
        val from = match.startMs * 1000
        val to = match.endMs * 1000
        TextButton(enabled = ready && !busy, onClick = { onSelect(from, to) }) {
            Text("試合候補 ${index + 1}　${clipTime(from)} ～ ${clipTime(to)}")
        }
    }

    Button(enabled = ready && !busy && task == null && selectedRange != null, onClick = {
        val selection = selectedRange ?: return@Button
        val auto = matches?.any { it.startMs * 1000 == selection.start && it.endMs * 1000 == selection.end } == true
        val pause = BattleRecordingPause()
        runAnalysis("選んだ範囲を分析中", "映像または時刻を分析できませんでした。縦長の録画を選ぶか、映像をご確認ください。",
            selection, pause) { progress ->
            val analyzed = withContext(Dispatchers.IO) {
                BattleRecordingAnalyzer.analyze(context, source, info, selection.start, selection.end, auto, pause) { percent ->
                    withContext(Dispatchers.Main) { progress(percent) }
                }
            }
            if (selection == currentRange) {
                review = analyzed
                report(if (analyzed.points.any { it.reading?.ownHp != null || it.reading?.opponentHp != null }) {
                    "分析結果を確認できます。"
                } else "HP表示を読み取れませんでした。観測時刻から録画を確認できます。", selection)
            }
        }
    }) { Text("選んだ範囲を分析") }
    if (taskRange == selectedRange) {
        when (pauseState) {
            BattleRecordingPause.State.RUNNING -> TextButton(onClick = { controller?.pause() }) { Text("分析を一時停止") }
            BattleRecordingPause.State.PAUSING -> Text("一時停止しています…")
            BattleRecordingPause.State.PAUSED -> TextButton(enabled = !busy, onClick = { controller?.resume() }) { Text("分析を再開") }
            null -> Unit
        }
    }
    if (task != null) TextButton(onClick = { task?.cancel() }) { Text("分析を中止") }
    if (message.isNotBlank() && (messageRange == null || messageRange == selectedRange)) Text(message)

    review?.takeIf { it.range() == selectedRange }?.let { result ->
        Text("分析した範囲　${clipTime(result.startUs)} ～ ${clipTime(result.endUs)}")
        Text("観測 ${result.points.size}件　重要場面から元の録画位置を確認")
        result.scenes.forEach { frame ->
            val label = when (frame) {
                result.points.first() -> "最初の観測"
                result.points.last() -> "最後の観測"
                else -> "HP表示の変化"
            }
            val hp = frame.reading
            fun percent(value: Int?) = value?.let { "${it / 10.0}%" } ?: "不明"
            TextButton(enabled = ready && !busy, onClick = { onJump(frame.ptsUs) }) {
                Text("${clipTime(frame.ptsUs)}　$label\nHP 自分 ${percent(hp?.ownHp)}　相手 ${percent(hp?.opponentHp)}")
            }
        }
        Button(enabled = pendingExport == null && !exporting, onClick = {
            pendingExport = result
            save.launch("GO-battle-review.json")
        }) { Text("厳選アプリ用の分析ファイルを保存") }
    }
}
