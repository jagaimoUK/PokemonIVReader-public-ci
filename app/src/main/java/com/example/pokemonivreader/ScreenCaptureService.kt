package com.example.pokemonivreader

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.WindowManager
import android.view.Gravity
import android.view.MotionEvent
import android.provider.Settings
import android.view.View
import android.widget.PopupMenu
import android.widget.TextView
import com.example.pokemonivreader.catchassist.CatchLiveThrow
import com.example.pokemonivreader.catchassist.CatchLocalStore
import com.example.pokemonivreader.catchassist.CatchPointerCrosshair
import com.example.pokemonivreader.catchassist.CatchThrowExample
import com.example.pokemonivreader.catchassist.CatchThrowRange
import com.example.pokemonivreader.overlayqueue.GoButtonLearningMenu
import com.example.pokemonivreader.overlayqueue.GoButtonTemplateStore
import com.example.pokemonivreader.overlayqueue.GoTextInputAccessibilityService
import com.example.pokemonivreader.overlayqueue.ReaderOverlayVisibility
import com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.abs

/**
 * Phase 3D: one-tap fast scan with a persistent floating button.
 * The overlay stays visible, but scanning is blocked if it overlaps the panel.
 * The notification's legacy capture action still saves a PNG for manual review;
 * floating-button scanning keeps no screenshot, only the IV result.
 */
class ScreenCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.example.pokemonivreader.START_CAPTURE"
        const val ACTION_SHOW_OVERLAY = "com.example.pokemonivreader.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.example.pokemonivreader.HIDE_OVERLAY"
        @Volatile var isSessionActive = false
            private set
        const val ACTION_CAPTURE = "com.example.pokemonivreader.CAPTURE_ONE"
        const val ACTION_STOP = "com.example.pokemonivreader.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        const val CAPTURE_DIR = "direct_captures"
        const val MAX_CAPTURES = 20
        private const val NOTIFICATION_ID = 1815
        private const val CHANNEL_ID = "iv_screen_capture"
    }

    private val main = Handler(Looper.getMainLooper())
    private val capturePending = AtomicBoolean(false)
    private class ThrowRecording(
        val window: () -> Rect?,
        val bounds: Rect,
        val tracker: CatchLiveThrow,
        val startsAt: Long,
    ) {
        // Written only on the capture thread.
        var completed = false
    }
    @Volatile private var throwRecording: ThrowRecording? = null
    private var recordedThrow: CatchThrowExample? = null
    private var throwDialog: AlertDialog? = null

    private data class SharedTeachingFrame(
        val bounds: Rect, val after: Long, val result: (Bitmap?) -> Unit,
    )
    private val teachingFrame = AtomicReference<SharedTeachingFrame?>()
    private val shadowBurst = ShadowBurst()
    private val cpFrames = CpFrameBuffer()
    private var reviewGeneration = 0L
    private val appraisalReview by lazy { AppraisalReviewOverlay(this) {
        reviewGeneration++
        captureGate.clear(); cpFrames.clear(); previousScene = null
    } }
    private val captureGate = CaptureGate()
    private val pipeline = ScanPipeline(4)
    private data class AutoCapture(
        val recordId: String,
        val cpOverride: Int? = null,
        val frame: ReaderAutoScan.Frame? = null,
        val done: (OverlayIvProcessor.Outcome) -> Unit,
        val boxStatus: ShadowRecognizer.BoxEvidence? = null,
        val boxReverseCapture: Boolean = false,
    )
    private val automaticCaptures = java.util.concurrent.ConcurrentHashMap<Long, AutoCapture>()
    @Volatile private var autoReading = false
    @Volatile private var automaticFrame: ReaderAutoScan.Frame? = null
    private var autoScan: ReaderAutoScan? = null
    @Volatile private var boxReverseScan: BoxReverseAutoScan? = null
    private data class BoxPageRequest(
        val grid: DoubleArray,
        val allowRecovery: Boolean,
        val minFrameAt: Long = 0L,
        val callback: (BoxReverseAutoScan.BoxPageResult) -> Unit,
    )
    private val boxPageRequest = java.util.concurrent.atomic.AtomicReference<BoxPageRequest?>()
    private val boxBitmapLock = Any()
    private var lastBoxScreenBitmap: Bitmap? = null
    private var lastBoxBitmapFrame: ReaderAutoScan.Frame? = null
    @Volatile private var activeBoxGrid: DoubleArray? = null
    @Volatile private var lastBoxScreenCapturedAt = 0L
    @Volatile private var boxOverlayHiddenAt = 0L
    @Volatile private var boxCaptureSettleUntil = 0L

    private fun invalidateBoxCaptureWindow(settleMs: Long = 110L) {
        val now = SystemClock.elapsedRealtime()
        boxOverlayHiddenAt = maxOf(boxOverlayHiddenAt, now)
        boxCaptureSettleUntil = maxOf(boxCaptureSettleUntil, now + settleMs)
        synchronized(boxBitmapLock) {
            lastBoxScreenBitmap?.recycle()
            lastBoxScreenBitmap = null
            lastBoxBitmapFrame = null
            lastBoxScreenCapturedAt = 0L
        }
    }
    private val suggestedSpeciesInSession = mutableSetOf<String>()
    private var boxSuggestionDialog: AlertDialog? = null
    private val readerDiagnostics by lazy { ReaderDiagnostics(this) }
    private var readerControl: com.example.pokemonivreader.overlayqueue.GoTextInputAccessibilityService.ReaderControl? = null
    private fun finishAutomaticCapture(id: Long, outcome: OverlayIvProcessor.Outcome) {
        main.post { automaticCaptures.remove(id)?.done?.invoke(outcome) }
    }
    @Volatile private var activeCaptureId = 0L
    @Volatile private var expectedScene: CaptureGate.Signature? = null
    @Volatile private var overlayVisible = false
    private var lastObservedAt = 0L
    @Volatile private var previousScene: CaptureGate.Signature? = null
    private var panelCoordinates: DoubleArray? = null
    private var panelRaw: String? = null
    private var reviewCount=0
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var reader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var hasStopped = false
    private var captureCount = 0
    private var scheduled = false
    // Keep the overlay visible during capture. Do not scan if it overlaps
    // the saved appraisal-panel rectangle; this avoids contaminated values.
    private var overlay: TextView? = null
    private var shadowOverlayRoot: android.widget.LinearLayout? = null
    private var runningStopOverlay: TextView? = null
    private var screenDetectionGeneration = 0
    private var readerQuickMenu: ReaderQuickMenuPopup? = null
    private var resumePopup: ReaderResumePopup? = null
    private val boxPurificationPreviews = BoxPurificationPreviewSession()
    private fun boxPurificationPreviewEnabled() =
        getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
            .getBoolean(BoxPurificationPreview.SETTING_KEY, false)

    private val boxPurifiedEvaluation by lazy {
        BoxPurifiedEvaluationSetting(
            isEnabled = ::boxPurificationPreviewEnabled,
            setEnabled = { enabled ->
                val prefs = getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
                if (prefs.getBoolean(BoxPurificationPreview.SETTING_KEY, false) != enabled) {
                    prefs.edit().putBoolean(BoxPurificationPreview.SETTING_KEY, enabled).apply()
                    boxPurificationPreviews.clear()
                }
            },
        )
    }

    private fun readerResumePopup(): ReaderResumePopup = resumePopup ?: ReaderResumePopup(
        context = this,
        purifiedEvaluation = boxPurifiedEvaluation,
        boxPreviewResults = {
            if (boxPurificationPreviewEnabled()) boxPurificationPreviews.snapshot() else null
        },
        sendBoxPreview = ::sendBoxPurificationPreview,
    ).also { resumePopup = it }

    private fun sendBoxPurificationPreview(isStillRequested: () -> Boolean, report: (String) -> Unit) {
        fun canSend() = !hasStopped && overlayVisible && !autoReading && !capturePending.get() &&
            !scanInProgress.get() && pipeline.size() == 0 && !appraisalReview.isShowing &&
            boxPurificationPreviewEnabled() && isStillRequested()
        if (!canSend()) return report("読み取りを止め、試算をオンにしてから開いてください。")
        val current = boxPurificationPreviews.transferSnapshot()
        if (current.limited || current.evidence.size > BoxPurificationPreviewPacket.MAX_ROWS) {
            return report("一回に送れるのは24体までです。BOXの対象を絞って読み取ってください。")
        }
        if (current.evidence.isEmpty()) return report("同じBOX枠で確認できたシャドウ個体がありません。")
        ReaderWebTransfer.openPurificationPreview(
            this, current,
            stillCurrent = { canSend() && boxPurificationPreviews.transferSnapshot() == current },
            report = report,
        )
    }

    private fun showIdleBoxSettings() {
        if (hasStopped || !overlayVisible) return
        if (autoReading || capturePending.get() || scanInProgress.get() ||
            pipeline.size() != 0 || appraisalReview.isShowing
        ) {
            updateNotification("読み取り・確認が完了してからBOX設定を開いてください")
            return
        }
        readerResumePopup().showIdleBoxSettings()
    }

    private var boxDetailReviewHandle: VisualSampleOverlayDialog.BoxDetailReviewHandle? = null
    private var learningPopup: PopupMenu? = null
    private var learningDialog: AlertDialog? = null
    private var learningRequestGeneration = 0
    @Volatile private var activeShadowMode = ShadowRecognizer.Mode.AUTO
    private var overlayLayout: WindowManager.LayoutParams? = null
    @Volatile private var captureByOverlay = false
    private val scanInProgress = AtomicBoolean(false)
    @Volatile private var scanStartedAt = 0L
    private val scanTimeout = Runnable {
        val id=activeCaptureId
        if(id!=0L) {
            releaseCapture(id)
            pipeline.finish(id)
            runCatching { readerDiagnostics.captureFailure(ReaderDiagnostics.CaptureFailure.IMAGE_TIMEOUT,autoReading,SystemClock.elapsedRealtime()-scanStartedAt) }
            finishAutomaticCapture(id, OverlayIvProcessor.Outcome("画像未確保・再読取", false))
            if(pipeline.isNewest(id)) showScanResult("画像未確保・再読取",false)
        }
    }

    @Synchronized private fun releaseCapture(id:Long) {
        if(activeCaptureId!=id) return
        activeCaptureId=0L
        capturePending.set(false)
        captureByOverlay=false
        scanInProgress.set(false)
        expectedScene=null
        main.removeCallbacks(scanTimeout)
    }


    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onCapturedContentResize(width: Int, height: Int) {
            resizeCapture(width, height)
        }

        override fun onStop() {
            // Android can stop projection when the user revokes access, locks the
            // device, or another capture session begins.
            closeProjection(stopProjection = false)
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private var readerOverlayRequested = false
    private var readerPosition: Pair<Int, Int>? = null
    private val searchVisibilityListener: (Boolean) -> Unit = { active ->
        if (active) removeOverlay()
        else if (readerOverlayRequested && projection != null) showOverlay()
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ReaderOverlayVisibility.registerWebHider(::hideOverlayForWebSelection)
        com.example.pokemonivreader.overlayqueue.SearchOverlayVisibility.observe(searchVisibilityListener)
    }

    private fun hideOverlayForWebSelection() {
        val hide = {
            readerOverlayRequested = false
            removeOverlay()
        }
        if (Looper.myLooper() == main.looper) hide() else main.post { hide() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (projection == null) {
                    val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                    @Suppress("DEPRECATION")
                    val data = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                    } else {
                        intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                    }
                    if (code == 0 || data == null) {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    // Required order for targetSdk 34+: consent -> foreground service
                    // of type mediaProjection -> getMediaProjection -> createVirtualDisplay.
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            startForeground(
                                NOTIFICATION_ID,
                                notification("画面取得中。Pokémon GOで通知から撮影できます"),
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                            )
                        } else {
                            startForeground(NOTIFICATION_ID, notification("画面取得中"))
                        }
                        startProjection(code, data)
                    } catch (e: Exception) {
                        getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
                            .edit().putString("capture_error", e.javaClass.simpleName + ": " + (e.message ?: ""))
                            .apply()
                        closeProjection(stopProjection = true)
                        stopSelf()
                    }
                }
            }
            ACTION_SHOW_OVERLAY -> {
                if(projection!=null) showOverlay() else stopSelf()
            }
            ACTION_HIDE_OVERLAY -> { readerOverlayRequested = false; removeOverlay() }
            ACTION_CAPTURE -> {
                if (projection != null && throwRecording == null && !autoReading && !scheduled && !capturePending.get() &&
                    !GoTextInputAccessibilityService.isCatchTrialRunning()) {
                    scheduled = true
                    updateNotification("2秒後に撮影します。通知を閉じてゲーム画面に戻ってね")
                    main.postDelayed({
                        scheduled = false
                        if (projection != null) {
                            capturePending.set(true)
                            // Prevent a permanent wait if the virtual display stops producing frames.
                            main.postDelayed({
                                if (capturePending.getAndSet(false)) {
                                    updateNotification("撮影できませんでした。画面取得を開始し直してね")
                                }
                            }, 4500L)
                        }
                    }, 2200L)
                }
            }
            ACTION_STOP -> {
                closeProjection(stopProjection = true)
                stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val current = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("画面取得の許可を取得できませんでした")
        projection = current
        current.registerCallback(projectionCallback, main)

        @Suppress("DEPRECATION")
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        val size = Point().also { windowManager.defaultDisplay.getRealSize(it) }
        val width = size.x
        val height = size.y
        require(width > 0 && height > 0) { "Invalid display size" }

        val dpi = resources.displayMetrics.densityDpi
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader = imageReader
        val thread = HandlerThread("PokemonIVScreenCapture").apply { start() }
        captureThread = thread
        listenForFrames(imageReader, Handler(thread.looper))
        virtualDisplay = current.createVirtualDisplay(
            "PokemonIVReaderCapture", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader.surface, null, main
        )
        getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
            .edit().remove("capture_error").apply()
        isSessionActive=true
        OverlayIvProcessor.worker.execute { ScreenTextRecognizer.warmUp() }
        showOverlay()
        updateNotification("IVボタンで自動登録。終了は通知から操作")
    }

    private fun resizeCapture(width: Int, height: Int) {
        val old = reader ?: return
        val display = virtualDisplay ?: return
        val thread = captureThread ?: return
        if (width <= 0 || height <= 0 || width == old.width && height == old.height) return
        val handler = Handler(thread.looper)
        val replacement = runCatching { ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3) }.getOrNull()
        if (replacement == null) {
            closeProjection(stopProjection = true)
            stopSelf()
            return
        }
        reader = replacement
        old.setOnImageAvailableListener(null, null)
        automaticFrame = null
        try {
            try {
                display.setSurface(null)
            } finally {
                handler.post {
                    old.close()
                    if (reader === replacement) {
                        expectedScene = null
                        lastObservedAt = 0L
                        previousScene = null
                        automaticFrame = null
                        captureGate.clear()
                        cpFrames.clear()
                        shadowBurst.reset()
                        synchronized(boxBitmapLock) {
                            lastBoxScreenBitmap?.recycle()
                            lastBoxScreenBitmap = null
                            lastBoxBitmapFrame = null
                            lastBoxScreenCapturedAt = 0L
                        }
                    }
                }
            }
            display.resize(width, height, resources.displayMetrics.densityDpi)
            listenForFrames(replacement, handler)
            display.setSurface(replacement.surface)
        } catch (_: Exception) {
            closeProjection(stopProjection = true)
            stopSelf()
        }
    }

    private fun listenForFrames(imageReader: ImageReader, handler: Handler) {
        imageReader.setOnImageAvailableListener({ source ->
            if (source !== reader) return@setOnImageAvailableListener
            val image=try { source.acquireLatestImage() } catch (_:Exception){null}
            if(image!=null) try {
                val now=SystemClock.elapsedRealtime()
                throwRecording?.let { recording ->
                    if (!recording.completed && now >= recording.startsAt) readLiveThrow(image, recording)
                    return@setOnImageAvailableListener
                }
                val teaching = teachingFrame.get()
                if (teaching != null && now >= teaching.after && teachingFrame.compareAndSet(teaching, null)) {
                    val rect = teaching.bounds
                    val bitmap = runCatching {
                        require(Rect(0, 0, image.width, image.height).contains(rect))
                        OverlayIvProcessor.copyRegion(image, rect.left, rect.top, rect.width(), rect.height())
                    }.getOrNull()
                    main.post {
                        if (hasStopped) {
                            bitmap?.recycle()
                            teaching.result(null)
                        } else teaching.result(bitmap)
                    }
                    return@setOnImageAvailableListener
                }
                var signature:CaptureGate.Signature?=null
                if(overlayVisible && !appraisalReview.isShowing && (now-lastObservedAt>=40L || captureByOverlay || boxPageRequest.get() != null)) {
                    refreshPanel()
                    signature=OverlayIvProcessor.sceneSignature(image,panelCoordinates,includeCp=false)
                    if(autoReading) signature=ReaderSceneFingerprint.stable(signature)
                    if(previousScene?.same(signature)!=true) shadowBurst.reset()
                    if(now-lastObservedAt>=40L) {
                        captureGate.observe(signature,now)
                        lastObservedAt=now
                        if(shadowBurst.needsSample(now)) shadowBurst.offer(now,OverlayIvProcessor.inspectShadowFrame(image))
                    }
                    cpFrames.offer(now,signature) { OverlayIvProcessor.cpFrame(image) }
                    previousScene=signature
                    if (autoReading && (automaticFrame?.at?.let { now-it >= 150L } != false || boxPageRequest.get() != null)) {
                        val appraisal = OverlayIvProcessor.hasAppraisalBars(this, image, panelCoordinates)
                        val viewport = activeBoxGrid?.takeUnless { appraisal }?.let {
                            OverlayIvProcessor.boxViewportSignature(image, it)?.let(ReaderSceneFingerprint::stable)
                        }
                        automaticFrame = ReaderAutoScan.Frame(signature, now, appraisal, viewport)
                    }
                }
                val boxScan = boxReverseScan
                if (boxScan != null && now - lastBoxScreenCapturedAt >= 300L &&
                    resumePopup?.isShowing != true && boxDetailReviewHandle?.isShowing != true &&
                    now >= boxOverlayHiddenAt + 25L) {
                    val copy = runCatching {
                        OverlayIvProcessor.copyRegion(image, 0, 0, image.width, image.height)
                    }.getOrNull()
                    if (copy != null) {
                        synchronized(boxBitmapLock) {
                            if (boxReverseScan === boxScan && resumePopup?.isShowing != true &&
                                boxDetailReviewHandle?.isShowing != true && now >= boxOverlayHiddenAt + 25L) {
                                lastBoxScreenBitmap?.recycle()
                                lastBoxScreenBitmap = copy
                                lastBoxScreenCapturedAt = now
                                lastBoxBitmapFrame = automaticFrame
                            } else copy.recycle()
                        }
                    }
                }
                val pendingBoxPage = boxPageRequest.get()
                if (pendingBoxPage != null && now >= pendingBoxPage.minFrameAt &&
                    boxPageRequest.compareAndSet(pendingBoxPage, null)) {
                    val (gridCoords, allowRecovery, _, callback) = pendingBoxPage
                    readBoxPageFromDimensions(image.width, image.height, gridCoords, allowRecovery, automaticFrame, "projection", callback) { l, top, w, h ->
                        OverlayIvProcessor.copyRegion(image, l, top, w, h)
                    }
                }
                if(capturePending.compareAndSet(true,false)) {
                    if(captureByOverlay) {
                        val id=activeCaptureId
                        val started=scanStartedAt
                        val expected=expectedScene
                        val automatic = automaticCaptures[id]
                        if(id!=0L && expected!=null && signature!=null && expected.same(signature)) {
                            val knownBoxCp = automatic?.cpOverride != null
                            val captureCpFrames = if (knownBoxCp) {
                                emptyList()
                            } else {
                                val extraFrames = cpFrames.snapshot(now,signature)
                                val enoughFrames = extraFrames.size >= 2 || now-started >= 600L
                                extraFrames.forEach { it.recycle() }
                                if(!enoughFrames) {
                                    synchronized(this@ScreenCaptureService) {
                                        if (activeCaptureId == id) capturePending.set(true)
                                    }
                                    return@setOnImageAvailableListener
                                }
                                cpFrames.snapshot(now,signature)
                            }
                            val samples=shadowBurst.latest()
                            val capturedShadowMode = activeShadowMode
                            try {
                                OverlayIvProcessor.process(this,image,samples,cpFrames=captureCpFrames,
                                    scanModeOverride=capturedShadowMode,
                                    recordIdOverride=automatic?.recordId,
                                    cpOverride=automatic?.cpOverride,
                                    boxStatus=automatic?.boxStatus,
                                    boxReverseCapture=automatic?.boxReverseCapture == true,
                                    detectPendingTag=automatic!=null,
                                    onCaptured={ releaseCapture(id) },
                                    onProgress={ progress -> main.post {
                                        if(!hasStopped && pipeline.isNewest(id)) showScanResult(progress,now-started)
                                    }}
                                ) { outcome ->
                                    runCatching { readerDiagnostics.captureResult(outcome.phase,SystemClock.elapsedRealtime()-started,automatic!=null,
                                        cpSeen=outcome.displayCp!=null,ivSeen=outcome.displayIv!=null,
                                        cpAmbiguous=outcome.cpCandidates.size>1,formAmbiguous=outcome.formCandidates.size>1) }
                                    releaseCapture(id)
                                    pipeline.finish(id)
                                    main.post {
                                        if(!hasStopped) {
                                            if(outcome.phase==OverlayIvProcessor.Phase.REVIEW || outcome.phase==OverlayIvProcessor.Phase.FAILED) reviewCount++
                                            if(pipeline.isNewest(id)) {
                                                showScanResult(outcome,SystemClock.elapsedRealtime()-started)
                                                if(automatic == null && outcome.recordId.isNotBlank() && overlayVisible &&
                                                    previousScene?.let { expected.same(it) } == true) reviewInAppraisal(outcome)
                                            }
                                            else refreshReviewBadge()
                                            handleDifficultSpeciesNotification(outcome)
                                            finishAutomaticCapture(id, outcome)
                                        }
                                    }
                                }
                            } catch(e:Exception) {
                                releaseCapture(id);pipeline.finish(id)
                                runCatching { readerDiagnostics.captureFailure(ReaderDiagnostics.CaptureFailure.PROCESS_EXCEPTION,automatic!=null,SystemClock.elapsedRealtime()-started) }
                                finishAutomaticCapture(id, OverlayIvProcessor.Outcome("解析失敗・再読取", false))
                                main.post { if(!hasStopped && pipeline.isNewest(id)) showScanResult("解析失敗・再読取",false) }
                            }
                        } else {
                            releaseCapture(id);pipeline.finish(id)
                            runCatching { readerDiagnostics.captureFailure(ReaderDiagnostics.CaptureFailure.SCREEN_CHANGED,automatic!=null,SystemClock.elapsedRealtime()-started) }
                            finishAutomaticCapture(id, OverlayIvProcessor.Outcome("切替中・再読取", false))
                            main.post { if(!hasStopped && pipeline.isNewest(id)) showScanResult("切替中・再読取",false) }
                        }
                    } else saveCapture(image)
                }
            } catch(e:Exception) {
                val id=activeCaptureId
                if(id!=0L) {releaseCapture(id);pipeline.finish(id)}
                if(id!=0L)runCatching { readerDiagnostics.captureFailure(ReaderDiagnostics.CaptureFailure.IMAGE_ERROR,autoReading,SystemClock.elapsedRealtime()-scanStartedAt) }
                finishAutomaticCapture(id, OverlayIvProcessor.Outcome("取得失敗・再読取", false))
                main.post { if(!hasStopped && (id==0L || pipeline.isNewest(id))) showScanResult("取得失敗・再読取",false) }
            } finally {
                image.close()
                if(!overlayVisible) cpFrames.clear()
            }
        }, handler)
    }

    private fun refreshPanel() {
        val raw=getSharedPreferences("pokemon_iv_reader",Context.MODE_PRIVATE).getString("crop_template_v1",null)
        if(raw==panelRaw)return
        panelRaw=raw
        panelCoordinates = try {
            raw?.let { value -> JSONObject(value).let { cfg ->
                doubleArrayOf(cfg.getDouble("x1"),cfg.getDouble("y1"),cfg.getDouble("x2"),cfg.getDouble("y2"))
            }}?.takeIf { values -> values.all{it.isFinite() && it in 0.0..1.0} }?.let { v ->
                doubleArrayOf(min(v[0],v[2]),min(v[1],v[3]),max(v[0],v[2]),max(v[1],v[3]))
            }
        } catch (_:Exception) { null }
        captureGate.clear();shadowBurst.reset();cpFrames.clear();previousScene=null
    }

    /** Movable CP / IV / status bubble. */
    private fun showOverlay() {
        readerOverlayRequested = true
        if (com.example.pokemonivreader.overlayqueue.SearchOverlayVisibility.active) return
        if (overlay != null || !Settings.canDrawOverlays(this)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val button = TextView(this).apply {
            text = "CP —\nIV —\nタップで読取"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            minWidth = (90 * density).toInt()
            minHeight = (70 * density).toInt()
            background = GradientDrawable().apply {
                setColor(Color.rgb(66, 84, 76))
                cornerRadius = 28f * density
            }
            contentDescription = "個体値を読み取って登録"
        }
        val params = WindowManager.LayoutParams(
            (110 * density).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = readerPosition?.first ?: (12 * density).toInt()
            y = readerPosition?.second ?: ((reader?.height ?: resources.displayMetrics.heightPixels) * 0.37).toInt()
        }
        val quickMenu = ReaderQuickMenuPopup(
            this,
            autoRead = { startUnifiedAutomation(automation = ReaderQuickMenuPopup.isAutoSelectionEnabled(this)) },
            resumeAutoRead = { startAutomaticReading(automation = ReaderQuickMenuPopup.isAutoSelectionEnabled(this), resume = true) },
            boxRead = ::confirmOrStartBoxReverseReading,
            restoreBoxHistory = ::showBoxHistoryRestoreDialog,
            manageDifficultSpecies = ::showManageDifficultSpeciesDialog,
            setCatchEnabled = ::setCatchTrialEnabled,
            teachCatchSample = ::teachCatchSample,
            liveThrow = {
                when {
                    throwRecording != null -> "実投球の記録を中止" to { cancelLiveThrow("実投球の記録を中止しました") }
                    recordedThrow != null -> "記録した投球を保存" to ::confirmLiveThrow
                    else -> "実投球を記録" to ::startLiveThrow
                }
            },
            learnButtons = ::openButtonLearning,
            boxSettings = ::showIdleBoxSettings,
        )
        val shadowRoot = ReaderShadowControls.wrap(this, button) { trigger ->
            quickMenu.toggle(trigger)
        }
        var startRawX = 0f
        var startRawY = 0f
        var windowX = 0
        var windowY = 0
        var moved = false
        button.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    windowX = params.x
                    windowY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (abs(dx) > 12f * density || abs(dy) > 12f * density) moved = true
                    if (moved) {
                        params.x = (windowX + dx).toInt().coerceAtLeast(0)
                        params.y = (windowY + dy).toInt().coerceAtLeast(0)
                        try { wm.updateViewLayout(shadowRoot, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && !autoReading) requestOverlayCapture()
                    true
                }
                else -> true
            }
        }
        try {
            wm.addView(shadowRoot, params)
            shadowOverlayRoot = shadowRoot
            readerQuickMenu = quickMenu
            overlayVisible = true
            overlay = button
            overlayLayout = params
            ReaderOverlayVisibility.register(::pauseReaderOverlayForLearning)
        } catch (e: Exception) {
            updateNotification("フロート表示失敗。許可を確認してください")
        }
    }

    private fun startLiveThrow() {
        val imageReader = reader
        if (imageReader == null || throwRecording != null || autoReading || scheduled ||
            capturePending.get() || scanInProgress.get() || pipeline.size() != 0 || appraisalReview.isShowing) {
            throwHint("読み取りを終え、画面共有を開始してから記録してください")
            return
        }
        val window = GoTextInputAccessibilityService.beginManualThrowRecording()
        val bounds = window?.invoke()
        if (window == null || bounds == null || !Rect(0, 0, imageReader.width, imageReader.height).contains(bounds) ||
            bounds.width() >= bounds.height()) {
            throwHint("Pokémon GOの捕獲画面を縦向き・全画面で開いてください")
            return
        }
        val recording = ThrowRecording(window, bounds,
            CatchLiveThrow(bounds.left, bounds.top, bounds.width(), bounds.height()),
            SystemClock.elapsedRealtime() + 550L)
        throwRecording = recording
        overlay?.text = "実投球を記録中\n⋯で中止"
        updateNotification("実投球を記録中。ポインタの位置をオンにし、指1本で投げてください")
        throwHint("ポインタの位置をオンにして、ボールを指1本で投げてください")
        monitorLiveThrow(recording)
    }

    private fun monitorLiveThrow(recording: ThrowRecording) {
        if (throwRecording !== recording) return
        if (recording.window() != recording.bounds) {
            cancelLiveThrow("Pokémon GOの画面が切り替わりました")
        } else if (SystemClock.elapsedRealtime() - recording.startsAt >= 12_000L) {
            val message = if (recording.tracker.sawPointer) "ボールを押した位置から投球を記録できませんでした"
                else "指の位置が画面共有に映りません。開発者向けオプションの「ポインタの位置」と画面全体の共有を確認してください"
            cancelLiveThrow(message)
        } else main.postDelayed({ monitorLiveThrow(recording) }, 140L)
    }

    private fun readLiveThrow(image: Image, recording: ThrowRecording) {
        val plane = image.planes.firstOrNull() ?: return
        if (plane.pixelStride != 4) return
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val reading = CatchPointerCrosshair.read(image.width, image.height) { x, y ->
            val index = y * rowStride + x * 4
            index + 2 < buffer.limit() && CatchPointerCrosshair.isBlue(
                buffer.get(index).toInt() and 255, buffer.get(index + 1).toInt() and 255,
                buffer.get(index + 2).toInt() and 255)
        }
        val result = recording.tracker.sample(image.timestamp / 1_000_000L, reading) ?: return
        recording.completed = true
        main.post {
            if (throwRecording !== recording) return@post
            when {
                recording.window() != recording.bounds -> cancelLiveThrow("Pokémon GOの画面が切り替わりました")
                result is CatchLiveThrow.Result.Recorded -> {
                    recordedThrow = result.example
                    cancelLiveThrow("投球を記録しました。命中を確認し、⋯から保存できます")
                }
                else -> cancelLiveThrow("軌道が途切れたか、カーブの回転を確認できませんでした。指1本で投げ直してください")
            }
        }
    }

    private fun cancelLiveThrow(message: String? = null) {
        if (throwRecording == null) return
        throwRecording = null
        overlay?.text = if (recordedThrow != null) "実投球を記録済み\n⋯で保存" else "CP —\nIV —\nタップで読取"
        updateNotification("IVボタンで自動登録。終了は通知から操作")
        if (message != null) throwHint(message)
    }

    private fun confirmLiveThrow() {
        val example = recordedThrow ?: return
        val ranges = CatchThrowRange.entries
        val dialog = AlertDialog.Builder(this)
            .setTitle("命中した投球の距離を選んで保存")
            .setItems(ranges.map { it.label }.toTypedArray()) { _, index ->
                val range = ranges[index]
                val store = CatchLocalStore(this)
                val saved = runCatching {
                    val profile = store.profile()
                    store.save(profile.copy(throwExamples = profile.throwExamples + (range to example)))
                }.getOrDefault(false)
                if (saved) clearRecordedThrow()
                throwHint(if (saved) "${range.label}の投球を端末に保存しました" else "投球を保存できませんでした")
            }
            .setNeutralButton("破棄") { _, _ -> clearRecordedThrow() }
            .setNegativeButton("戻る", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnDismissListener { throwDialog = null }
        if (runCatching { dialog.show() }.isSuccess) throwDialog = dialog
        else throwHint("投球を保存する画面を開けませんでした")
    }

    private fun clearRecordedThrow() {
        recordedThrow = null
        overlay?.text = "CP —\nIV —\nタップで読取"
    }

    private fun throwHint(message: String) = updateNotification(message)

    private fun teachCatchSample() {
        if (throwRecording != null || autoReading || scheduled || capturePending.get() || scanInProgress.get() ||
            pipeline.size() != 0 || appraisalReview.isShowing || !GoTextInputAccessibilityService.teachCatchSample(::captureSharedTeachingFrame)) {
            updateNotification("読み取りを止め、Pokémon GOで教えたい画面を表示してください")
        }
    }

    private fun captureSharedTeachingFrame(bounds: Rect, result: (Bitmap?) -> Unit) {
        val restore = if (projection != null) pauseReaderOverlayForCatchGesture() else null
        if (restore == null) { result(null); return }
        val request = SharedTeachingFrame(Rect(bounds), SystemClock.elapsedRealtime() + 110L) { bitmap ->
            restore()
            result(bitmap)
        }
        teachingFrame.set(request)
        main.postDelayed({
            if (teachingFrame.compareAndSet(request, null)) request.result(null)
        }, 700L)
    }

    private fun setCatchTrialEnabled(enabled: Boolean) {
        val service = GoTextInputAccessibilityService.Companion
        if (!enabled) {
            service.stopCatchTrial()
            return
        }
        if (service.isCatchTrialRunning()) return
        val message = when {
            projection == null || throwRecording != null || autoReading || scheduled || capturePending.get() || scanInProgress.get() ||
                pipeline.size() != 0 || appraisalReview.isShowing -> "読み取りや確認を終えてから捕獲をオンにしてください"
            !service.isAvailable() -> "読み取りアプリのユーザー補助を有効にしてください"
            service.startCatchTrial(::pauseReaderOverlayForCatchGesture) -> "クイック捕獲をオンにしました"
            else -> service.catchTrialStatus()
        }
        updateNotification(message)
    }

    private fun pauseReaderOverlayForCatchGesture(): (() -> Unit)? {
        val root = shadowOverlayRoot ?: return null
        val params = overlayLayout ?: return null
        if (readerQuickMenu?.isShowing == true || !root.isAttachedToWindow) return null
        val manager = getSystemService(WindowManager::class.java) ?: return null
        val flags = params.flags
        params.flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try {
            manager.updateViewLayout(root, params)
            root.visibility = View.INVISIBLE
        } catch (_: Exception) {
            params.flags = flags
            return null
        }
        return {
            params.flags = flags
            if (shadowOverlayRoot === root && root.isAttachedToWindow) {
                root.visibility = View.VISIBLE
                runCatching { manager.updateViewLayout(root, params) }
            }
        }
    }

    private fun isLearningBusy(): Boolean =
        hasStopped || !overlayVisible || throwRecording != null || autoReading || scheduled ||
            capturePending.get() || scanInProgress.get() || pipeline.size() != 0 || appraisalReview.isShowing

    private fun showLearningFeedback(message: String) {
        main.post { updateNotification(message) }
    }

    private fun showLearningDialog(dialog: AlertDialog) {
        learningDialog?.dismiss()
        learningDialog = dialog
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dialog.setOnDismissListener { if (learningDialog === dialog) learningDialog = null }
        if (runCatching { dialog.show() }.isFailure) learningDialog = null
    }

    private fun openButtonLearning(anchor: View) {
        if (isLearningBusy()) {
            updateNotification("読み取りや確認を終えてから学習を開いてください")
            return
        }
        anchor.post {
            if (isLearningBusy() || !anchor.isAttachedToWindow) return@post
            GoButtonLearningMenu.show(
                context = this,
                anchor = anchor,
                isLocked = ::isLearningBusy,
                showDialog = ::showLearningDialog,
                onStatus = ::showLearningFeedback,
                onRename = { role ->
                    if (!GoTextInputAccessibilityService.renameLearned(role, ::showLearningFeedback)) {
                        showLearningFeedback("Androidのユーザー補助で「厳選テキスト入力」を有効にしてください")
                    }
                },
                requestLearning = ::requestButtonLearning,
                onMenuOpened = { popup ->
                    if (learningPopup !== popup) learningPopup?.dismiss()
                    learningPopup = popup
                },
            )
        }
    }

    private fun requestButtonLearning(role: GoButtonTemplateStore.Role? = null, replace: Int? = null,
                                      preview: Boolean = false) {
        val requestId = ++learningRequestGeneration
        main.postDelayed({
            if (requestId != learningRequestGeneration || isLearningBusy()) return@postDelayed
            if (!GoTextInputAccessibilityService.learn(role, replace, preview, ::showLearningFeedback)) {
                showLearningFeedback("Androidのユーザー補助で「厳選テキスト入力」を有効にしてください")
            }
        }, 250L)
    }

    private fun pauseReaderOverlayForLearning(): (() -> Unit)? {
        readerQuickMenu?.dismiss()
        learningPopup?.dismiss()
        learningPopup = null
        learningDialog?.dismiss()
        learningDialog = null
        val root = shadowOverlayRoot ?: return null
        val params = overlayLayout ?: return null
        if (!root.isAttachedToWindow || root.visibility != View.VISIBLE) return null
        val manager = getSystemService(WindowManager::class.java) ?: return null
        val flags = params.flags
        params.flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try {
            manager.updateViewLayout(root, params)
            root.visibility = View.INVISIBLE
        } catch (_: Exception) {
            params.flags = flags
            return null
        }
        var restored = false
        return {
            if (!restored) {
                restored = true
                params.flags = flags
                if (shadowOverlayRoot === root && root.isAttachedToWindow && !autoReading &&
                    overlayVisible && readerOverlayRequested) {
                    root.visibility = View.VISIBLE
                    runCatching { manager.updateViewLayout(root, params) }
                }
            }
        }
    }

    /** One tap: capture immediately without removing or hiding the floating button. */
    @Synchronized private fun requestOverlayCapture(automatic: AutoCapture? = null) {
        fun rejected(message: String) {
            automatic?.done?.invoke(OverlayIvProcessor.Outcome(message, false))
        }
        readerQuickMenu?.dismiss() // Menu must never cover IV/CP frames.
        learningRequestGeneration++
        learningPopup?.dismiss(); learningPopup = null
        learningDialog?.dismiss(); learningDialog = null
        if (GoTextInputAccessibilityService.isCatchTrialRunning()) {
            updateNotification("捕獲をオフにしてから読み取ってください")
            rejected("クイック捕獲中")
            return
        }
        if(throwRecording != null || projection==null || appraisalReview.isShowing) { rejected("画面取得・確認画面の終了待ち"); return }
        if(scheduled || capturePending.get() || scanInProgress.get()) {
            overlay?.text="画像確保中\n少し待ってね"
            rejected("画像確保待ち")
            return
        }
        pipeline.reject()
        if(!autoReading && overlayOverlapsCrop()) {
            showScanResult("IVボタンをドラッグして範囲外へ",false); rejected("読取範囲の重なり"); return
        }
        val now=SystemClock.elapsedRealtime()
        val expected = if (automatic?.frame != null) {
            val frame = automatic.frame
            frame.signature.takeIf { frame.appraisal && now - frame.at in 0..900 }
        } else captureGate.forTap(now)?.signature
        if(expected==null) {
            showScanResult("切替中・再読取",false); rejected("切替中"); return
        }
        val id=pipeline.begin()
        if(id==null) {
            overlay?.text="解析中 ${pipeline.size()}件\n完了後に再タップ"
            rejected("解析待ち")
            return
        }
        cpFrames.clear() // A burst starts at this tap; never use frames of the previously displayed individual.
        activeShadowMode = ReaderShadowControls.mode(this)
        if (automatic != null) automaticCaptures[id] = automatic
        activeCaptureId=id
        expectedScene=expected
        scanStartedAt=now
        scanInProgress.set(true)
        captureByOverlay=true
        overlay?.text="CP —\nIV —\n画像確保中"
        refreshReviewBadge()
        capturePending.set(true)
        main.postDelayed(scanTimeout,1500L)
    }

    private fun startUnifiedAutomation(automation: Boolean) {
        resumePopup?.dismiss()
        if (GoTextInputAccessibilityService.isCatchTrialRunning()) {
            updateNotification("捕獲をオフにしてから読み取ってください")
            return
        }
        if (throwRecording != null || autoReading || projection == null || pipeline.size() != 0 || appraisalReview.isShowing) {
            updateNotification("読取・確認が完了してから自動読み取りを開始してください")
            return
        }
        val checkpoint = BoxReverseCheckpoint(this)
        val boxSaved = checkpoint.load()
        if (boxSaved != null && android.provider.Settings.canDrawOverlays(this)) {
            showExistingBoxDialog(
                checkpoint = checkpoint,
                boxSaved = boxSaved,
                startFreshLabel = "退避して最初から新しく読み取る",
            ) {
                launchUnifiedScreenDetection(automation)
            }
            return
        }
        launchUnifiedScreenDetection(automation)
    }

    private fun confirmOrStartBoxReverseReading() {
        val checkpoint = BoxReverseCheckpoint(this)
        val boxSaved = checkpoint.load()
        if (boxSaved != null && android.provider.Settings.canDrawOverlays(this)) {
            showExistingBoxDialog(
                checkpoint = checkpoint,
                boxSaved = boxSaved,
                startFreshLabel = "退避して最初からCPを読み取る",
            ) {
                startBoxReverseReading(null)
            }
            return
        }
        startBoxReverseReading()
    }

    private fun showExistingBoxDialog(
        checkpoint: BoxReverseCheckpoint,
        boxSaved: BoxReverseCheckpoint.State,
        startFreshLabel: String,
        onStartFresh: () -> Unit,
    ) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        lateinit var dialog: AlertDialog
        fun choiceButton(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(42)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                dialog.dismiss()
                onClick()
            }
        }
        val resumeLabel = if (boxSaved.collectingCps) {
            "CP収集を続きから再開（取得 ${boxSaved.collectedCps.size}件）"
        } else {
            val cpSuffix = boxSaved.nextCp?.let { "・CP$it" }.orEmpty()
            "個体値（${boxSaved.currentOrdinal}/${boxSaved.total}体目$cpSuffix）から再開"
        }
        val history = checkpoint.loadArchivedHistory()
        val body = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
            addView(
                TextView(this@ScreenCaptureService).apply {
                    text = "${boxSaved.progressSummary()}\n次: ${boxSaved.nextTargetLabel()}\n\n操作を選んでください。"
                    textSize = 13f
                    setTextColor(Color.rgb(45, 58, 52))
                },
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) },
            )
            addView(
                choiceButton(resumeLabel, Color.rgb(46, 139, 87)) {
                    startBoxReverseReading(boxSaved.toResumeState())
                },
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) },
            )
            addView(
                choiceButton(startFreshLabel, Color.rgb(66, 98, 128)) {
                    if (archiveAndClearBoxPlan(checkpoint)) onStartFresh()
                },
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) },
            )
            if (history.isNotEmpty() || checkpoint.loadCompletedReview() != null) {
                addView(
                    choiceButton("過去のCP履歴・保存済み区分を確認", Color.rgb(58, 86, 112)) {
                        showBoxHistoryRestoreDialog()
                    },
                    android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) },
                )
            }
            addView(
                choiceButton("CPリストをリセット（履歴に退避）", Color.rgb(122, 60, 60)) {
                    resetSavedBoxList(checkpoint)
                },
                android.widget.LinearLayout.LayoutParams(-1, -2),
            )
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("ボックスCPの結果が保持されています")
            .setView(body)
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun showBoxHistoryRestoreDialog() {
        val checkpoint = BoxReverseCheckpoint(this)
        val history = checkpoint.loadArchivedHistory()
        val completedReview = checkpoint.loadCompletedReview()
        if (history.isEmpty() && completedReview == null) {
            updateNotification("復元できるCP履歴がありません")
            return
        }
        if (!android.provider.Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        lateinit var dialog: AlertDialog
        val body = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
            addView(
                TextView(this@ScreenCaptureService).apply {
                    text = "元に戻したい過去のCPリストを選択してください（直近2件）。"
                    textSize = 12.5f
                    setTextColor(Color.rgb(45, 58, 52))
                },
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) },
            )
            if (completedReview != null) {
                addView(TextView(this@ScreenCaptureService).apply {
                    text = "直近の保存済み区分を確認・訂正（${completedReview.savedRecords.size}枠）"
                    textSize = 12.5f
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(46, 92, 74))
                        cornerRadius = dp(12).toFloat()
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        // Preserve any active plan before opening the completed one.
                        if (archiveAndClearBoxPlan(checkpoint)) startBoxReverseReading(completedReview.toResumeState())
                    }
                }, android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            history.forEachIndexed { idx, entry ->
                val btn = TextView(this@ScreenCaptureService).apply {
                    text = "履歴${idx + 1}: ${entry.historyLabel()}"
                    textSize = 12.5f
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(58, 86, 112))
                        cornerRadius = dp(12).toFloat()
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        val restored = checkpoint.restoreArchived(idx)
                        if (restored == null) {
                            updateNotification("CP履歴の復元に失敗しました")
                            return@setOnClickListener
                        }
                        boxPurificationPreviews.clear()
                        clearBoxReferenceCache()
                        updateNotification("過去のCPリストを復元しました（${restored.nextTargetLabel()}）")
                        val popup = readerResumePopup()
                        popup.showBoxResume(
                            state = restored,
                            stopReasonText = "履歴から復元しました。状態を確認して再開できます。",
                            onResume = { target -> startBoxReverseReading(target.toResumeState()) },
                            onReset = { resetSavedBoxList(checkpoint) },
                            onRestart = {
                                if (archiveAndClearBoxPlan(checkpoint)) startBoxReverseReading(null)
                            },
                        )
                    }
                }
                addView(btn, android.widget.LinearLayout.LayoutParams(-1, -2).apply {
                    if (idx < history.lastIndex) bottomMargin = dp(8)
                })
            }
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("過去のCPリスト履歴")
            .setView(body)
            .setNegativeButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun resetSavedBoxList(checkpoint: BoxReverseCheckpoint) {
        ++screenDetectionGeneration
        if (boxReverseScan != null) {
            runCatching { cancelRunningReader() }.onFailure {
                android.util.Log.w("ScreenCaptureService", "reader reset cancel: ${it.javaClass.simpleName}")
            }
        }
        resumePopup?.dismiss()
        if (archiveAndClearBoxPlan(checkpoint)) {
            boxPurificationPreviews.clear()
            updateNotification("CPリストを履歴へ退避してリセットしました")
        }
    }

    private fun archiveAndClearBoxPlan(checkpoint: BoxReverseCheckpoint): Boolean {
        if (!checkpoint.archiveActiveAndClear()) {
            val message = "CP計画を履歴に退避・リセットできませんでした。新しい収集は開始しません。"
            updateNotification(message)
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        clearBoxReferenceCache()
        return true
    }

    private fun launchUnifiedScreenDetection(automation: Boolean) {
        updateNotification("GOの画面を確認中…")
        val generation = ++screenDetectionGeneration
        GoTextInputAccessibilityService.detectCurrentScreenWithCount { screen, boxCount ->
            main.post {
                if (hasStopped || autoReading || generation != screenDetectionGeneration) return@post
                when (screen) {
                    GoTextInputAccessibilityService.CurrentGoScreen.BOX_LIST -> {
                        val boxGrid = com.example.pokemonivreader.overlayqueue.GoButtonTemplateStore(this).loadBoxGrid()
                        if (boxGrid != null) {
                            startBoxReverseReading(null, expectedTotalCount = boxCount)
                        } else {
                            updateNotification("ボックス一覧の範囲が未学習です。⋯ → ボタンを学習 → 画面を囲んで登録 から設定してください")
                        }
                    }
                    GoTextInputAccessibilityService.CurrentGoScreen.DETAIL_OR_APPRAISAL -> {
                        startAutomaticReading(automation = automation, resume = false)
                    }
                    GoTextInputAccessibilityService.CurrentGoScreen.TAG_LIST -> {
                        updateNotification("タグ一覧を閉じて詳細またはボックス一覧を表示してから開始してください")
                    }
                    GoTextInputAccessibilityService.CurrentGoScreen.OTHER,
                    GoTextInputAccessibilityService.CurrentGoScreen.UNAVAILABLE -> {
                        if (automaticFrame?.appraisal == true) {
                            startAutomaticReading(automation = automation, resume = false)
                        } else {
                            updateNotification("GOのボックス一覧・個体詳細・評価画面のいずれかを開いて開始してください")
                        }
                    }
                }
            }
        }
    }

    private fun startAutomaticReading(automation:Boolean=false,resume:Boolean=false) {
        resumePopup?.dismiss()
        if (GoTextInputAccessibilityService.isCatchTrialRunning()) {
            updateNotification("捕獲をオフにしてから読み取ってください")
            return
        }
        if (resume) {
            val boxSaved = BoxReverseCheckpoint(this).load()
            if (boxSaved != null) {
                startBoxReverseReading(boxSaved.toResumeState())
                return
            }
        }
        if (throwRecording != null || autoReading || projection == null || pipeline.size() != 0 || appraisalReview.isShowing) {
            runCatching { readerDiagnostics.setupFailure(ReaderDiagnostics.SetupFailure.BUSY) }
            updateNotification("読取・確認が完了してから自動読み取りを開始してください"); return
        }
        refreshPanel()
        if (panelCoordinates == null) {
            runCatching { readerDiagnostics.setupFailure(ReaderDiagnostics.SetupFailure.PANEL_MISSING) }
            updateNotification("先に評価パネルの範囲を設定してください"); return
        }
        val checkpoint = ReaderScanCheckpoint(this, if (automation) "scan_checkpoint" else "manual_scan_checkpoint")
        val previous = if (resume) checkpoint.load() else null
        if (resume && previous == null) {
            updateNotification("再開できる読み取り履歴がありません")
            return
        }
        val control = com.example.pokemonivreader.overlayqueue.GoTextInputAccessibilityService.beginReaderAutomation {
            cancelRunningReader()
        }
        if (control == null) {
            runCatching { readerDiagnostics.setupFailure(ReaderDiagnostics.SetupFailure.ACCESSIBILITY_UNAVAILABLE) }
            updateNotification("GOを開き、ユーザー補助と停止ボタンの表示を確認してください"); return
        }
        val session=ReaderAutomationStore(this)
        ++screenDetectionGeneration
        readerControl = control
        autoReading = true; automaticFrame = null
        captureGate.clear();previousScene=null;cpFrames.clear()
        // Keep MediaProjection sampling active while our own reader is invisible.
        shadowOverlayRoot?.visibility = android.view.View.INVISIBLE
        if (!showRunningStopOverlay("自動読取中…") { autoScan?.cancel() }) {
            endRunningReader(control)
            reportReaderStartFailure("停止ボタンを表示できないため開始を中止しました")
            return
        }
        var lastStopReason: ReaderAutoScan.StopReason? = null
        var lastStopSaved = 0
        val scan = ReaderAutoScan(main, object : ReaderAutoScan.Port {
            override fun restore() = previous
            override fun checkpoint(value: ReaderAutoScan.Checkpoint) = checkpoint.save(value)
            override fun saved(recordId:String) {
                if (automation) {
                    session.saved(recordId)
                    session.markHold(recordId, verified = true)
                }
            }
            override fun foreground() = projection != null && control.foreground()
            override fun frame() = automaticFrame
            override fun openAppraisal(result: (Boolean) -> Unit) = control.openAppraisal(result)
            override fun capture(recordId: String, result: (OverlayIvProcessor.Outcome) -> Unit) {
                requestOverlayCapture(AutoCapture(recordId, done = result))
            }
            override fun holdCurrent(expected: ReaderAutoScan.Frame, expectedCp: Int?,
                                     result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit) =
                control.holdCurrent(expectedCp, { after ->
                    automaticFrame?.takeIf {
                        it.at > after && SystemClock.elapsedRealtime() - it.at in 0..800 &&
                            (!it.appraisal || expected.signature.same(it.signature))
                    }?.appraisal
                }, result = result)
            override fun holdStatus(recordId: String, state: ReaderAutoScan.HoldState,
                                    result: com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result?): Boolean {
                if (result == null) runCatching {
                    readerDiagnostics.holdResult(state, null, com.example.pokemonivreader.overlayqueue.GoLearningTarget.PENDING)
                }
                if (!AutoIvRecords.markReaderHold(this@ScreenCaptureService, recordId, state.name,
                        result?.stage?.name, result?.reason?.name)) return false
                return !automation || session.markHold(recordId, verified = state == ReaderAutoScan.HoldState.TAGGED)
            }
            override fun swipeLeft(result: (Boolean) -> Unit) = control.swipeLeft(result)
            override fun hint(message: String) {
                updateNotification(message)
                updateRunningStopOverlay(message)
            }
            override fun stopped(stage:ReaderAutoScan.Stage,reason:ReaderAutoScan.StopReason,saved:Int,retries:Int) {
                lastStopReason = reason
                lastStopSaved = saved
                runCatching { readerDiagnostics.scanStopped(stage,reason,saved,retries) }
            }
        }) { message ->
            if (!endRunningReader(control)) return@ReaderAutoScan
            if (automation) session.pauseReading()
            if (hasStopped || !overlayVisible) return@ReaderAutoScan
            showScanResult(message, false)
            if(automation){
                // Only saved records in this batch are handed off; an unchanged display is
                // an end OR ambiguity, never proof that unread individuals were scanned.
                if(message.startsWith("左スワイプ後の移動なし")&&session.records().isNotEmpty())
                    ReaderWebTransfer.automate(this)
            }
            if (lastStopReason != ReaderAutoScan.StopReason.NO_MOVE && checkpoint.load() != null) {
                val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
                    .format(java.util.Date())
                val stopLog = "$ts / STOP / AUTO_SCAN / ${lastStopReason?.name ?: "UNKNOWN"} / 自動=$automation / 保存数=$lastStopSaved / $message"
                val popup = readerResumePopup()
                popup.showAutoScanResume(lastStopSaved, message, stopLog) {
                    startAutomaticReading(
                        automation = ReaderQuickMenuPopup.isAutoSelectionEnabled(this),
                        resume = true
                    )
                }
            }
        }
        autoScan = scan
        startWithCleanup(control, session.takeIf { automation }) {
            if (automation && !resume) session.beginReading()
            if (!resume) checkpoint.clear()
            suggestedSpeciesInSession.clear()
            scan.start()
        }
    }

    private fun handleDifficultSpeciesNotification(outcome: OverlayIvProcessor.Outcome) {
        if (boxReverseScan != null) return
        val species = outcome.speciesName?.trim()?.takeIf { it.isNotBlank() && it != "要確認" } ?: return
        val newlyAdded = if (outcome.cpMissing) BoxDifficultSpeciesStore.add(this, species) else false
        val isDifficult = newlyAdded || BoxDifficultSpeciesStore.contains(this, species)
        if (!isDifficult) return
        if (!suggestedSpeciesInSession.add(species.lowercase())) return
        showBoxReadSuggestionDialog(species, outcome.cpMissing)
    }

    private fun showBoxReadSuggestionDialog(speciesName: String, cpMissingNow: Boolean) {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        boxSuggestionDialog?.dismiss()
        val message = if (cpMissingNow) {
            "「$speciesName」は詳細画面でCPが読めませんでした（困難リストへ自動登録）。\nボックス一覧から「ボックスCP読み取り」に切り替えますか？"
        } else {
            "「$speciesName」はCP困難リストに登録されています。\nボックス一覧から「ボックスCP読み取り」に切り替えますか？"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("ボックスCP読み取りの提案")
            .setMessage(message)
            .setPositiveButton("読取を止めてボックスへ") { _, _ ->
                autoScan?.cancel()
                updateNotification("CP順のボックス一覧を開いて「⋯ → ボックスCP読み取り ←」を押してください")
            }
            .setNegativeButton("このまま続行", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
        boxSuggestionDialog = dialog
    }

    private fun showManageDifficultSpeciesDialog() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).roundToInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = android.widget.EditText(this).apply {
            hint = "ポケモン名を入力（例: プリン）"
            isSingleLine = true
        }
        val listText = TextView(this).apply {
            textSize = 13f
            setPadding(0, (8 * resources.displayMetrics.density).roundToInt(), 0, 0)
        }
        fun refreshList() {
            val items = BoxDifficultSpeciesStore.list(this)
            listText.text = if (items.isEmpty()) "登録済み: なし"
            else "登録済み (${items.size}件):\n" + items.joinToString("、")
        }
        refreshList()
        container.addView(input)
        container.addView(listText)

        val dialog = AlertDialog.Builder(this)
            .setTitle("CP困難ポケモン登録")
            .setView(container)
            .setPositiveButton("追加") { _, _ ->
                val name = input.text?.toString().orEmpty().trim()
                val msg = if (BoxDifficultSpeciesStore.add(this, name)) "「$name」を登録しました"
                else "登録できませんでした（空欄または登録済み）"
                updateNotification(msg)
            }
            .setNeutralButton("登録を1件削除") { _, _ ->
                val items = BoxDifficultSpeciesStore.list(this)
                if (items.isEmpty()) {
                    updateNotification("削除できる登録がありません")
                    return@setNeutralButton
                }
                val delDialog = AlertDialog.Builder(this)
                    .setTitle("削除するポケモンを選択")
                    .setItems(items.toTypedArray()) { _, idx ->
                        val target = items[idx]
                        if (BoxDifficultSpeciesStore.remove(this, target)) {
                            updateNotification("「$target」を削除しました")
                        }
                    }
                    .setNegativeButton("閉じる", null)
                    .create()
                delDialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                delDialog.show()
            }
            .setNegativeButton("閉じる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun startBoxReverseReading() =
        startBoxReverseReading(
            resumeState = null,
            appendToSession = false,
            candidatePlan = BoxReverseCheckpoint(this).load()?.toResumeState(),
        )

    private fun startBoxReverseReading(
        resumeState: BoxReverseAutoScan.ResumeState?,
        appendToSession: Boolean = false,
        candidatePlan: BoxReverseAutoScan.ResumeState? = null,
        expectedTotalCount: Int? = null,
    ) {
        if (GoTextInputAccessibilityService.isCatchTrialRunning()) {
            updateNotification("捕獲をオフにしてから読み取ってください")
            return
        }
        if (throwRecording != null || autoReading || projection == null || pipeline.size() != 0 || appraisalReview.isShowing) {
            val msg = "読取・確認が完了してからボックスCP読み取りを開始してください"
            updateNotification(msg)
            return
        }
        refreshPanel()
        if (panelCoordinates == null) {
            val msg = "先に評価パネルの範囲を設定してください"
            updateNotification(msg)
            return
        }
        val boxGrid = com.example.pokemonivreader.overlayqueue.GoButtonTemplateStore(this).loadBoxGrid()
        if ((resumeState == null || resumeState.collectingCps) && boxGrid == null) {
            updateNotification("先に「⋯ → ボタンを学習 → ボックス一覧の範囲を学習」を設定してください")
            return
        }
        val control = GoTextInputAccessibilityService.beginReaderAutomation {
            cancelRunningReader()
        }
        if (control == null) {
            val msg = "GOを開き、ユーザー補助と停止ボタンの表示を確認してください"
            updateNotification(msg)
            return
        }
        resumePopup?.dismiss()
        val automation = ReaderQuickMenuPopup.isAutoSelectionEnabled(this)
        val session = ReaderAutomationStore(this)
        val boxCheckpoint = BoxReverseCheckpoint(this)
        val initialScene = previousScene.takeIf { resumeState == null || resumeState.unboundedReverse }
        ++screenDetectionGeneration
        readerControl = control
        activeBoxGrid = boxGrid
        captureGate.clear(); previousScene = null; cpFrames.clear()
        automaticFrame = initialScene?.let { ReaderAutoScan.Frame(it, SystemClock.elapsedRealtime(), false) }
        autoReading = true
        shadowOverlayRoot?.visibility = android.view.View.INVISIBLE
        if (!showRunningStopOverlay("ボックスCP収集中…", onReturnToBox = { boxReverseScan?.requestBoxCollection() }) {
            boxReverseScan?.cancel()
        }) {
            endRunningReader(control)
            reportReaderStartFailure("停止ボタンを表示できないため開始を中止しました")
            return
        }
        if (resumeState == null && !appendToSession && candidatePlan == null) boxPurificationPreviews.clear()
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = projection != null && control.foreground()
            override fun frame() = automaticFrame
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) =
                requestBoxPage(allowRecovery = true, allowCached = true, result = result)

            override fun recaptureBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) =
                requestBoxPage(allowRecovery = false, allowCached = false, result = result)

            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) =
                requestBoxPage(allowRecovery = true, allowCached = true, cachedFallbackDelayMs = 350L, result = result)

            override fun resetCpList(): Boolean {
                if (!archiveAndClearBoxPlan(boxCheckpoint)) return false
                boxPurificationPreviews.clear()
                return true
            }

            override fun readCachedBoxPage(result: (BoxReverseAutoScan.BoxPageResult?) -> Unit) {
                val grid = boxGrid ?: return result(null)
                val (bitmap, frame) = cachedBoxFrame() ?: return result(null)
                try {
                    readCachedBitmap(bitmap, frame, grid, allowRecovery = false, result)
                } finally {
                    bitmap.recycle()
                }
            }

            private fun cachedBoxFrame(minCapturedAt: Long = 0L): Pair<Bitmap, ReaderAutoScan.Frame?>? = synchronized(boxBitmapLock) {
                lastBoxScreenBitmap?.takeIf {
                    !it.isRecycled &&
                        lastBoxScreenCapturedAt >= minCapturedAt &&
                        SystemClock.elapsedRealtime() - lastBoxScreenCapturedAt in 0..700
                }?.copy(Bitmap.Config.ARGB_8888, false)?.let { it to lastBoxBitmapFrame }
            }

            private fun pauseRunningBoxOverlaysForCapture(): (() -> Unit)? {
                val hiddenViews = listOfNotNull(runningStopRoot, runningStatusRoot)
                    .filter { it.isAttachedToWindow && it.visibility == View.VISIBLE }
                if (hiddenViews.isEmpty()) return null
                hiddenViews.forEach { it.visibility = View.INVISIBLE }
                var restored = false
                return {
                    if (!restored) {
                        restored = true
                        if (readerControl === control && !hasStopped) {
                            hiddenViews.forEach { view ->
                                if (view.isAttachedToWindow && (view === runningStopRoot || view === runningStatusRoot)) {
                                    view.visibility = View.VISIBLE
                                }
                            }
                            syncRunningStatusPosition()
                        }
                    }
                }
            }

            private fun readCachedBitmap(
                bitmap: Bitmap,
                frame: ReaderAutoScan.Frame?,
                grid: DoubleArray,
                allowRecovery: Boolean,
                result: (BoxReverseAutoScan.BoxPageResult) -> Unit,
            ) {
                readBoxPageFromDimensions(bitmap.width, bitmap.height, grid, allowRecovery, frame, "cached_projection", result) { l, t, w, h ->
                    Bitmap.createBitmap(bitmap, l, t, w, h).let {
                        if (it === bitmap) checkNotNull(it.copy(Bitmap.Config.ARGB_8888, false)) else it
                    }
                }
            }

            private fun requestBoxPage(
                allowRecovery: Boolean,
                allowCached: Boolean,
                cachedFallbackDelayMs: Long = 250L,
                result: (BoxReverseAutoScan.BoxPageResult) -> Unit,
            ) {
                val grid = boxGrid ?: run {
                    result(BoxReverseAutoScan.BoxPageResult(emptyList(), null))
                    return
                }
                val restore = pauseRunningBoxOverlaysForCapture()
                invalidateBoxCaptureWindow(settleMs = 110L)
                val hiddenAt = boxOverlayHiddenAt
                val minFrameAt = boxCaptureSettleUntil
                val failsafeRestore = Runnable { restore?.invoke() }
                if (restore != null) main.postDelayed(failsafeRestore, 700L)
                val delivered: (BoxReverseAutoScan.BoxPageResult) -> Unit = { page ->
                    main.removeCallbacks(failsafeRestore)
                    restore?.invoke()
                    if (readerControl === control) result(page)
                }
                val request = BoxPageRequest(grid, allowRecovery, minFrameAt = minFrameAt, callback = delivered)
                boxPageRequest.set(request)
                if (!allowCached) return
                main.postDelayed({
                    if (boxPageRequest.get() !== request) return@postDelayed
                    val (bitmap, frame) = cachedBoxFrame(minCapturedAt = hiddenAt + 25L) ?: return@postDelayed
                    try {
                        if (boxPageRequest.compareAndSet(request, null)) {
                            readCachedBitmap(bitmap, frame, grid, allowRecovery, delivered)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }, cachedFallbackDelayMs)
            }
            override fun canRepositionBox() = readerControl === control && control.canRepositionBox()
            override fun scrollBoxDown(result: (Boolean) -> Unit) = control.scrollBox(false, false, result)
            override fun scrollBox(up: Boolean, careful: Boolean, result: (Boolean) -> Unit) =
                control.scrollBox(up, careful, result)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = control.tapPoint(x, y, result)
            override fun boxSelection(marked: BoxGridSelection.Marked, after: Long): List<Pair<Float, Float>>? =
                synchronized(boxBitmapLock) {
                    val bitmap = lastBoxScreenBitmap
                    val grid = marked.grid
                    if (bitmap == null || bitmap.isRecycled || bitmap.width != grid.width ||
                        bitmap.height != grid.height || lastBoxScreenCapturedAt <= after ||
                        SystemClock.elapsedRealtime() - lastBoxScreenCapturedAt !in 0..700) null
                    else if (!BoxGridSelection.stillSameGrid(marked.labelInk,
                            BoxGridSelection.labelInk(grid, bitmap::getPixel))) null
                    else BoxGridSelection.marked(grid, bitmap::getPixel)
                }
            override fun openAppraisal(result: (Boolean) -> Unit) = control.openAppraisal(result)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                requestOverlayCapture(AutoCapture(recordId, cpOverride, done = result))
            }
            override fun captureDetail(frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                                       result: (OverlayIvProcessor.Outcome) -> Unit) {
                requestOverlayCapture(AutoCapture(recordId, cpOverride, frame, result))
            }
            override fun captureBoxDetail(frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                                          boxStatus: ShadowRecognizer.BoxEvidence?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                val generation = boxPurificationPreviews.generation
                requestOverlayCapture(AutoCapture(recordId, cpOverride, frame, { outcome ->
                    // This is display-only. Let the normal capture decision run unchanged.
                    runCatching {
                        if (readerControl === control && !hasStopped && outcome.added &&
                            (outcome.phase == OverlayIvProcessor.Phase.SAVED ||
                                outcome.phase == OverlayIvProcessor.Phase.REVIEW) && boxPurificationPreviewEnabled()
                        ) {
                            outcome.purificationPreview?.let { note ->
                                boxPurificationPreviews.recordProjection(
                                    generation, recordId, outcome.speciesName, note,
                                    sourceSpeciesId = outcome.purificationPreviewSourceSpeciesId,
                                )
                            }
                        }
                    }
                    result(outcome)
                }, boxStatus, boxReverseCapture = true))
            }
            override fun readOpenIndividualCp(result: (Int?) -> Unit) = control.readOpenIndividualCp(result)
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                val popup = readerResumePopup()
                if (!popup.showBoxCpGaps(review, result)) {
                    updateNotification("CP収集を保存しました。案内を表示できません。")
                    result(BoxReverseAutoScan.BoxCpDecision.Stop)
                }
            }
            override fun dismissBoxCpReview() {
                resumePopup?.dismiss()
                invalidateBoxCaptureWindow(settleMs = 110L)
            }
            override fun reviewDetail(
                request: BoxReverseAutoScan.DetailReviewRequest,
                result: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
            ) {
                boxDetailReviewHandle?.dismiss()
                boxDetailReviewHandle = VisualSampleOverlayDialog.showBoxDetailReview(
                    context = this@ScreenCaptureService,
                    request = request,
                    onDecision = result,
                )
            }
            override fun dismissDetailReview() {
                boxDetailReviewHandle?.dismiss()
                boxDetailReviewHandle = null
                invalidateBoxCaptureWindow(settleMs = 110L)
            }
            override fun showReturnToBox(available: Boolean) {
                runningBoxAction?.visibility = if (available) View.VISIBLE else View.GONE
            }
            override fun holdCurrent(
                expected: ReaderAutoScan.Frame,
                expectedCp: Int?,
                result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit,
            ) = control.holdCurrent(expectedCp, { after ->
                automaticFrame?.takeIf {
                    it.at > after && SystemClock.elapsedRealtime() - it.at in 0..800 &&
                        (!it.appraisal || expected.signature.same(it.signature))
                }?.appraisal
            }, remove = false, result = result)
            override fun unholdCurrent(
                expected: ReaderAutoScan.Frame,
                expectedCp: Int?,
                result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit,
            ) = control.holdCurrent(expectedCp, { after ->
                automaticFrame?.takeIf {
                    it.at > after && SystemClock.elapsedRealtime() - it.at in 0..800 &&
                        (!it.appraisal || expected.signature.same(it.signature))
                }?.appraisal
            }, remove = true, result = result)
            override fun holdStatus(
                recordId: String,
                state: ReaderAutoScan.HoldState,
                result: com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result?,
            ): Boolean {
                if (!AutoIvRecords.markReaderHold(this@ScreenCaptureService, recordId, state.name,
                        result?.stage?.name, result?.reason?.name)) return false
                return !automation || session.markHold(recordId, verified = state == ReaderAutoScan.HoldState.TAGGED)
            }
            override fun swipeRight(result: (Boolean) -> Unit) = control.swipeRight(result)
            override fun saved(recordId: String) {
                if (automation) {
                    session.saved(recordId)
                    session.markHold(recordId, verified = true)
                }
            }
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) {
                if (readerControl !== control) return
                boxCheckpoint.save(BoxReverseCheckpoint.State(
                    state.collectedCps, state.cpIndex, state.saved, state.lastTapPoint, state.lastSavedLabel,
                    state.collectingCps, state.collectionComplete, state.uncollectedPage, state.readSlots, state.pendingPage,
                    state.excludedSlots, state.slotStatuses, state.savedRecords,
                ))
            }
            override fun archiveCheckpoint(state: BoxReverseAutoScan.ResumeState): Boolean {
                return boxCheckpoint.archive(BoxReverseCheckpoint.State(
                    state.collectedCps, state.cpIndex, state.saved, state.lastTapPoint, state.lastSavedLabel,
                    state.collectingCps, state.collectionComplete, state.uncollectedPage, state.readSlots, state.pendingPage,
                    state.excludedSlots, state.slotStatuses, state.savedRecords,
                )).also { if (it) boxPurificationPreviews.clear() }
            }
            var completedReviewPlan: BoxReverseAutoScan.ResumeState? = null
            override fun archiveCompletedCheckpoint(state: BoxReverseAutoScan.ResumeState): Boolean {
                val ok = boxCheckpoint.saveCompletedReview(BoxReverseCheckpoint.State(
                    state.collectedCps, state.cpIndex, state.saved, state.lastTapPoint, state.lastSavedLabel,
                    state.collectingCps, state.collectionComplete, state.uncollectedPage, state.readSlots, state.pendingPage,
                    state.excludedSlots, state.slotStatuses, state.savedRecords,
                ))
                if (ok) completedReviewPlan = state
                return ok
            }
            override fun savedHistoryStatuses(links: Map<Int, BoxReverseAutoScan.SavedSlotRecord>): Map<Int, BoxSlotStatus> =
                AutoIvRecords.boxSavedStatuses(this@ScreenCaptureService, links.mapValues { (_, link) -> link.recordId to link.cp })
                    .mapValues { (_, state) ->
                        when (state) {
                            ShadowRecognizer.State.NORMAL_CONFIRMED -> BoxSlotStatus.NORMAL
                            ShadowRecognizer.State.SHADOW -> BoxSlotStatus.SHADOW
                            ShadowRecognizer.State.PURIFIED -> BoxSlotStatus.PURIFIED
                            else -> BoxSlotStatus.UNKNOWN
                        }
                    }
            override fun updateSavedStatus(record: BoxReverseAutoScan.SavedSlotRecord, status: BoxSlotStatus, manual: Boolean): Boolean =
                AutoIvRecords.updateBoxStatus(this@ScreenCaptureService, record.recordId, record.cp, when (status) {
                    BoxSlotStatus.NORMAL -> ShadowRecognizer.State.NORMAL_CONFIRMED
                    BoxSlotStatus.SHADOW -> ShadowRecognizer.State.SHADOW
                    BoxSlotStatus.PURIFIED -> ShadowRecognizer.State.PURIFIED
                    BoxSlotStatus.UNKNOWN -> ShadowRecognizer.State.UNKNOWN
                }, manual).also { if (it) boxPurificationPreviews.forget(record.recordId) }
            override fun clearCheckpoint() {
                check(boxCheckpoint.clear()) { "BOX checkpoint clear failed" }
                clearBoxReferenceCache()
            }
            override fun hint(message: String) {
                updateNotification(message)
                updateRunningStopOverlay(message)
            }
            var lastStage: BoxReverseAutoScan.Stage? = null
            var lastReason: BoxReverseAutoScan.StopReason? = null
            var lastSaved = 0
            var lastCollected = 0
            var lastSummary: BoxReverseAutoScan.ScanSummary? = null
            override fun stopped(stage: BoxReverseAutoScan.Stage, reason: BoxReverseAutoScan.StopReason, saved: Int, collectedCps: Int) {
                lastStage = stage
                lastReason = reason
                lastSaved = saved
                lastCollected = collectedCps
            }
            override fun finished(summary: BoxReverseAutoScan.ScanSummary) {
                lastSummary = summary
                if (summary.reason != BoxReverseAutoScan.StopReason.CP_RESET) {
                    boxCheckpoint.saveLastScanReport(summary.verificationReport)
                }
            }
            override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) {
                runCatching {
                    readerDiagnostics.recordBoxEvent(
                        ReaderDiagnostics.BoxEventInput(
                            attemptId = attempt.attemptId,
                            sessionId = attempt.sessionId,
                            kind = attempt.kind,
                            stage = attempt.stage.name,
                            reason = attempt.reason,
                            automatic = automation,
                            collected = attempt.collected,
                            missing = attempt.missing,
                            saved = attempt.saved,
                            nextIndex = attempt.nextIndex,
                            trace = attempt.trace,
                            failed = attempt.failed,
                            userStop = attempt.userStop,
                        )
                    )
                }
            }
            override fun latestBoxDiagnosticLog(): String? =
                runCatching { readerDiagnostics.latestRelatedBundleReport(boxCheckpoint.loadLastScanReport()) }.getOrNull()
            override fun openBoxLogs() {
                openUnifiedReaderAndBoxLogs()
            }
            fun formatStopLog(message: String, savedBox: BoxReverseCheckpoint.State?): String {
                val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
                    .format(java.util.Date())
                val progress = savedBox?.let { "残=${it.remaining}/${it.total} / 次=${it.nextTargetLabel()}" }
                    ?: "収集CP=$lastCollected"
                return "$ts / STOP / BOX_REVERSE / ${lastStage?.name ?: "?"} / ${lastReason?.name ?: "?"} / 自動=$automation / 保存数=$lastSaved / $progress / $message"
            }
        }
        val scan = BoxReverseAutoScan(main, port) { message, completed ->
                if (!endRunningReader(control)) return@BoxReverseAutoScan
                if (automation) session.pauseReading()
                if (hasStopped || !overlayVisible) return@BoxReverseAutoScan
                showScanResult(message, false)
                val handedOffToWeb = automation && completed && session.records().isNotEmpty()
                if (handedOffToWeb) {
                    ReaderWebTransfer.automate(this)
                }
                val summary = port.lastSummary
                val cpReport = summary?.verificationReport ?: boxCheckpoint.loadLastScanReport()
                val popup = readerResumePopup()
                if (summary?.reason == BoxReverseAutoScan.StopReason.CP_RESET) {
                    clearBoxReferenceCache()
                    updateNotification(message)
                } else if (completed) {
                    clearBoxReferenceCache()
                    if (!handedOffToWeb) {
                        val isUnbounded = resumeState?.unboundedReverse == true
                        popup.showBoxCompleted(
                            savedCount = summary?.savedCount ?: port.lastSaved,
                            collectedCount = summary?.collectedCount ?: port.lastCollected,
                            reasonDetail = summary?.reasonDetail ?: message,
                            cpReport = cpReport,
                            showContinueButton = !isUnbounded,
                            onReviewStatuses = port.completedReviewPlan?.let { plan ->
                                { if (archiveAndClearBoxPlan(boxCheckpoint)) startBoxReverseReading(plan) }
                            },
                            onContinueRemaining = {
                                startBoxReverseReading(
                                    BoxReverseAutoScan.ResumeState(
                                        collectedCps = emptyList(),
                                        cpIndex = -1,
                                        saved = summary?.savedCount ?: port.lastSaved,
                                        lastTapPoint = null,
                                        unboundedReverse = true,
                                    ),
                                    appendToSession = true,
                                )
                            }
                        )
                    }
                } else {
                    val savedBox = boxCheckpoint.load()
                    val bundleLog = runCatching { readerDiagnostics.latestRelatedBundleReport(cpReport) }.getOrNull()
                    val fallbackStop = port.formatStopLog(message, savedBox)
                    val stopLog = if (!bundleLog.isNullOrBlank()) "$fallbackStop\n\n$bundleLog" else fallbackStop
                    if (savedBox != null) {
                        popup.showBoxResume(
                            state = savedBox,
                            stopReasonText = summary?.reasonDetail ?: message,
                            stopLog = stopLog,
                            cpReport = cpReport,
                            onOpenLogs = { openUnifiedReaderAndBoxLogs() },
                            onResume = { resumeTarget -> startBoxReverseReading(resumeTarget.toResumeState()) },
                            onReset = { resetSavedBoxList(boxCheckpoint) },
                            onRestart = {
                                if (archiveAndClearBoxPlan(boxCheckpoint)) startBoxReverseReading(null)
                            },
                            onSkip = {
                                val current = boxCheckpoint.load() ?: return@showBoxResume null
                                val next = current.skipped()
                                if (next != null) {
                                    if (boxCheckpoint.save(next)) next else current
                                } else {
                                    if (archiveAndClearBoxPlan(boxCheckpoint)) null else current
                                }
                            }
                        )
                    } else {
                        popup.showStopLogOnly(
                            title = "ボックス読取 停止",
                            message = message,
                            stopLog = stopLog,
                            cpReport = cpReport,
                            onOpenLogs = { openUnifiedReaderAndBoxLogs() },
                        )
                    }
                }
        }
        boxReverseScan = scan
        startWithCleanup(control, session.takeIf { automation }) {
            if (automation && resumeState == null && !appendToSession) session.beginReading()
            scan.start(resumeState, candidatePlan, expectedTotalCount)
        }
    }

    private fun openUnifiedReaderAndBoxLogs() {
        val lastReport = BoxReverseCheckpoint(this).loadLastScanReport()
        DiagnosticLogDialog.showReaderAndBoxLogs(
            context = this,
            diagnostics = readerDiagnostics,
            lastScanReport = lastReport,
        ) {
            startActivity(
                Intent(this, ReaderDiagnosticExportActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun boxReferenceDir(): File = File(cacheDir, "box_cp_refs")

    private fun clearBoxReferenceCache() {
        runCatching {
            boxReferenceDir().listFiles()?.forEach { it.delete() }
        }
    }

    private fun saveBoxReferenceSnapshot(
        scanBitmap: Bitmap,
        gridLeft: Int,
        gridWidth: Int,
        gridHeight: Int,
        rows: List<BoxGridCpReader.BoxRow>,
    ): BoxReverseAutoScan.BoxReferenceSnapshot? {
        if (rows.isEmpty() || gridWidth < 30 || gridHeight < 30 || scanBitmap.isRecycled) return null
        return runCatching {
            val dir = boxReferenceDir().apply { mkdirs() }
            val existing = dir.listFiles()?.sortedBy { it.lastModified() } ?: emptyList()
            if (existing.size >= 12) existing.take(existing.size - 11).forEach { it.delete() }
            val crop = Bitmap.createBitmap(scanBitmap, gridLeft, 0, gridWidth, gridHeight.coerceAtMost(scanBitmap.height))
            val targetWidth = min(540, gridWidth)
            val targetHeight = max(1, (crop.height.toFloat() * targetWidth / crop.width).roundToInt())
            val scaled = if (targetWidth < crop.width) {
                Bitmap.createScaledBitmap(crop, targetWidth, targetHeight, true).also { crop.recycle() }
            } else crop
            val nowMs = System.currentTimeMillis()
            val file = File(dir, "box_ref_${nowMs}_${System.nanoTime() and 0xffff}.jpg")
            try {
                FileOutputStream(file).use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
                }
            } finally {
                scaled.recycle()
            }
            val columnWidth = gridWidth / 3f
            val labelRadius = (columnWidth * .125f).coerceAtLeast(8f)
            val slotTargetRects = mutableMapOf<Pair<Int, Int>, FloatArray>()
            val slotLabelRects = mutableMapOf<Pair<Int, Int>, FloatArray>()
            val gh = gridHeight.coerceAtLeast(1).toFloat()
            val gw = gridWidth.coerceAtLeast(1).toFloat()
            for (r in rows.indices) {
                val cy = rows[r].centerY.toFloat()
                val top = ((cy - labelRadius) / gh).coerceIn(0f, 0.98f)
                val labelBottom = ((cy + labelRadius) / gh).coerceIn(top + 0.02f, 1f)
                val cardBottom = ((cy + columnWidth * 0.78f) / gh).coerceIn(labelBottom, 1f)
                for (c in 0..2) {
                    val left = (BoxGridCpReader.columnEdge(c, gridWidth) / gw).coerceIn(0f, 0.98f)
                    val right = (BoxGridCpReader.columnEdge(c + 1, gridWidth) / gw).coerceIn(left + 0.02f, 1f)
                    slotTargetRects[r to c] = floatArrayOf(left, top, right, cardBottom)
                    slotLabelRects[r to c] = floatArrayOf(left, top, right, labelBottom)
                }
            }
            BoxReverseAutoScan.BoxReferenceSnapshot(file.absolutePath, nowMs, slotTargetRects, slotLabelRects)
        }.getOrNull()
    }

    private fun readBoxPageFromDimensions(
        width: Int,
        height: Int,
        gridCoords: DoubleArray,
        allowRecovery: Boolean,
        frame: ReaderAutoScan.Frame?,
        captureSource: String,
        callback: (BoxReverseAutoScan.BoxPageResult) -> Unit,
        cropFactory: (Int, Int, Int, Int) -> Bitmap,
    ) {
        val l = (min(gridCoords[0], gridCoords[2]) * width).roundToInt().coerceIn(0, width - 1)
        val r = (max(gridCoords[0], gridCoords[2]) * width).roundToInt().coerceIn(l + 1, width)
        val t = (min(gridCoords[1], gridCoords[3]) * height).roundToInt().coerceIn(0, height - 1)
        val b = (max(gridCoords[1], gridCoords[3]) * height).roundToInt().coerceIn(t + 1, height)
        val topPad = (height * 0.02f).roundToInt()
        val bottomPad = (height * 0.04f).roundToInt()
        val ocrTop = (t - topPad).coerceIn(0, height - 1)
        val ocrBottom = (b + bottomPad).coerceIn(ocrTop + 1, height)
        val ocrBounds = android.graphics.Rect(l, ocrTop, r, ocrBottom)
        @Suppress("DEPRECATION")
        val display = Point().also {
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(it)
        }
        val obscured = if (display.x > 0 && display.y > 0) {
            val sx = width.toFloat() / display.x
            val sy = height.toFloat() / display.y
            val readerWindows = listOfNotNull(runningStopRoot, runningStatusRoot).mapNotNull { screenBoundsOf(it, null) }
            (GoTextInputAccessibilityService.activeForeignPipBounds() + readerWindows)
                .map { Rect((it.left * sx).toInt() - l, (it.top * sy).toInt() - ocrTop,
                    (it.right * sx).roundToInt() - l, (it.bottom * sy).roundToInt() - ocrTop) }
        } else emptyList()
        val scanBitmap = cropFactory(0, ocrTop, width, height - ocrTop)
        BoxGridCpReader.readLines(scanBitmap) { rawLines ->
            val positioned = BoxGridCpReader.positionCpLines(rawLines)
            val cropGrid = Rect(l, 0, r, ocrBounds.height())
            val gridLines = BoxGridCpReader.linesInGrid(positioned, cropGrid)
            val elements = BoxGridCpReader.extractElementsFromLines(gridLines, ocrBounds.width(), ocrBounds.height())
            val recognizedRows = BoxGridCpReader.extractRowsFromElements(elements, ocrBounds.width(), ocrBounds.height())
            val rawSpans = rawLines.map(BoxGridCpReader::cpSpanCount)
            val columnCounts = (0..2).joinToString("/") { column ->
                val assigned = elements.count { BoxGridCpReader.columnAt(it.centerX, ocrBounds.width()) == column }
                val kept = recognizedRows.count { it.cps[column] != null }
                "$assigned:$kept"
            }
            val positionedCp = positioned.filter { BoxGridCpReader.cpSpanCount(it) > 0 }
            val inGridBand = positionedCp.filter { it.centerY in cropGrid.top until cropGrid.bottom }
            val leftExcluded = inGridBand.count { it.centerX < cropGrid.left }
            val rightExcluded = inGridBand.count { it.centerX >= cropGrid.right }
            val diagnostics = "source=$captureSource frame=${width}x$height ocr=[0,$ocrTop,$width,$height) " +
                "grid=[$l,$ocrTop,$r,$ocrBottom) lines=${rawLines.size} cpSpans=${rawSpans.sum()} " +
                "mergedLines=${rawSpans.count { it > 1 }} positioned=${positionedCp.size} " +
                "outside(L/R/Y)=$leftExcluded/$rightExcluded/${positionedCp.size - inGridBand.size} " +
                "columnsAssigned:Kept(L/M/R)=$columnCounts"
            val buttonTop = ((height * .84f).roundToInt() - ocrTop).coerceAtLeast(0)
            val rows = BoxGridCpReader.withOccupiedSlots(
                recognizedRows, gridLines, r - l, ocrBottom - ocrTop, obscured, bottomButtonZoneY = buttonTop,
            ) { x, y -> scanBitmap.getPixel(l + x, y) }
            val occupancy = rows.lastOrNull()?.occupancy?.joinToString("/") { it.name } ?: "unknown"
            val fullLines = rawLines.map { line ->
                BoxGridCpReader.RecognizedLine(
                    line.text,
                    line.left,
                    ocrTop + line.top,
                    line.right,
                    ocrTop + line.bottom,
                )
            }
            val grid = BoxGridSelection.grid(width, height, ocrBounds, recognizedRows)
            val selection = if (scanBitmap.isRecycled) null else {
                BoxGridSelection.detectMarked(grid, fullLines) { x, y ->
                    scanBitmap.getPixel(x, y - ocrTop)
                }
            }
            val refSnapshot = saveBoxReferenceSnapshot(scanBitmap, l, r - l, ocrBottom - ocrTop, rows)
            fun pageResult(
                resultRows: List<BoxGridCpReader.BoxRow>,
                details: List<String> = listOf(diagnostics, "lastRowOccupancy=$occupancy"),
            ): BoxReverseAutoScan.BoxPageResult {
                fun clamp(point: Pair<Float, Float>?): Pair<Float, Float>? = point?.let { (tx, ty) ->
                    tx to ty.coerceIn(t + 10f, (b + topPad).coerceAtMost(height - 10).toFloat())
                }
                val gridWidth = r - l
                val visibleGrid = Rect(0, t - ocrTop, gridWidth, minOf(b - ocrTop, buttonTop))
                val badgeReasons = mutableMapOf<BoxGridCpReader.Slot, BoxStatusBadge.Reason>()
                val badgeScores = mutableListOf<String>()
                val statuses = BoxSlotStatus.observe(resultRows) { slot ->
                    val detected = BoxStatusBadge.detectWithReason(
                        BoxGridCpReader.columnEdge(slot.column, gridWidth),
                        BoxGridCpReader.columnEdge(slot.column + 1, gridWidth),
                        resultRows[slot.row].centerY, visibleGrid, obscured,
                    ) { x, y -> scanBitmap.getPixel(l + x, y) }
                    badgeReasons[slot] = detected.reason
                    val shadowScore = detected.shadowScore?.let { (it * 100).roundToInt().toString() } ?: "-"
                    val purifiedScore = detected.purifiedScore?.let { (it * 100).roundToInt().toString() } ?: "-"
                    badgeScores += "${slot.row + 1}:${slot.column + 1}=$shadowScore/$purifiedScore:${detected.engine}"
                    detected.evidence
                }
                val badgeTrace = "box_badges slots=${statuses.size} " +
                    "shadow=${statuses.values.count { it.badge() == ShadowRecognizer.BoxEvidence.SHADOW }} " +
                    "purified=${statuses.values.count { it.badge() == ShadowRecognizer.BoxEvidence.PURIFIED }} " +
                    "conflict=${statuses.values.count { it.badge() == ShadowRecognizer.BoxEvidence.CONFLICT }} " +
                    "none=${statuses.values.count { it.badge() == null }}"
                val badgeFailures = badgeReasons.entries.filter { it.value != BoxStatusBadge.Reason.DETECTED }
                    .joinToString(" ") { (slot, reason) -> "${slot.row + 1}:${slot.column + 1}=${reason.name}" }
                return BoxReverseAutoScan.BoxPageResult(
                    resultRows, clamp(BoxGridCpReader.lastCardTapPoint(resultRows, ocrBounds)), selection,
                    cardTapPoint = { row, column -> resultRows.getOrNull(row)?.let {
                        clamp(BoxGridCpReader.cardTapPoint(it, column, ocrBounds))
                    } },
                    rowTolerance = ((r - l) * .025f).roundToInt().coerceAtLeast(3),
                    frame = frame,
                    diagnostics = details + badgeTrace + "box_badge_unobserved(pageRow:column)=$badgeFailures" +
                        badgeScores.chunked(4).map { "box_badge_scores(S/R) " + it.joinToString(" ") },
                    referenceSnapshot = refSnapshot,
                    bottomButtonZoneY = buttonTop,
                    statuses = statuses,
                )
            }
            main.post {
                var recoveryStarted = false
                val page = pageResult(rows)
                try {
                    if (!allowRecovery) callback(page)
                    else callback(page.copy(recover = { slots, completed ->
                        recoveryStarted = true
                        val recovery = mutableListOf<String>()
                        BoxGridCpReader.recoverSlots(scanBitmap, l, r - l, ocrBottom - ocrTop, rows, slots,
                            report = { recovery.add(it) }) {
                            val recovered = try {
                                pageResult(it, recovery)
                            } finally {
                                scanBitmap.recycle()
                            }
                            completed(recovered)
                        }
                    }))
                } finally {
                    if (!recoveryStarted) scanBitmap.recycle()
                }
            }
        }
    }

    private fun overlayOverlapsCrop(): Boolean {
        val bubble = shadowOverlayRoot ?: return false
        val frameReader = reader ?: return false
        val raw = getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
            .getString("crop_template_v1", null) ?: return false
        val config = try { JSONObject(raw) } catch (_: Exception) { return false }
        val x1 = config.optDouble("x1", Double.NaN)
        val x2 = config.optDouble("x2", Double.NaN)
        val y1 = config.optDouble("y1", Double.NaN)
        val y2 = config.optDouble("y2", Double.NaN)
        if (listOf(x1, x2, y1, y2).any { !it.isFinite() || it !in 0.0..1.0 }) return false
        val panel = Rect(
            (min(x1, x2) * frameReader.width).roundToInt(),
            (min(y1, y2) * frameReader.height).roundToInt(),
            (max(x1, x2) * frameReader.width).roundToInt(),
            (max(y1, y2) * frameReader.height).roundToInt()
        )
        val xy = IntArray(2)
        bubble.getLocationOnScreen(xy)
        val margin = (12 * resources.displayMetrics.density).roundToInt()
        val button = Rect(xy[0] - margin, xy[1] - margin,
            xy[0] + bubble.width + margin, xy[1] + bubble.height + margin)
        val protected=listOf(panel, Rect((.18*frameReader.width).toInt(),(.02*frameReader.height).toInt(),(.82*frameReader.width).toInt(),(.22*frameReader.height).toInt()),
            Rect((.02*frameReader.width).toInt(),(.89*frameReader.height).toInt(),(.98*frameReader.width).toInt(),frameReader.height),
            Rect((.30*frameReader.width).toInt(),(.50*frameReader.height).toInt(),(.70*frameReader.width).toInt(),(.62*frameReader.height).toInt()),
            Rect((.80*frameReader.width).toInt(),(.40*frameReader.height).toInt(),(.94*frameReader.width).toInt(),(.47*frameReader.height).toInt()),
            Rect((.04*frameReader.width).toInt(),(.72*frameReader.height).toInt(),(.47*frameReader.width).toInt(),(.83*frameReader.height).toInt()),
            Rect((.14*frameReader.width).toInt(),(.12*frameReader.height).toInt(),(.82*frameReader.width).toInt(),(.35*frameReader.height).toInt()))
        return protected.any { Rect.intersects(it,button) }
    }

    private fun showScanResult(outcome: OverlayIvProcessor.Outcome, elapsedMs: Long) {
        overlay?.let { button ->
            val status=when(outcome.phase) {
                OverlayIvProcessor.Phase.SNAPSHOT -> "画像確保・解析中"
                OverlayIvProcessor.Phase.CP_READY -> if(outcome.displayCp==null) "CPを追加確認中" else "CP認識・解析中"
                OverlayIvProcessor.Phase.SAVED -> "保存済み"
                OverlayIvProcessor.Phase.REVIEW -> "要確認・再読取"
                OverlayIvProcessor.Phase.FAILED -> outcome.text.take(22)
            }
            val badge = OverlayEligibilityBadge.status(outcome.eligibilityVerdict, outcome.phase == OverlayIvProcessor.Phase.SAVED)
            val label = SpannableStringBuilder("CP ${outcome.displayCp ?: "—"}\nIV ${outcome.displayIv ?: "—"}\n")
            val start = label.length
            label.append(badge?.label ?: status)
            badge?.color?.let { label.setSpan(ForegroundColorSpan(it), start, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            button.text = label
            button.textSize=11f
            button.contentDescription=button.text.toString()+"。"+(badge?.description?.plus("。") ?: "")+outcome.text
        }
        refreshReviewBadge()
        if(outcome.phase!=OverlayIvProcessor.Phase.SNAPSHOT && outcome.phase!=OverlayIvProcessor.Phase.CP_READY)
            updateNotification("${outcome.text} (${elapsedMs}ms)")
    }

    /** Resolve CP and/or form sequentially against the same immutable record. */
    private fun reviewInAppraisal(outcome: OverlayIvProcessor.Outcome) {
        var generation = reviewGeneration
        var saving = false
        fun complete() {
            OverlayIvProcessor.worker.execute {
                val row=AutoIvRecords.load(this).firstOrNull { it.recordId==outcome.recordId }
                main.post {
                    if(hasStopped || !overlayVisible || generation!=reviewGeneration) return@post
                    appraisalReview.dismiss()
                    if(row!=null) showScanResult(OverlayIvProcessor.Outcome(
                        "${row.source} CP${row.cp} / ${row.targets.joinToString("、")}", row.ready,
                        row.iv, row.cp.takeIf { it>0 }, if(row.ready && row.shadow != ShadowRecognizer.State.UNKNOWN && row.genderPending.isEmpty()) OverlayIvProcessor.Phase.SAVED else OverlayIvProcessor.Phase.REVIEW),0L)
                }
            }
        }
        fun chooseForm() {
            if(outcome.formCandidates.isEmpty()) { complete(); return }
            appraisalReview.show("姿を選んでください", "IV ${outcome.displayIv.orEmpty()}・評価画面の個体を確認してください",
                outcome.formCandidates.map { (id,name) -> name to {
                    if(!saving) {
                    saving = true
                    OverlayIvProcessor.worker.execute {
                        val row=AutoIvRecords.load(this).firstOrNull { it.recordId==outcome.recordId }
                        if(row!=null) AutoIvRecords.selectForm(this,row,id)
                        val saved=AutoIvRecords.load(this).firstOrNull { it.recordId==outcome.recordId }?.manualFormId==id
                        main.post {
                            if(!hasStopped && appraisalReview.isShowing && generation==reviewGeneration) {
                                saving = false
                                if(saved) complete() else appraisalReview.showError("姿を保存できませんでした。再選択するか、今は決めないで閉じてください")
                            }
                        }
                    }
                    }
                } })
            generation = reviewGeneration
        }
        if(outcome.displayCp!=null) { chooseForm(); return }
        fun chooseCp(cp:Int) {
            if(saving) return
            saving = true
            OverlayIvProcessor.worker.execute {
                val saved=AutoIvRecords.selectCp(this,outcome.recordId,cp)
                main.post {
                    if(!hasStopped && appraisalReview.isShowing && generation==reviewGeneration) {
                        saving = false
                        if(saved) chooseForm() else appraisalReview.showError("CPを保存できませんでした。再選択するか、今は決めないで閉じてください")
                    }
                }
            }
        }
        appraisalReview.show("CPを確認してください",
            "IV ${outcome.displayIv.orEmpty()}。複数フレームを比較しました。読めない場合は、今は決めない→光が動いてから再読取できます。",
            outcome.cpCandidates.map { cp -> "CP $cp" to { chooseCp(cp) } }, ::chooseCp)
        generation = reviewGeneration
    }

    private fun refreshReviewBadge() {
        overlay?.let { button ->
            button.text = OverlayEligibilityBadge.withReviewCount(button.text, reviewCount)
        }
    }

    private fun showScanResult(message: String, added: Boolean) {
        showScanResult(OverlayIvProcessor.Outcome(message, added),
            SystemClock.elapsedRealtime() - scanStartedAt)
    }

    private var runningWindows: ReaderWindowPair? = null
    private var runningStopRoot: View? = null
    private var runningStatusRoot: View? = null
    private var runningStopParams: WindowManager.LayoutParams? = null
    private var runningStatusParams: WindowManager.LayoutParams? = null
    private var runningBoxAction: TextView? = null

    private fun maxObscuringOpacityForTouch(): Float? = if (Build.VERSION.SDK_INT >= 31) {
        getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: 0.8f
    } else null

    private fun showRunningStopOverlay(
        initialText: String,
        onReturnToBox: (() -> Unit)? = null,
        onStop: () -> Unit,
    ): Boolean {
        dismissRunningStopOverlay()
        if (!Settings.canDrawOverlays(this)) return false
        val manager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val density = resources.displayMetrics.density
        val x = (12 * density).toInt()
        val y = (36 * density).toInt()
        val controls = ReaderRunningControls(this, initialText, onReturnToBox, onStop, separateStatusWindow = true)
        controls.status.visibility = if (initialText.isBlank()) View.GONE else View.VISIBLE
        val actionParams = com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement.touchableLayoutParams(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            x,
            y,
        )
        val statusParams = com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement.passthroughLayoutParams(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            x,
            y + (52 * density).toInt(),
            maxObscuringOpacity = maxObscuringOpacityForTouch(),
        )
        val windows = runningWindows ?: ReaderWindowPair(manager).also { runningWindows = it }
        if (!windows.open(controls.actionsView, actionParams, controls.status, statusParams)) return false
        runningStopOverlay = controls.status
        runningBoxAction = controls.box
        runningStopRoot = controls.actionsView
        runningStatusRoot = controls.status
        runningStopParams = actionParams
        runningStatusParams = statusParams
        controls.actionsView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncRunningStatusPosition() }
        controls.status.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncRunningStatusPosition() }
        ReaderStopOverlayBridge.register(::avoidReaderStopOverlap)
        syncRunningStatusPosition()
        return true
    }

    private fun screenBoundsOf(v: View?, params: WindowManager.LayoutParams?): Rect? {
        if (v == null || !v.isShown || v.width <= 0 || v.height <= 0) return null
        if (params != null && params.gravity == (Gravity.TOP or Gravity.START)) {
            return Rect(params.x, params.y, params.x + v.width, params.y + v.height)
        }
        val xy = IntArray(2)
        v.getLocationOnScreen(xy)
        return Rect(xy[0], xy[1], xy[0] + v.width, xy[1] + v.height)
    }

    private fun syncRunningStatusPosition() {
        val actions = runningStopRoot ?: return
        val status = runningStatusRoot ?: return
        val aParams = runningStopParams ?: return
        val sParams = runningStatusParams ?: return
        if (!status.isAttachedToWindow || status.visibility != View.VISIBLE) return
        val manager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val density = resources.displayMetrics.density
        val anchor = screenBoundsOf(actions, aParams) ?: Rect(
            aParams.x,
            aParams.y,
            aParams.x + actions.measuredWidth.coerceAtLeast((56 * density).toInt()),
            aParams.y + actions.measuredHeight.coerceAtLeast((48 * density).toInt()),
        )
        val metrics = resources.displayMetrics
        val statusW = (status.width.takeIf { it > 0 } ?: status.measuredWidth).coerceAtLeast(1)
        val statusH = (status.height.takeIf { it > 0 } ?: status.measuredHeight).coerceAtLeast(1)
        val (nx, ny) = com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement.statusOffsetBelowOrAbove(
            anchorRect = anchor,
            statusWidth = statusW,
            statusHeight = statusH,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            gapPx = (4 * density).toInt(),
            marginPx = (8 * density).toInt(),
        )
        if (sParams.x != nx || sParams.y != ny) {
            sParams.x = nx
            sParams.y = ny
            runCatching { manager.updateViewLayout(status, sParams) }
        }
    }

    private fun avoidReaderStopOverlap(target: Rect, blockedRegions: List<Rect>): Boolean? {
        val actions = runningStopRoot ?: return false
        val params = runningStopParams ?: return false
        val current = screenBoundsOf(actions, params) ?: return false
        if (!Rect.intersects(current, target)) return false
        val manager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
        val density = resources.displayMetrics.density
        val metrics = resources.displayMetrics
        val nextOrigin = com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement.chooseNonOverlappingActionOrigin(
            currentRect = current,
            buttonWidth = actions.width.coerceAtLeast(1),
            buttonHeight = actions.height.coerceAtLeast(1),
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            defaultX = (12 * density).toInt(),
            defaultY = (36 * density).toInt(),
            marginPx = (10 * density).toInt(),
            avoidTargets = listOf(target),
            blockedRegions = blockedRegions,
        ) ?: return null
        if (nextOrigin.first == params.x && nextOrigin.second == params.y) {
            return if (Rect.intersects(current, target)) null else false
        }
        params.x = nextOrigin.first
        params.y = nextOrigin.second
        runCatching { manager.updateViewLayout(actions, params) }
        syncRunningStatusPosition()
        return true
    }

    private fun updateRunningStopOverlay(text: String) {
        val pill = runningStopOverlay ?: return
        main.post {
            if (runningStopOverlay === pill) {
                pill.text = text
                pill.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
                syncRunningStatusPosition()
            }
        }
    }

    private fun dismissRunningStopOverlay() {
        ReaderStopOverlayBridge.register(null)
        runningBoxAction = null
        runningStopRoot = null
        runningStatusRoot = null
        runningStopParams = null
        runningStatusParams = null
        runningStopOverlay = null
        runningWindows?.close()
    }

    private fun endRunningReader(control: GoTextInputAccessibilityService.ReaderControl): Boolean {
        if (readerControl !== control) return false
        readerControl = null
        autoReading = false
        autoScan = null
        boxReverseScan = null
        automaticFrame = null
        activeBoxGrid = null
        boxPageRequest.set(null)
        synchronized(boxBitmapLock) {
            lastBoxScreenBitmap?.recycle()
            lastBoxScreenBitmap = null
            lastBoxBitmapFrame = null
            lastBoxScreenCapturedAt = 0L
        }
        captureGate.clear()
        previousScene = null
        cpFrames.clear()
        synchronized(this) {
            val id = activeCaptureId
            if (id != 0L && automaticCaptures.containsKey(id)) {
                val awaitingFrame = capturePending.get()
                releaseCapture(id)
                // An image already handed to analysis can still finish saving.
                if (awaitingFrame) pipeline.finish(id)
            }
            automaticCaptures.clear()
        }
        dismissRunningStopOverlay()
        if (overlayVisible) shadowOverlayRoot?.visibility = View.VISIBLE
        runCatching { control.close() }.onFailure {
            android.util.Log.w("ScreenCaptureService", "reader release: ${it.javaClass.simpleName}")
        }
        resumePopup?.dismiss()
        boxDetailReviewHandle?.dismiss()
        boxDetailReviewHandle = null
        return true
    }

    private fun cancelRunningReader() {
        val control = readerControl ?: return
        try {
            autoScan?.cancel()
            boxReverseScan?.cancel()
        } finally {
            endRunningReader(control)
        }
    }

    private inline fun startWithCleanup(
        control: GoTextInputAccessibilityService.ReaderControl,
        session: ReaderAutomationStore?,
        start: () -> Unit,
    ) {
        try {
            start()
        } catch (error: RuntimeException) {
            android.util.Log.w("ScreenCaptureService", "reader start: ${error.javaClass.simpleName}")
            runCatching { cancelRunningReader() }
            session?.pauseReading()
            resumePopup?.dismiss()
            reportReaderStartFailure("読み取りの開始に失敗しました")
        }
    }

    private fun reportReaderStartFailure(message: String) {
        updateNotification(message)
    }

    private fun removeOverlay() {
        overlayVisible = false
        shadowOverlayRoot?.visibility = View.GONE
        ++screenDetectionGeneration
        ReaderOverlayVisibility.register(null)
        learningRequestGeneration++
        learningPopup?.dismiss(); learningPopup = null
        learningDialog?.dismiss(); learningDialog = null
        cancelLiveThrow()
        throwDialog?.dismiss()
        clearRecordedThrow()
        GoTextInputAccessibilityService.stopCatchTrial()
        runCatching { cancelRunningReader() }.onFailure {
            android.util.Log.w("ScreenCaptureService", "reader cancel: ${it.javaClass.simpleName}")
        }
        dismissRunningStopOverlay()
        resumePopup?.dismiss()
        boxDetailReviewHandle?.dismiss(); boxDetailReviewHandle = null
        boxSuggestionDialog?.dismiss(); boxSuggestionDialog = null
        overlayLayout?.let { readerPosition = it.x to it.y }
        readerQuickMenu?.destroy()
        readerQuickMenu = null
        appraisalReview.dismiss()
        cpFrames.clear()
        captureGate.clear()
        shadowBurst.reset()
        previousScene=null
        lastObservedAt=0L
        shadowOverlayRoot?.let { view ->
            val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            try {
                manager.removeViewImmediate(view)
            } catch (_: RuntimeException) {
                runCatching { manager.removeView(view) }
            }
        }
        shadowOverlayRoot = null
        overlay = null
        overlayLayout = null
    }

    private fun saveCapture(image: Image) {
        val plane = image.planes.firstOrNull() ?: return
        if (plane.pixelStride != 4 || plane.rowStride % 4 != 0) {
            throw IllegalStateException("Unsupported image stride")
        }
        val width = image.width
        val height = image.height
        val rowSize = width * 4
        require(plane.rowStride >= rowSize) { "Invalid row stride" }
        // ImageReader buffers may omit padding on the LAST row. Copy only real
        // pixels row-by-row to avoid BufferUnderflowException on some devices.
        val packed = ByteBuffer.allocateDirect(rowSize * height)
        val source = plane.buffer
        val line = ByteArray(rowSize)
        for (y in 0 until height) {
            source.position(y * plane.rowStride)
            source.get(line)
            packed.put(line)
        }
        packed.flip()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.copyPixelsFromBuffer(packed)
            val dir = File(filesDir, CAPTURE_DIR).apply { mkdirs() }
            val name = "capture_${System.currentTimeMillis()}_${SystemClock.uptimeMillis()}.png"
            val destination = File(dir, name)
            try {
                FileOutputStream(destination).use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw IllegalStateException("PNG encode failed")
                    }
                }
            } catch (e: Exception) {
                destination.delete()
                throw e
            }
            trimCaptureFiles(dir)
            captureCount++
            main.post { updateNotification("${captureCount}枚撮影済み。アプリへ戻って読み込めます") }
        } finally {
            bitmap.recycle()
        }
    }

    private fun trimCaptureFiles(dir: File) {
        dir.listFiles { file -> file.isFile && file.name.endsWith(".png") }
            ?.sortedBy { it.name }
            ?.dropLast(MAX_CAPTURES)
            ?.forEach { it.delete() }
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "個体値画面の撮影", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, ScreenCaptureService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(
            this, 101, Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("PokemonIVReader：画面取得中")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_camera, "2秒後に撮影", serviceAction(ACTION_CAPTURE, 102))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "共有を終了", serviceAction(ACTION_STOP, 103))
            .build()
    }

    private fun updateNotification(message: String) {
        if (!hasStopped) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, notification(message))
        }
    }

    private fun closeProjection(stopProjection: Boolean) {
        if (hasStopped) return
        hasStopped = true
        isSessionActive=false
        teachingFrame.getAndSet(null)?.result?.invoke(null)
        pipeline.clear()
        activeCaptureId=0L
        captureGate.clear()
        capturePending.set(false)
        shadowBurst.reset()
        main.removeCallbacks(scanTimeout)
        scanInProgress.set(false)
        captureByOverlay = false
        scheduled = false
        removeOverlay()

        // Take ownership of the old resources before an async callback can
        // arrive. The callback is delivered on captureThread, not the UI thread.
        val oldReader = reader
        reader = null
        val oldDisplay = virtualDisplay
        virtualDisplay = null
        val oldThread = captureThread
        captureThread = null
        val oldProjection = projection
        projection = null

        // Stop scheduling new frame callbacks and stop the image producer.
        // Do NOT close ImageReader here while its worker callback may still
        // hold an Image or access a native buffer.
        try { oldReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { oldDisplay?.release() } catch (_: Exception) {}

        if (oldThread != null) {
            val posted = try {
                Handler(oldThread.looper).post {
                    // Runs on the same thread as OnImageAvailableListener.
                    // All previously queued frame callbacks can finish first.
                    try { oldReader?.close() } catch (_: Exception) {}
                    oldThread.quitSafely()
                }
            } catch (_: Exception) {
                false
            }
            if (!posted) {
                try { oldReader?.close() } catch (_: Exception) {}
                oldThread.quitSafely()
            }
        } else {
            try { oldReader?.close() } catch (_: Exception) {}
        }

        if (oldProjection != null) {
            if (stopProjection) {
                try { oldProjection.stop() } catch (_: Exception) {}
            }
            try { oldProjection.unregisterCallback(projectionCallback) } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        closeProjection(stopProjection = true)
        resumePopup?.dismiss()
        resumePopup = null
        boxDetailReviewHandle?.dismiss()
        boxDetailReviewHandle = null
        boxSuggestionDialog?.dismiss()
        boxSuggestionDialog = null
        boxPageRequest.set(null)
        ReaderOverlayVisibility.registerWebHider(null)
        com.example.pokemonivreader.overlayqueue.SearchOverlayVisibility.remove(searchVisibilityListener)
        readerOverlayRequested = false
        super.onDestroy()
    }
}




