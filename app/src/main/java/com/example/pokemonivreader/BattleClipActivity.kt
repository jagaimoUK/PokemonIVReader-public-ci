package com.example.pokemonivreader

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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

private data class PendingOutputNaming(
    val source:String,val targets:List<BattleOutputNamingDraft.Target>,
    val execute:(Map<String,BattleOutputNameCandidate.Result.Ready>)->Unit,
)
class BattleClipActivity : ComponentActivity() {
    private val session by lazy { BattleRecordingSessionOwner.get(application) }
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        session.folder(it)
    }
    internal val preview = BattleClipPreview()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean("recording-work") == true) session.restoredAfterProcessDeath()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Color(0xFF3E5140), onPrimary = Color(0xFFFFFDF3),
                surface = Color(0xFFDBD9C8), onSurface = Color(0xFF303C30),
                background = Color(0xFF777E6C), onBackground = Color(0xFFEBE7D6),
                secondary = Color(0xFFC9CEBB), onSecondary = Color(0xFF303C30),
            )) { ClipScreen() }
        }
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
        preview.stop()
        super.onStop()
    }

    override fun onDestroy() {
        if(isFinishing)session.activityFinished()
        super.onDestroy()
    }

    @Composable
    private fun ClipScreen() {
        var sourceUri by rememberSaveable { mutableStateOf(session.selectedSource?.uri?.toString()) }
        var sourceRevision by rememberSaveable { mutableStateOf(0) }
        var sourceDisplayName by remember { mutableStateOf<String?>(null) }
        var sourceTimeEvidence by remember { mutableStateOf<List<BattleOutputNameCandidate.TimeEvidence>>(emptyList()) }
        var pendingNaming by remember { mutableStateOf<PendingOutputNaming?>(null) }
        var fromSavedList by rememberSaveable { mutableStateOf(session.selectedSource?.saved ?: false) }
        var info by remember { mutableStateOf(session.selectedSource?.info) }
        val ready = preview.ready
        val playing = preview.playing
        var loading by remember { mutableStateOf(false) }
        val busy = loading || session.busy
        var message by remember { mutableStateOf("") }
        var importMessage by remember { mutableStateOf("") }
        var position by rememberSaveable { mutableStateOf(0L) }
        var start by rememberSaveable { mutableStateOf(session.backgroundRange?.first) }
        var end by rememberSaveable { mutableStateOf(session.backgroundRange?.second) }
        var partialKind by rememberSaveable { mutableStateOf(session.backgroundPartial) }
        var plan by remember { mutableStateOf<BattleClipPlan?>(null) }
        var showSaved by remember { mutableStateOf(false) }
        var showSaveSelection by remember { mutableStateOf(false) }
        var expandedPreview by rememberSaveable { mutableStateOf(false) }
        var editRange by rememberSaveable { mutableStateOf(false) }
        val scrollState = rememberScrollState()
        var collapsedScroll by rememberSaveable { mutableStateOf(0) }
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
                val token = BattleLocalDiagnosticLog.start(applicationContext, BattleLocalDiagnosticLog.Stage.IMPORT)
                var terminal = BattleLocalDiagnosticLog.Result.FAILURE
                var reason = BattleLocalDiagnosticLog.Reason.INVALID_SOURCE
                var importedDuration: Long? = null
                try {
                    replaceRecordingAfterInspection(
                        inspect = {
                            try { withContext(Dispatchers.IO) { BattleClipExporter.inspect(applicationContext, uri) } }
                            catch (e: SecurityException) { reason = BattleLocalDiagnosticLog.Reason.PERMISSION_DENIED; throw e }
                            catch (e: java.io.FileNotFoundException) { reason = BattleLocalDiagnosticLog.Reason.SOURCE_UNAVAILABLE; throw e }
                        },
                        commit = { inspected ->
                            session.reset(newSource = true)
                            preview.clear()
                            start = if (saved) 0L else null
                            end = if (saved) inspected.durationUs else null
                            partialKind = null
                            plan = null
                            position = 0
                            sourceUri = uri.toString()
                            sourceDisplayName = null
                            sourceTimeEvidence=emptyList();pendingNaming=null
                            sourceRevision++
                            fromSavedList = saved
                            showSaved = false
                            info = inspected
                            session.selectSource(uri,inspected,saved)
                            importedDuration = inspected.durationUs / 1000L
                            terminal = BattleLocalDiagnosticLog.Result.SUCCESS
                            reason = BattleLocalDiagnosticLog.Reason.NONE
                            editRange = false
                            expandedPreview = false
                            showSaveSelection = false
                            message = ""
                            importMessage = ""
                            if (!saved && session.recovery==null && !session.recoveryUnreadable) session.detect(uri, inspected)
                        },
                        reject = {
                            importMessage = if (info == null) "録画を開けません。「録画を選ぶ」から端末に保存した動画を選び直してください。"
                                else "新しい録画を開けません。前の録画と分析を保持しています。端末に保存した動画を選び直してください。"
                        },
                    )
                } catch (e: CancellationException) {
                    terminal = BattleLocalDiagnosticLog.Result.CANCELED
                    reason = BattleLocalDiagnosticLog.Reason.USER_CANCELLED
                    throw e
                } finally {
                    BattleLocalDiagnosticLog.finish(applicationContext, token, terminal, reason, durationMs = importedDuration)
                    loading = false
                }
            }
        }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) openRecording(uri)
            else BattleLocalDiagnosticLog.event(applicationContext, BattleLocalDiagnosticLog.Stage.IMPORT,
                BattleLocalDiagnosticLog.Result.CANCELED, BattleLocalDiagnosticLog.Reason.USER_CANCELLED)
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
                if(!session.backgroundActive)session.selectSource(uri,inspected,fromSavedList)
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

        LaunchedEffect(sourceUri,sourceRevision) {
            val uri=sourceUri?.let(Uri::parse) ?: return@LaunchedEffect
            val result=withContext(Dispatchers.IO) {
                val name=try {
                    contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cursor ->
                        if(cursor.moveToFirst())cursor.getString(0)?.substringAfterLast('/')?.substringAfterLast('\\')?.filterNot(Char::isISOControl)?.take(160) else null
                    }
                } catch(_:Exception){null}
                val evidence=buildList {
                    name?.let(BattleOutputNameCandidate::suggestScreenFilename)?.let(::add)
                    if(uri.authority==MediaStore.AUTHORITY)runCatching{
                        contentResolver.query(uri,arrayOf(MediaStore.Video.Media.DATE_TAKEN,MediaStore.Video.Media.DATE_ADDED),null,null,null)?.use{c->
                            if(c.moveToFirst()){
                                if(!c.isNull(0))BattleOutputNameCandidate.mediaStoreDateTaken(c.getLong(0))?.let(::add)
                                if(!c.isNull(1))BattleOutputNameCandidate.mediaStoreDateAdded(c.getLong(1))?.let(::add)
                            }
                        }
                    }
                }
                name to evidence
            }
            sourceDisplayName=result.first;sourceTimeEvidence=result.second
        }

        // Initialize a previously unspecified range; never overwrite a manual correction.
        LaunchedEffect(sourceRevision, session.matches, session.reviewMatches, session.scanComplete) {
            BattleBoundaryCandidates.initialSelection(session.matches, start, end, fromSavedList)?.let { candidate ->
                    start = candidate.startMs * 1000L
                    end = candidate.endMs * 1000L
                    partialKind = null
                    plan = null
                    position = candidate.startMs * 1000L
                    if (preview.ready) preview.seek(position)
            }
            BattleBoundaryCandidates.initialPartial(session.reviewMatches, session.matches, start, end, fromSavedList, session.scanComplete)?.let { candidate ->
                start = candidate.startMs * 1000L;end = candidate.endMs * 1000L
                partialKind = BattlePartialReviewEnvelope.kindFor(candidate).name
                plan = null;position = candidate.startMs * 1000L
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

        fun askNaming(targets:List<BattleOutputNamingDraft.Target>,execute:(Map<String,BattleOutputNameCandidate.Result.Ready>)->Unit) {
            val source=sourceUri?:return
            if(!busy&&targets.isNotEmpty())pendingNaming=PendingOutputNaming(source,targets,execute)
        }
        fun acceptNaming(names:Map<String,BattleOutputNameCandidate.Result.Ready>) {
            val p=pendingNaming?:return
            pendingNaming=null
            // The preview belongs to this exact current selection/source only.
            if (sourceUri != p.source || session.selectedSource?.uri?.toString() != p.source || session.busy) {
                message = "録画または選択が変わりました。保存名を確認し直してください。"
                return
            }
            p.execute(names)
        }
        @Composable fun ShowNamingIfRequested() {
            pendingNaming?.let { p ->
                BattleOutputNamingDialog(session.namingDraft,p.targets,sourceTimeEvidence,
                    onDraft=session::updateNamingDraft,onCancel={pendingNaming=null},onConfirm=::acceptNaming)
            }
        }

        if (showSaveSelection && sourceUri != null && info != null) {
            val selectedSource=Uri.parse(sourceUri!!)
            val selectedInfo=info!!
            BackHandler { if (session.busy) session.cancel() else showSaveSelection=false }
            BattleSaveSelectionScreen(session, onBack={showSaveSelection=false},
                onSave={
                    askNaming(session.selectedNamingTargets()){names->seek(position);session.saveSelected(selectedSource,selectedInfo,names)}
                })
            ShowNamingIfRequested()
            return
        }

        val gradientHeight = with(LocalDensity.current) { 400.dp.toPx() }
        val gradient = Brush.verticalGradient(
            0f to Color(0xFF394538), .2f to Color(0xFF434F3F), .4f to Color(0xFF4E5A48),
            .6f to Color(0xFF5B6654), .8f to Color(0xFF697260), 1f to Color(0xFF777E6C), endY = gradientHeight,
        )
        Column(
            Modifier.fillMaxSize().background(gradient).windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(scrollState).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("対戦録画", color = Color(0xFFEBE7D6), fontSize = 24.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
                RecordingAction("戻る", !busy || session.backgroundActive, onClick = { finish() })
            }
            RecordingCard {
                Text("録画を分析・切り出す", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("元の録画は変更しません。", fontSize = 12.sp)
                if (Build.VERSION.SDK_INT < 29) Text("動画の別保存はAndroid 10以降で利用できます。")
                else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RecordingAction(if (info == null) "録画を選ぶ" else "録画を選び直す", !busy,
                            modifier = Modifier.weight(1f), primary = info == null, onClick = {
                            try { picker.launch(arrayOf("video/*")) }
                            catch (_: Exception) {
                                importMessage = "録画選択を開けません。前の録画は変更していません。"
                                BattleLocalDiagnosticLog.event(applicationContext, BattleLocalDiagnosticLog.Stage.IMPORT,
                                    BattleLocalDiagnosticLog.Result.FAILURE, BattleLocalDiagnosticLog.Reason.SOURCE_UNAVAILABLE)
                            }
                        })
                        RecordingAction(if (showSaved) "一覧を閉じる" else "保存済み", !busy,
                            modifier = Modifier.weight(1f), onClick = { showSaved = !showSaved })
                    }
                    if (showSaved) {
                        val clips = savedClips
                        when {
                            savedError -> Text("録画の一覧を開けませんでした。")
                            clips == null -> Text("保存済みの試合を確認中…")
                            clips.isEmpty() -> Text("別保存した試合はありません。")
                            else -> clips.forEach { clip ->
                                TextButton(onClick = { openRecording(clip.uri, saved = true) }, enabled = !busy) {
                                    Column {
                                        Text("${ savedDate.format(Date(clip.createdMs)) }　${ clipTime(clip.durationMs * 1000) }")
                                        clip.displayName?.let { name->Text(name,fontSize=12.sp) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (session.backgroundActive) Text("アプリを閉じても処理を続けます。通知が許可されていれば進捗を確認できます。", fontSize=12.sp)
                if(session.recoveryUnreadable){
                    Text("前回の再開情報を検証できません。元録画・保存済みファイルは変更していません。",fontSize=12.sp)
                    TextButton(onClick=session::discardRecovery,enabled=!busy){Text("再開情報を破棄")}
                }
                session.recovery?.let { previous ->
                    Text(if(previous.mode=="SCAN") "前回の対戦区間探しを再開できます。同じ元録画を選んでください。" else if(previous.state=="complete") "前回の分析結果を復元できます。同じ元録画を選んでください。" else "前回の分析は中断されました。同じ元録画と分析区間からやり直せます。",fontSize=12.sp)
                    val chosen=sourceUri?.let(Uri::parse);val meta=info
                    RecordingAction("前回の処理を再開", !busy&&chosen!=null&&meta!=null, onClick={if(chosen!=null&&meta!=null){start=previous.fromUs;end=previous.toUs;partialKind=previous.partial;session.resumeRecovery(chosen,meta)}})
                    TextButton(onClick=session::discardRecovery,enabled=!busy){Text("再開情報を破棄")}
                }
                if (importMessage.isNotBlank()) Text(importMessage)
            }
            RecordingCard { BattleLocalDiagnosticLogPanel() }
            val current = sourceUri?.let(Uri::parse)
            val details = info
            if (current != null && details != null) {
                RecordingCard {
                    Text("対戦区間", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(sourceDisplayName ?: "動画名不明", fontSize = 12.sp)
                    if (session.checkpointWarning.isNotBlank()) Text(session.checkpointWarning, color = Color(0xFF803E29), fontSize = 12.sp)
                    if (session.phase == BattleRecordingSession.Phase.SCAN) {
                        Text(session.message)
                        Text("走査済み " + clipTime(session.scannedUntilMs*1000L) + " / " + clipTime(details.durationUs) +
                            "　未走査 " + clipTime((details.durationUs-session.scannedUntilMs*1000L).coerceAtLeast(0L)) + "　残り " + (session.remainingSeconds?.let{"約${it}秒（推定）"} ?: "計算中"), fontSize=12.sp)
                        RecordingAction("検出を中止", true, onClick = session::cancel)
                    } else {
                        Text("走査済み " + clipTime(session.scannedUntilMs * 1000L) + " / " + clipTime(details.durationUs))
                        Text("自動確定 ${ session.matches.orEmpty().size }試合・要確認 ${ session.reviewMatches.size }件")
                        if (!session.scanComplete) RecordingAction(if (session.scannedUntilMs > 0L) "次の範囲を探す" else "対戦区間を探す",
                            !busy, primary = session.matches.orEmpty().isEmpty(), onClick = { session.detect(current, details) })
                        if (session.scanComplete && session.matches.orEmpty().isEmpty() && session.reviewMatches.isEmpty()) {
                            Text("開始と結果を確定できませんでした。下で手動指定できます。")
                        }
                    }
                    if (session.scanComplete && session.matches.orEmpty().isNotEmpty())
                        Text("重複照合：開始時刻一致の要確認候補 ${session.replayClockReviewCount}件。映像の一致は未確認のため自動除外しません。", fontSize=12.sp)
                    BattleRecordingCandidateList(session, ready, busy) { from, to, partial ->
                        if (!session.busy && !loading) {
                            start = from;end = to;partialKind = partial?.name;plan = null;editRange = false
                            session.reset();seek(from)
                        }
                    }
                    if (session.restoredExportUnknown) {
                        Text("以前の別保存結果を照合できません。一括保存は保留します。保存済み一覧を確認してください。", fontSize = 12.sp)
                        if (!session.permitReviewedIndividual)
                            RecordingAction("保存済みを確認した（個別保存のみ）", !busy, onClick = session::acknowledgePriorSaves)
                    }
                    if (session.scanComplete && session.selectionRows().any{it.eligible}) {
                        RecordingAction("保存する対戦", !busy,
                            onClick = { preview.pause();showSaveSelection=true })
                    }
                }
                RecordingCard {
                    Text("選択中の録画", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(if (details.hasAudio) "音声・映像を再圧縮せず保存" else "音声なし・無音で保存", fontSize = 12.sp)
                    @Composable
                    fun CompactVideo(modifier: Modifier) {
                        if (preview.started) key(current, sourceRevision, preview.generation) {
                            AndroidView(
                                modifier = modifier.aspectRatio(details.previewRatio),
                                factory = { uiContext ->
                                    VideoView(uiContext).apply {
                                        preview.bind(this, { position }) {
                                            message = "この録画はプレビューできません。別の動画を選んでください。"
                                            BattleLocalDiagnosticLog.event(applicationContext, BattleLocalDiagnosticLog.Stage.SCREEN,
                                                BattleLocalDiagnosticLog.Result.FAILURE, BattleLocalDiagnosticLog.Reason.DECODER_ERROR,
                                                durationMs = details.durationUs / 1000)
                                        }
                                        setVideoURI(current)
                                    }
                                },
                                onReset = null, onRelease = preview::release,
                            )
                        }
                    }
                    @Composable
                    fun PlaybackControls(modifier: Modifier) {
                        Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("現在 " + clipTime(position) + " / " + clipTime(details.durationUs), fontSize = 13.sp)
                            Slider(value = (position.toDouble() / details.durationUs).toFloat().coerceIn(0f, 1f),
                                onValueChange = { ratio ->
                                    if (preview.playing) preview.pause()
                                    position = (ratio.toDouble() * details.durationUs).toLong()
                                }, onValueChangeFinished = { seek(position) }, enabled = ready && !busy)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                RecordingAction("−1秒", ready && !busy, Modifier.weight(1f), onClick = { seek(position - 1_000_000L) })
                                RecordingAction(if (playing) "停止" else "再生", ready && !busy, Modifier.weight(1f), onClick = {
                                    if (preview.playing) { preview.positionUs()?.let { position = it };preview.pause() } else preview.play()
                                })
                                RecordingAction("+1秒", ready && !busy, Modifier.weight(1f), onClick = { seek(position + 1_000_000L) })
                            }
                            RecordingAction(if (expandedPreview) "縮小" else "拡大して確認", !busy, onClick = {
                                preview.positionUs()?.let { position = it };preview.pause()
                                if (!expandedPreview) collapsedScroll = scrollState.value
                                expandedPreview = !expandedPreview
                                if (!expandedPreview) scope.launch { delay(50);scrollState.scrollTo(collapsedScroll) }
                            })
                        }
                    }
                    if (expandedPreview) {
                        CompactVideo(Modifier.fillMaxWidth());PlaybackControls(Modifier.fillMaxWidth())
                    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CompactVideo(Modifier.weight(1f));PlaybackControls(Modifier.weight(1.85f))
                    }
                    val lower = start
                    val upper = end
                    Text("開始 " + (lower?.let(::clipTime) ?: "未指定") + "　終了 " + (upper?.let(::clipTime) ?: "未指定"))
                    if (lower != null && upper != null && lower >= upper) Text("終了を開始より後に設定してください。", color = Color(0xFF803E29))
                    RecordingAction(if (editRange) "範囲調整を閉じる" else "範囲を調整", ready && !busy, onClick = { editRange = !editRange })
                    if (editRange) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RecordingAction("ここを開始", ready && !busy, Modifier.weight(1f), onClick = {
                            if (!session.busy && !loading) {
                                if (preview.playing) preview.positionUs()?.let(::seek)
                                start = position; if (partialKind != null) partialKind = BattlePartialReviewEnvelope.EndKind.REVIEWED_RANGE.name;plan = null;session.reset()
                            }
                        })
                        RecordingAction("ここを終了", ready && !busy, Modifier.weight(1f), onClick = {
                            if (!session.busy && !loading) {
                                if (preview.playing) preview.positionUs()?.let(::seek)
                                end = position; if (partialKind != null) partialKind = BattlePartialReviewEnvelope.EndKind.REVIEWED_RANGE.name;plan = null;session.reset()
                            }
                        })
                    }
                key(current, sourceRevision) {
                    BattleRecordingAnalysisPanel(session, current, details, lower, upper, ready, busy,
                        partialKind = partialKind?.let { BattlePartialReviewEnvelope.EndKind.valueOf(it) },
                        onSave = { review ->
                            val partial=session.reviewIsPartial(review)
                            val kind=if(partial)BattleOutputNameCandidate.OutputKind.PARTIAL_REVIEW else BattleOutputNameCandidate.OutputKind.REVIEW
                            val target=session.manualNamingTarget(review.startUs,review.endUs,kind,partial)
                            askNaming(listOf(target)){names->
                                val name=names[target.id]
                                if(name!=null&&session.prepare(current,review,name)){
                                    try { folderPicker.launch(null) }
                                    catch (_: Exception) { session.folder(null, unavailable = true) }
                                }
                            }
                        }, onSelect = { _, _ -> }, onJump = ::seek,
                    )
                }
                RecordingAction("動画を別保存する範囲を確認",
                    enabled = ready && !busy && lower != null && upper != null && lower < upper,
                    onClick = {
                        val from = lower ?: return@RecordingAction
                        val to = upper ?: return@RecordingAction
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
                                BattleLocalDiagnosticLog.event(applicationContext, BattleLocalDiagnosticLog.Stage.CLIP_SAVE,
                                    BattleLocalDiagnosticLog.Result.FAILURE, BattleLocalDiagnosticLog.Reason.WINDOW_REJECTED,
                                    durationMs = details.durationUs / 1000L)
                            } finally {
                                loading = false
                            }
                        }
                    },
                )
                plan?.let { selected ->
                    Text("書き出す範囲：" + clipTime(selected.startUs) + " ～ " + clipTime(selected.endUs))
                    if (selected.startUs != selected.requestedStartUs || selected.endUs != selected.requestedEndUs) {
                        Text("画質と音を保つため、再生できる映像の区切りまで範囲を広げます。")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { seek(selected.startUs) }, enabled = ready && !busy) { Text("開始を見る") }
                        TextButton(onClick = { seek(selected.endUs - 100_000L) }, enabled = ready && !busy) { Text("終了を見る") }
                    }
                    RecordingAction("この試合を動画で別保存", !busy && session.output == null && (!session.restoredExportUnknown || session.permitReviewedIndividual), primary = true, onClick = {
                        val target=session.manualNamingTarget(selected.requestedStartUs,selected.requestedEndUs,
                            BattleOutputNameCandidate.OutputKind.VIDEO,partialKind!=null,session.isPlanAlreadySaved(selected))
                        askNaming(listOf(target)){names->
                            seek(position)
                            session.saveClip(current,details,selected,names[target.id])
                        }
                    })
                }
                }
            }
            if (message.isNotBlank()) RecordingCard { Text(message, color = Color(0xFF803E29)) }
            if (session.message.isNotBlank() && session.phase != BattleRecordingSession.Phase.SCAN) RecordingCard { Text(session.message) }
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
        }
        ShowNamingIfRequested()
    }
}

internal fun clipTime(us: Long): String {
    val ms = us.coerceAtLeast(0L) / 1000
    return String.format(Locale.ROOT, "%d:%02d.%03d", ms / 60_000, (ms / 1000) % 60, ms % 1000)
}

@Composable
internal fun RecordingCard(content: @Composable () -> Unit) {
    Surface(color = Color(0xFFDBD9C8), contentColor = Color(0xFF303C30),
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(5.dp), border = BorderStroke(1.dp, Color(0xFFB3B7A0))) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
internal fun RecordingAction(label: String, enabled: Boolean, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(4.dp), border = BorderStroke(1.dp, Color(0xFFA8B098)),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Color(0xFF3E5140) else Color(0xFFC9CEBB),
            contentColor = if (primary) Color(0xFFFFFDF3) else Color(0xFF303C30),
            disabledContainerColor = Color(0xFFEBE8DA), disabledContentColor = Color(0xFF50584B),
        ), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) { Text(label, fontSize = 13.sp) }
}
