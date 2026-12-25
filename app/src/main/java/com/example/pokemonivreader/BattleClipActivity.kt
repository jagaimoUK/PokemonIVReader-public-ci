package com.example.pokemonivreader

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.VideoView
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
    private var activePreview: VideoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ClipScreen() } }
    }

    override fun onStop() {
        activePreview?.pause()
        super.onStop()
    }

    @Composable
    private fun ClipScreen() {
        var sourceUri by rememberSaveable { mutableStateOf<String?>(null) }
        var sourceRevision by rememberSaveable { mutableStateOf(0) }
        var fromSavedList by rememberSaveable { mutableStateOf(false) }
        var info by remember { mutableStateOf<BattleClipSource?>(null) }
        var preview by remember { mutableStateOf<VideoView?>(null) }
        var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
        var ready by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        var position by rememberSaveable { mutableStateOf(0L) }
        var start by rememberSaveable { mutableStateOf<Long?>(null) }
        var end by rememberSaveable { mutableStateOf<Long?>(null) }
        var plan by remember { mutableStateOf<BattleClipPlan?>(null) }
        var output by remember { mutableStateOf<Uri?>(null) }
        var autoJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        var autoSaved by rememberSaveable { mutableStateOf(0) }
        var detectedRanges by remember { mutableStateOf<List<BattleBoundaryCandidates.Candidate>?>(null) }
        var analyzing by remember { mutableStateOf(false) }
        var showSaved by remember { mutableStateOf(false) }
        var savedClips by remember { mutableStateOf<List<SavedBattleClip>?>(null) }
        var savedError by remember { mutableStateOf(false) }
        val savedDate = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        val scope = rememberCoroutineScope()

        fun openRecording(uri: Uri, saved: Boolean = false) {
            preview?.pause()
            previewPlayer = null
            ready = false
            playing = false
            info = null
            start = null
            end = null
            plan = null
            output = null
            detectedRanges = null
            analyzing = false
            position = 0
            sourceUri = uri.toString()
            sourceRevision++
            fromSavedList = saved
            autoSaved = 0
            showSaved = false
            busy = true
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
            val uri = sourceUri?.let(Uri::parse) ?: return@LaunchedEffect
            busy = true
            message = "録画を読み込み中…"
            try {
                val inspected = withContext(Dispatchers.IO) { BattleClipExporter.inspect(applicationContext, uri) }
                info = inspected
                if (fromSavedList && start == null && end == null) {
                    start = 0
                    end = inspected.durationUs
                }
                message = ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "動画を開けませんでした。端末で再生できる録画を選んでください。"
            } finally {
                busy = false
            }
        }

        LaunchedEffect(playing, preview) {
            if (playing) {
                val view = preview ?: return@LaunchedEffect
                while (view.isPlaying) {
                    position = view.currentPosition.toLong() * 1000
                    delay(100)
                }
                playing = false
            }
        }

        fun seek(value: Long) {
            val duration = info?.durationUs ?: return
            position = value.coerceIn(0L, duration)
            preview?.pause()
            playing = false
            previewPlayer?.seekTo(position / 1000, MediaPlayer.SEEK_CLOSEST)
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
                Button(onClick = { picker.launch(arrayOf("video/*")) }, enabled = !busy) { Text("録画を選ぶ") }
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
            val current = sourceUri?.let(Uri::parse)
            val details = info
            if (current != null && details != null) {
                key(current, sourceRevision) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().aspectRatio(details.previewRatio),
                        factory = { uiContext ->
                            VideoView(uiContext).apply {
                                preview = this
                                activePreview = this
                                setOnPreparedListener { player ->
                                    previewPlayer = player
                                    player.seekTo(position / 1000, MediaPlayer.SEEK_CLOSEST)
                                    ready = true
                                }
                                setOnCompletionListener { playing = false }
                                setOnErrorListener { _, _, _ ->
                                    previewPlayer = null
                                    ready = false
                                    playing = false
                                    message = "この録画はプレビューできません。別の動画を選んでください。"
                                    true
                                }
                                setVideoURI(current)
                            }
                        },
                        onReset = null,
                        onRelease = { view ->
                            view.stopPlayback()
                            if (activePreview === view) activePreview = null
                            if (preview === view) {
                                preview = null
                                previewPlayer = null
                            }
                        },
                    )
                }
                Text(if (details.hasAudio) "元の音声・映像を再圧縮せず保存" else "元動画に音声トラックなし（無音で保存）")
                if (autoSaved == 0) {
                    Button(
                        enabled = !busy && !analyzing,
                        onClick = {
                            seek(position)
                            busy = true
                            message = "録画の開始・終了を端末内で確認中…"
                            autoJob = scope.launch {
                                try {
                                    val candidates = detectedRanges ?: withContext(Dispatchers.IO) {
                                        BattleClipScanner.scan(applicationContext, current, details.durationUs / 1000) { progress ->
                                            withContext(Dispatchers.Main) { message = "録画を解析中… $progress%" }
                                        }
                                    }
                                    detectedRanges = candidates
                                    if (candidates.isEmpty()) {
                                        message = "開始と結果の両方を確認できませんでした。下の手動切り出しは引き続き使えます。"
                                    } else {
                                        for (candidate in candidates) {
                                            message = "試合を別保存中… $autoSaved / ${candidates.size}"
                                            output = withContext(Dispatchers.IO) {
                                                val selected = BattleClipExporter.boundaries(
                                                    applicationContext, current, details,
                                                    candidate.startMs * 1000L, candidate.endMs * 1000L,
                                                )
                                                BattleClipExporter.export(applicationContext, current, details, selected)
                                            }
                                            autoSaved++
                                        }
                                        message = "${autoSaved}試合を Movies / GO Clips に別保存しました。"
                                    }
                                } catch (_: CancellationException) {
                                    message = "自動切り出しを中止しました。保存済みと元動画は残ります。"
                                } catch (_: Exception) {
                                    message = "自動切り出しを続けられませんでした（保存済み：${autoSaved}試合）。20分以内の縦長動画を選ぶか、手動で切り出してください。"
                                } finally {
                                    busy = false
                                    autoJob = null
                                }
                            }
                        },
                    ) { Text("試合を自動で見つけて別保存（試験版）") }
                }
                if (autoJob != null) {
                    Text(message)
                    TextButton(onClick = { autoJob?.cancel() }) { Text("自動切り出しを中止") }
                }
                Slider(
                    value = (position.toDouble() / details.durationUs).toFloat().coerceIn(0f, 1f),
                    onValueChange = { ratio ->
                        if (playing) {
                            preview?.pause()
                            playing = false
                        }
                        position = (ratio.toDouble() * details.durationUs).toLong()
                    },
                    onValueChangeFinished = { seek(position) },
                    enabled = ready && !busy,
                )
                Text("現在 " + clipTime(position) + " / " + clipTime(details.durationUs))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { seek(position - 1_000_000L) }, enabled = ready && !busy) { Text("−1秒") }
                    TextButton(onClick = {
                        preview?.let { view ->
                            if (playing) {
                                position = view.currentPosition.toLong() * 1000
                                view.pause()
                                playing = false
                            } else {
                                view.start()
                                playing = true
                            }
                        }
                    }, enabled = ready && !busy) { Text(if (playing) "停止" else "再生") }
                    TextButton(onClick = { seek(position + 1_000_000L) }, enabled = ready && !busy) { Text("+1秒") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        if (playing) seek((preview?.currentPosition?.toLong() ?: 0L) * 1000)
                        start = position
                        plan = null
                        output = null
                    }, enabled = ready && !busy) { Text("ここを開始") }
                    TextButton(onClick = {
                        if (playing) seek((preview?.currentPosition?.toLong() ?: 0L) * 1000)
                        end = position
                        plan = null
                        output = null
                    }, enabled = ready && !busy) { Text("ここを終了") }
                }
                val lower = start
                val upper = end
                Text("開始 " + (lower?.let(::clipTime) ?: "未指定") + "　終了 " + (upper?.let(::clipTime) ?: "未指定"))
                if (lower != null && upper != null && lower >= upper) Text("終了を開始より後に設定してください。")
                val analysisRevision = sourceRevision
                key(current, sourceRevision) {
                    BattleRecordingAnalysisPanel(
                        current, details, lower, upper, ready, busy,
                        matches = detectedRanges,
                        onDetected = { if (sourceRevision == analysisRevision) detectedRanges = it },
                        onWorking = { if (sourceRevision == analysisRevision) analyzing = it },
                        onSelect = { from, to ->
                            start = from
                            end = to
                            plan = null
                            output = null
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
                        busy = true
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
                                busy = false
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
                        TextButton(onClick = { seek(selected.startUs) }, enabled = !busy) { Text("開始を見る") }
                        TextButton(onClick = { seek(selected.endUs - 100_000L) }, enabled = !busy) { Text("終了を見る") }
                    }
                    Button(enabled = !busy && output == null, onClick = {
                        seek(position)
                        busy = true
                        message = "1試合分を書き出し中…"
                        scope.launch {
                            try {
                                output = withContext(Dispatchers.IO) {
                                    BattleClipExporter.export(applicationContext, current, details, selected)
                                }
                                message = "Movies / GO Clips に別保存しました。"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                message = "保存できませんでした。空き容量や動画形式を確認してください。元の録画は変更していません。"
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text("1試合を別保存") }
                }
            }
            if (message.isNotBlank() && autoJob == null) Text(message)
            output?.let { saved ->
                TextButton(onClick = {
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
