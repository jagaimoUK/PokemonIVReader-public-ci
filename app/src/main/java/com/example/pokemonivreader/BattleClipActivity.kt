package com.example.pokemonivreader

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.VideoView
import androidx.lifecycle.ViewModelProvider
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BattleClipActivity : ComponentActivity() {
    private val session by lazy { ViewModelProvider(this)[BattleRecordingSession::class.java] }
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        session.folder(it)
    }
    internal val preview = BattleClipPreview()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean("recording-work") == true) session.restoredAfterProcessDeath()
        setContent { MaterialTheme { ClipScreen() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("recording-work", session.busy || session.review != null)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        preview.start()
    }

    override fun onStop() {
        session.stop()
        preview.stop()
        super.onStop()
    }

    @Composable
    private fun ClipScreen() {
        var sourceUri by rememberSaveable { mutableStateOf<String?>(null) }
        var sourceRevision by rememberSaveable { mutableStateOf(0) }
        var fromSavedList by rememberSaveable { mutableStateOf(false) }
        var info by remember { mutableStateOf<BattleClipSource?>(null) }
        val ready = preview.ready
        val playing = preview.playing
        var loading by remember { mutableStateOf(false) }
        val busy = loading || session.busy
        var message by remember { mutableStateOf("") }
        var importMessage by remember { mutableStateOf("") }
        var position by rememberSaveable { mutableStateOf(0L) }
        var start by rememberSaveable { mutableStateOf<Long?>(null) }
        var end by rememberSaveable { mutableStateOf<Long?>(null) }
        var plan by remember { mutableStateOf<BattleClipPlan?>(null) }
        var showSaved by remember { mutableStateOf(false) }
        var savedClips by remember { mutableStateOf<List<SavedBattleClip>?>(null) }
        var savedError by remember { mutableStateOf(false) }
        val savedDate = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        val scope = rememberCoroutineScope()

        fun openRecording(uri: Uri, saved: Boolean = false) {
            if (session.busy || loading) return
            // File picker cancellation or an unreadable local/Drive document must
            // not discard the current recording, manual range or review.
            if (preview.playing) preview.positionUs()?.let { position = it }
            preview.pause()
            loading = true
            importMessage = "録画を読み込み中…"
            scope.launch {
                try {
                    replaceRecordingAfterInspection(
                        inspect = { withContext(Dispatchers.IO) { BattleClipExporter.inspect(applicationContext, uri) } },
                        commit = { inspected ->
                            session.reset(newSource = true)
                            preview.clear()
                            start = if (saved) 0L else null
                            end = if (saved) inspected.durationUs else null
                            plan = null
                            position = 0
                            sourceUri = uri.toString()
                            sourceRevision++
                            fromSavedList = saved
                            showSaved = false
                            info = inspected
                            message = ""
                            importMessage = ""
                            if (!saved) session.detect(uri, inspected)
                        },
                        reject = {
                            importMessage = if (info == null) "録画を開けません。「録画を選ぶ」から端末に保存した動画を選び直してください。"
                                else "新しい録画を開けません。前の録画と分析を保持しています。端末に保存した動画を選び直してください。"
                        },
                    )
                } finally {
                    loading = false
                }
            }
        }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) openRecording(uri)
        }

        LaunchedEffect(showSaved) {
            if (showSaved) {
                savedClips = null
                savedError = false
                try {
                    savedClips = withContext(Dispatchers.IO) { BattleClipExporter.savedClips(applicationContext) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    savedError = true
                }
            }
        }

        LaunchedEffect(sourceUri, sourceRevision) {
            // A freshly selected source was already inspected transactionally.
            // Re-inspect only when state was restored without its media metadata.
            if (info != null) return@LaunchedEffect
            val uri = sourceUri?.let(Uri::parse) ?: return@LaunchedEffect
            loading = true
            importMessage = "録画を読み込み中…"
            try {
                val inspected = withContext(Dispatchers.IO) { BattleClipExporter.inspect(applicationContext, uri) }
                info = inspected
                if (fromSavedList && start == null && end == null) {
                    start = 0
                    end = inspected.durationUs
                }
                importMessage = ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                importMessage = "録画を開けません。「録画を選ぶ」から端末に保存した動画を選び直してください。"
            } finally {
                loading = false
            }
        }

        // Initialize a previously unspecified range; never overwrite a manual correction.
        LaunchedEffect(sourceRevision, session.matches) {
            BattleBoundaryCandidates.initialSelection(session.matches, start, end, fromSavedList)?.let { candidate ->
                    start = candidate.startMs * 1000L
                    end = candidate.endMs * 1000L
                    plan = null
                    position = candidate.startMs * 1000L
                    if (preview.ready) preview.seek(position)
            }
        }

        LaunchedEffect(playing, preview.generation) {
            while (preview.playing) {
                preview.positionUs()?.let { position = it }
                delay(100)
            }
        }

        fun seek(value: Long) {
            val duration = info?.durationUs ?: return
            val target = value.coerceIn(0L, duration)
            if (preview.seek(target)) position = target
        }

        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("対戦録画を分析・切り出す", style = MaterialTheme.typography.headlineSmall)
            Text("録画を選び、試合の場面を分析するか、開始直前から結果画面までを別の動画に保存します。")
            if (Build.VERSION.SDK_INT < 29) {
                Text("動画の別保存はAndroid 10以降で利用できます。")
            } else {
                Button(onClick = {
                    try {
                        picker.launch(arrayOf("video/*"))
                    } catch (_: Exception) {
                        importMessage = "端末の録画選択を開けません。前の録画は変更していません。"
                    }
                }, enabled = !busy) { Text("録画を選ぶ") }
                TextButton(onClick = { showSaved = !showSaved }, enabled = !busy) {
                    Text(if (showSaved) "保存済みの試合を閉じる" else "保存済みの試合を開く")
                }
                if (showSaved) {
                    val clips = savedClips
                    when {
                        savedError -> Text("録画の一覧を開けませんでした。「録画を選ぶ」から動画を指定できます。")
                        clips == null -> Text("保存済みの試合を確認中…")
                        clips.isEmpty() -> Text("このアプリで別保存した試合はありません。")
                        else -> clips.forEach { clip ->
                            val time = savedDate.format(Date(clip.createdMs))
                            TextButton(onClick = { openRecording(clip.uri, saved = true) }, enabled = !busy) {
                                Text("$time　${clipTime(clip.durationMs * 1000)}")
                            }
                        }
                    }
                }
            }
            // The source status belongs next to the file picker, not below a
            // potentially tall preview. The rest of the approved layout stays.
            if (importMessage.isNotBlank()) Text(importMessage)
            if (session.phase == BattleRecordingSession.Phase.SCAN) {
                Text(session.message)
                TextButton(onClick = session::cancel) { Text("自動検出を中止") }
            } else if (session.matches != null) {
                Text(if (session.matches.orEmpty().isEmpty()) "開始と結果を確定できませんでした。手動指定も利用できます。"
                    else "自動検出 ${session.matches.orEmpty().size}試合。候補は下で切り替え・調整できます。")
            }
            val current = sourceUri?.let(Uri::parse)
            val details = info
            if (current != null && details != null) {
                if (preview.started) key(current, sourceRevision, preview.generation) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().aspectRatio(details.previewRatio),
                        factory = { uiContext ->
                            VideoView(uiContext).apply {
                                preview.bind(this, { position }) {
                                    message = "この録画はプレビューできません。別の動画を選んでください。"
                                }
                                setVideoURI(current)
                            }
                        },
                        onReset = null,
                        onRelease = preview::release,
                    )
                }
                Text(if (details.hasAudio) "元の音声・映像を再圧縮せず保存" else "元動画に音声トラックなし（無音で保存）")
                if (!session.autoComplete) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            seek(position)
                            session.saveClip(current, details, null)
                        },
                    ) { Text(if (session.autoSaved == 0) "試合を自動で見つけて別保存（試験版）" else "残りの試合を別保存（試験版）") }
                }
                Slider(
                    value = (position.toDouble() / details.durationUs).toFloat().coerceIn(0f, 1f),
                    onValueChange = { ratio ->
                        if (preview.playing) preview.pause()
                        position = (ratio.toDouble() * details.durationUs).toLong()
                    },
                    onValueChangeFinished = { seek(position) },
                    enabled = ready && !busy,
                )
                Text("現在 " + clipTime(position) + " / " + clipTime(details.durationUs))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { seek(position - 1_000_000L) }, enabled = ready && !busy) { Text("−1秒") }
                    TextButton(onClick = {
                        if (preview.playing) {
                            preview.positionUs()?.let { position = it }
                            preview.pause()
                        } else {
                            preview.play()
                        }
                    }, enabled = ready && !busy) { Text(if (playing) "停止" else "再生") }
                    TextButton(onClick = { seek(position + 1_000_000L) }, enabled = ready && !busy) { Text("+1秒") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        if (session.busy || loading) return@TextButton
                        if (preview.playing) preview.positionUs()?.let(::seek)
                        start = position
                        plan = null
                        session.reset()
                    }, enabled = ready && !busy) { Text("ここを開始") }
                    TextButton(onClick = {
                        if (session.busy || loading) return@TextButton
                        if (preview.playing) preview.positionUs()?.let(::seek)
                        end = position
                        plan = null
                        session.reset()
                    }, enabled = ready && !busy) { Text("ここを終了") }
                }
                val lower = start
                val upper = end
                Text("開始 " + (lower?.let(::clipTime) ?: "未指定") + "　終了 " + (upper?.let(::clipTime) ?: "未指定"))
                if (lower != null && upper != null && lower >= upper) Text("終了を開始より後に設定してください。")
                key(current, sourceRevision) {
                    BattleRecordingAnalysisPanel(
                        session, current, details, lower, upper, ready, busy,
                        onSave = { review ->
                            if (session.prepare(current, review)) {
                                try {
                                    folderPicker.launch(null)
                                } catch (_: Exception) {
                                    session.folder(null, unavailable = true)
                                }
                            }
                        },
                        onSelect = select@{ from, to ->
                            if (session.busy || loading) return@select
                            start = from
                            end = to
                            plan = null
                            session.reset()
                            seek(from)
                        },
                        onJump = ::seek,
                    )
                }
                Button(
                    enabled = ready && !busy && lower != null && upper != null && lower < upper,
                    onClick = {
                        val from = lower ?: return@Button
                        val to = upper ?: return@Button
                        seek(from)
                        loading = true
                        message = ""
                        scope.launch {
                            try {
                                plan = withContext(Dispatchers.IO) {
                                    BattleClipExporter.boundaries(applicationContext, current, details, from, to)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                plan = null
                                message = "再生可能な区間を作れませんでした。開始・終了を調整してください。"
                            } finally {
                                loading = false
                            }
                        }
                    },
                ) { Text("保存する範囲を確認") }
                plan?.let { selected ->
                    Text("書き出す範囲：" + clipTime(selected.startUs) + " ～ " + clipTime(selected.endUs))
                    if (selected.startUs != selected.requestedStartUs || selected.endUs != selected.requestedEndUs) {
                        Text("画質と音を保つため、再生できる映像の区切りまで範囲を広げます。")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { seek(selected.startUs) }, enabled = ready && !busy) { Text("開始を見る") }
                        TextButton(onClick = { seek(selected.endUs - 100_000L) }, enabled = ready && !busy) { Text("終了を見る") }
                    }
                    Button(enabled = !busy && session.output == null, onClick = {
                        seek(position)
                        session.saveClip(current, details, selected)
                    }) { Text("1試合を別保存") }
                }
            }
            if (message.isNotBlank()) Text(message)
            if (session.message.isNotBlank() && session.phase != BattleRecordingSession.Phase.SCAN) Text(session.message)
            val cancelLabel = when (session.phase) {
                BattleRecordingSession.Phase.CLIP -> "切り出しを中止"
                BattleRecordingSession.Phase.WRITE -> "保存を中止"
                BattleRecordingSession.Phase.ANALYZE -> "分析を中止"
                else -> null
            }
            if (cancelLabel != null) TextButton(onClick = session::cancel) { Text(cancelLabel) }
            session.output?.let { saved ->
                TextButton(enabled = !busy, onClick = {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(saved, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (_: android.content.ActivityNotFoundException) {
                        message = "動画プレーヤーがありません。ギャラリーのMovies / GO Clipsから開けます。"
                    }
                }) { Text("保存した動画を再生") }
            }
            TextButton(onClick = { finish() }) { Text("戻る") }
        }
    }
}

internal fun clipTime(us: Long): String {
    val ms = us.coerceAtLeast(0L) / 1000
    return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60_000, (ms / 1000) % 60, ms % 1000)
}
