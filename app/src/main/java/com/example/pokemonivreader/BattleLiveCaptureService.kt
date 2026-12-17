package com.example.pokemonivreader

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Explicit opt-in debug recording. Video only; no microphone or hidden fallback. */
class BattleLiveCaptureService : Service() {
    companion object {
        const val BEGIN = "battle-live-test.begin"
        const val CONSENT = "screen-consent"
        private const val STOP = "battle-live-test.stop"
        private const val CHANNEL = "battle-live-test"
        private const val NOTICE = 16241
        @Volatile var running = false
            private set
    }

    private val lifecycle = BattleLiveCaptureLifecycle()
    private val main = Handler(Looper.getMainLooper())
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val exports = BattleLiveClipExportQueue()
    // Only on the service main handler.
    private var unsavedClips = 0
    private var projection: MediaProjection? = null
    private var worker: HandlerThread? = null
    // Accessed only on the GL worker thread.
    private var pipeline: BattleProjectionPipeline? = null
    private var recognizer: BattleClipScanner.LiveObserver? = null
    private val maxSession = Runnable { halt() }
    private val stopExportTimeout = Runnable { finishServiceStop() }
    @Volatile private var savingAccepted = false
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { halt() }
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (!isVisible) halt()
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= width || height.toLong() > width.toLong() * 4L) halt()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            halt(completeAccepted = true)
            return START_NOT_STICKY
        }
        if (lifecycle.state != BattleLiveCaptureLifecycle.State.IDLE) return START_NOT_STICKY
        val consent = if (Build.VERSION.SDK_INT >= 35 && intent?.action == BEGIN &&
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            intent.getParcelableExtra(CONSENT, Intent::class.java) else null
        if (!lifecycle.begin(consent != null, ScreenCaptureService.isSessionActive)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            createChannel()
            startForeground(NOTICE, notification("対戦の自動録画（試験・映像のみ）"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            running = true
            val manager = getSystemService(MediaProjectionManager::class.java)
            val token = checkNotNull(consent)
            val ps = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, token))
            projection = ps
            ps.registerCallback(projectionCallback, main)
            val staging = File(cacheDir, "live-battle-clip-private")
            require(cacheDir.usableSpace > 380_000_000L)
            // Expired preview fragments from this debug-only path never enter MediaStore.
            val expired = System.currentTimeMillis() - 60 * 60 * 1000L
            staging.listFiles()?.filter { it.isFile && it.name.startsWith("trial-") &&
                it.name.endsWith(".mp4") && it.lastModified() in 1 until expired }?.forEach { it.delete() }
            val dm = resources.displayMetrics
            require(dm.heightPixels > dm.widthPixels)
            val height = minOf(dm.heightPixels, 1280).let { it - it % 2 }
            val width = ((dm.widthPixels.toLong() * height / dm.heightPixels).toInt()).let { it - it % 2 }
            val thread = HandlerThread("battle-live-frames").also { it.start() }
            worker = thread
            val handler = Handler(thread.looper)
            val aw = minOf(width, 320)
            val ah = (height.toLong() * aw / width).toInt()
            handler.post {
                if (!running) return@post
                try {
                    val ocr = BattleClipScanner.LiveObserver(handler, aw, ah) { observation ->
                        pipeline?.observe(observation)
                    }
                    recognizer = ocr
                    val live = BattleProjectionPipeline(handler, cacheDir, ocr::consume, ::publishVerified) {
                        main.post { halt() }
                    }
                    pipeline = live
                    live.start(ps, width, height, dm.densityDpi)
                } catch (_: Exception) {
                    main.post { halt() }
                }
            }
            if (lifecycle.ready()) main.postDelayed(maxSession, 20L * 60 * 1_000) else halt()
        } catch (_: Exception) {
            halt()
        }
        return START_NOT_STICKY
    }

    private fun publishVerified(file: File, firstPtsUs: Long, clip: BattleBoundaryCandidates.Candidate) {
        val item = BattleLiveClipExportQueue.Clip(file, firstPtsUs, clip)
        when (exports.offer(item)) {
            BattleLiveClipExportQueue.Offer.START -> {
                // Undispatched entry owns cleanup even if STOP wins before IO starts.
                exportScope.launch(start = CoroutineStart.UNDISPATCHED) { drainExports(item) }
            }
            BattleLiveClipExportQueue.Offer.WAITING,
            BattleLiveClipExportQueue.Offer.DUPLICATE -> Unit
            BattleLiveClipExportQueue.Offer.LIMIT -> {
                file.delete()
                noteUnsavedClip()
            }
            BattleLiveClipExportQueue.Offer.CLOSED -> { file.delete() }
        }
    }

    private suspend fun drainExports(first: BattleLiveClipExportQueue.Clip) {
        var current: BattleLiveClipExportQueue.Clip? = first
        try {
            while (true) {
                val item = current ?: return
                val saved = try {
                    withContext(Dispatchers.IO) {
                        if (!running && !savingAccepted) return@withContext false
                        val source = FileProvider.getUriForFile(applicationContext,
                            packageName + ".battleliveclip", item.file)
                        val info = BattleClipExporter.inspect(applicationContext, source)
                        val lower = item.boundaries.startMs * 1000 - item.firstPtsUs
                        val upper = BattleVideoPreRollSession.endExclusiveUs(item.boundaries) - item.firstPtsUs
                        // No truncated or guessed start/end, and never claim audio.
                        if (lower < 0L || upper > info.durationUs || upper <= lower || info.hasAudio) {
                            return@withContext false
                        }
                        val plan = BattleClipExporter.boundaries(applicationContext, source, info, lower, upper)
                        BattleClipExporter.export(applicationContext, source, info, plan)
                        true
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                item.file.delete()
                current = exports.finished(item)
                if (!saved) noteUnsavedClip()
                kotlin.coroutines.coroutineContext.ensureActive()
            }
        } finally {
            current?.let { item ->
                item.file.delete()
                exports.abort(item)?.file?.delete()
            }
            main.post { if (savingAccepted && exports.isIdle()) finishServiceStop() }
        }
    }

    private fun noteUnsavedClip() {
        main.post {
            if (lifecycle.state != BattleLiveCaptureLifecycle.State.RECORDING) return@post
            unsavedClips++
            runCatching {
                getSystemService(NotificationManager::class.java).notify(
                    NOTICE, notification("対戦の自動録画（未保存：${unsavedClips}件）"))
            }
        }
    }

    private fun halt(completeAccepted: Boolean = false) {
        if (!lifecycle.stop()) return
        // Seal before disabling frame intake. Only already verified, fully staged files can drain.
        val discard = if (completeAccepted) {
            savingAccepted = exports.sealForDrain()
            null
        } else exports.stop()
        running = false
        main.removeCallbacks(maxSession)
        discard?.file?.delete()
        if (!savingAccepted) exportScope.cancel()
        worker?.let { thread ->
            Handler(thread.looper).post {
                recognizer?.close()
                recognizer = null
                pipeline?.close()
                pipeline = null
                thread.quitSafely()
            }
        }
        worker = null
        projection?.let { ps ->
            runCatching { ps.unregisterCallback(projectionCallback) }
            runCatching { ps.stop() }
        }
        projection = null
        if (savingAccepted) {
            // Projection has stopped; foreground state is kept only for bounded file IO.
            runCatching { getSystemService(NotificationManager::class.java).notify(
                NOTICE, notification("録画は停止しました。確認済みの対戦を保存中", showStop = false)) }
            main.postDelayed(stopExportTimeout, 30_000L)
        } else finishServiceStop()
    }

    private fun finishServiceStop() {
        savingAccepted = false
        main.removeCallbacks(stopExportTimeout)
        exports.stop()?.file?.delete()
        exportScope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        halt()
        savingAccepted = false
        main.removeCallbacks(stopExportTimeout)
        exports.stop()?.file?.delete()
        exportScope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "対戦録画（試験版）", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(label: String, showStop: Boolean = true): Notification {
        val stop = PendingIntent.getService(this, NOTICE, Intent(this, javaClass).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online).setContentTitle(label)
            .setContentText("終了画面を確認した試合のみ、端末内に保存します。")
            .setOnlyAlertOnce(true).setOngoing(true)
            .apply { if (showStop) addAction(Notification.Action.Builder(0, "録画終了", stop).build()) }
            .build()
    }
}
