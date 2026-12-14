package com.example.pokemonivreader

import android.content.Intent
import android.media.projection.MediaProjectionManager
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
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BattleClipActivity : ComponentActivity() {
    private var activePreview: VideoView? = null
    private var recordingRevision by mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        BattleRecordingService.pruneExpired(applicationContext)
        recordingRevision++
    }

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
        var info by remember { mutableStateOf<BattleClipSource?>(null) }
        var preview by remember { mutableStateOf<VideoView?>(null) }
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
        val scope = rememberCoroutineScope()

        fun chooseSource(uri: Uri) {
                preview?.pause()
                ready = false
                playing = false
                info = null
                start = null
                end = null
                plan = null
                output = null
                position = 0
                sourceUri = uri.toString()
                sourceRevision++
                autoSaved = 0
                busy = true
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) chooseSource(uri)
        }
        var capturePlayback by rememberSaveable { mutableStateOf(false) }
        var requestProjection by remember { mutableStateOf(false) }
        val screenConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null &&
                !ScreenCaptureService.isSessionActive && !BattleRecordingService.active && Build.VERSION.SDK_INT >= 35
            ) {
                try {
                    startForegroundService(Intent(this, BattleRecordingService::class.java).apply {
                        action = BattleRecordingService.ACTION_BEGIN
                        putExtra(BattleRecordingService.RESULT_CODE, result.resultCode)
                        putExtra(BattleRecordingService.CONSENT, result.data)
                        putExtra(BattleRecordingService.REQUEST_PLAYBACK, capturePlayback)
                    })
                    message = if (capturePlayback) "録画は停止通知で終了できます。GOの内部音声のみ取得します。"
                        else "録画は停止通知から終了できます。映像のみ記録します。"
                } catch (_: Exception) {
                    message = "対戦録画を開始できませんでした。端末の録画機能から作成した動画を選べます。"
                }
            }
        }

        val playbackPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) requestProjection = true
            else message = "内部音声の許可がないため録画を開始しませんでした。"
        }
        LaunchedEffect(requestProjection) {
            if (requestProjection) {
                requestProjection = false
                val manager = requireNotNull(getSystemService(MediaProjectionManager::class.java))
                screenConsent.launch(manager.createScreenCaptureIntent())
                message = "画面共有ではPokémon GOのアプリだけを選んでください。"
            }
        }

        LaunchedEffect(sourceUri, sourceRevision) {
            val uri = sourceUri?.let(Uri::parse) ?: return@LaunchedEffect
            busy = true
            message = "録画を読み込み中…"
            try {
                info = withContext(Dispatchers.IO) { BattleClipExporter.inspect(applicationContext, uri) }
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
            preview?.seekTo((position / 1000).toInt())
        }

        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("対戦録画を切り出す", style = MaterialTheme.typography.headlineSmall)
            Text("録画の開始直前から結果画面までを選び、1試合を別ファイルに保存します。元の録画は変更しません。")
            if (Build.VERSION.SDK_INT < 29) {
                Text("動画の別保存はAndroid 10以降で利用できます。")
            } else {
                Button(onClick = { picker.launch(arrayOf("video/*")) }, enabled = !busy) { Text("録画を選ぶ") }
            }
            if (Build.VERSION.SDK_INT >= 35) {
                val pending = remember(recordingRevision, sourceRevision) { BattleRecordingService.previous(applicationContext) }
                if (pending != null && !BattleRecordingService.active) {
                    TextButton(enabled = !busy, onClick = { chooseSource(pending) }) { Text("直近の一時録画を手動で開く") }
                    TextButton(enabled = !busy && sourceUri != pending.toString(), onClick = {
                        BattleRecordingService.discardPreview(applicationContext)
                        recordingRevision++
                    }) { Text("前回の一時録画を削除") }
                } else {
                    Text("アプリ内録画の試験版。内部音声を選ぶ場合はGOだけを対象にし、マイクは使用しません。")
                    fun beginRecording(withPlayback: Boolean) {
                        if (ScreenCaptureService.isSessionActive || BattleRecordingService.active) {
                            message = "IV読み取りの画面共有または前の録画が終了してから開始してください。"
                        } else if (androidx.core.content.ContextCompat.checkSelfPermission(
                                applicationContext, android.Manifest.permission.POST_NOTIFICATIONS,
                            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) {
                            message = "停止ボタンを表示するため、Android設定で読み取りアプリの通知を有効にしてください。"
                        } else {
                            capturePlayback = withPlayback
                            val check = androidx.core.content.ContextCompat.checkSelfPermission(
                                applicationContext, android.Manifest.permission.RECORD_AUDIO,
                            )
                            if (withPlayback && check != android.content.pm.PackageManager.PERMISSION_GRANTED)
                                playbackPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                            else requestProjection = true
                        }
                    }
                    Button(enabled = !busy, onClick = { beginRecording(true) }) { Text("対戦を録画（GOの内部音声あり）") }
                    TextButton(enabled = !busy, onClick = { beginRecording(false) }) { Text("対戦を録画（映像のみ）") }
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
                                setOnPreparedListener {
                                    seekTo((position / 1000).toInt())
                                    ready = true
                                }
                                setOnCompletionListener { playing = false }
                                setOnErrorListener { _, _, _ ->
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
                            if (preview === view) preview = null
                        },
                    )
                }
                Text(if (details.hasAudio) "元の音声・映像を再圧縮せず保存" else "元動画に音声トラックなし（無音で保存）")
                if (autoSaved == 0) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            seek(position)
                            busy = true
                            message = "録画の開始・終了を端末内で確認中…"
                            autoJob = scope.launch {
                                try {
                                    val candidates = withContext(Dispatchers.IO) {
                                        BattleClipScanner.scan(applicationContext, current, details.durationUs / 1000) { progress ->
                                            withContext(Dispatchers.Main) { message = "録画を解析中… $progress%" }
                                        }
                                    }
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

private fun clipTime(us: Long): String {
    val ms = us.coerceAtLeast(0L) / 1000
    return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60_000, (ms / 1000) % 60, ms % 1000)
}
