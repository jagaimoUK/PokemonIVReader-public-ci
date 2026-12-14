package com.example.pokemonivreader

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Phase B feasibility sample. Never touches ScreenCaptureService's projection or history. */
class BattleRecordingService : Service() {
    companion object {
        private const val NOTIFICATION = 16211
        private const val FINAL_NOTIFICATION = 16212
        private const val CHANNEL = "battle_recording_preview"
        const val ACTION_BEGIN = "battlerecording.BEGIN"
        private const val ACTION_END = "battlerecording.END"
        private const val ACTION_CANCEL = "battlerecording.CANCEL"
        const val CONSENT = "projection_consent"
        const val RESULT_CODE = "projection_code"
        const val REQUEST_PLAYBACK = "capture_go_playback"
        const val PRIVATE_PREVIEW = "private_battle_preview"
        private const val STORAGE_LIMIT = 260_000_000L
        private const val MAX_MS = 480_000
        private const val EXPIRY_MS = BattleRecordingPolicy.PREVIEW_LIFETIME_MS
        private val auxiliary = listOf("incomplete.mp4", "playback.m4a", "joined.mp4")

        @Volatile var active = false
            private set

        private fun staging(context: Context) = File(context.cacheDir, "battle-recording-162")
        private fun staged(context: Context) = File(staging(context), "recent.mp4")
        fun previous(context: Context): Uri? = staged(context).takeIf {
            it.isFile && BattleRecordingPolicy.isPreviewReadable(System.currentTimeMillis(), it.lastModified(), it.length())
        }?.let { FileProvider.getUriForFile(context, context.packageName + ".battleclip", it) }

        private fun removeAuxiliary(context: Context) {
            val folder = staging(context)
            auxiliary.forEach { name -> File(folder, name).delete() }
        }

        fun pruneExpired(context: Context) {
            if (active) return
            val raw = staged(context)
            if (raw.isFile && !BattleRecordingPolicy.isPreviewReadable(System.currentTimeMillis(), raw.lastModified(), raw.length())) raw.delete()
            removeAuxiliary(context)
        }

        private fun scheduleExpiry(context: Context) {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val trigger = PendingIntent.getBroadcast(context, 16214, Intent(context, BattleRecordingExpiry::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // The cache never becomes readable beyond the TTL, even if Android defers this cleanup alarm.
            alarm.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + EXPIRY_MS, trigger)
        }

        fun discardPreview(context: Context) {
            if (!active) staged(context).delete()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var display: VirtualDisplay? = null
    private var projection: MediaProjection? = null
    private var encoder: MediaRecorder? = null
    private var playback: BattlePlaybackCapture? = null
    private var soundRequested = false
    private var videoStartNanos = 0L
    private var started = false
    private var finalizing = false
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { finishCapture() }
    }
    private val stopAtCap = Runnable { finishCapture() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_BEGIN -> begin(intent)
            ACTION_END -> finishCapture()
            ACTION_CANCEL -> if (finalizing) stopSelf()
            else -> if (!active) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        if (active) return
        pruneExpired(this)
        if (Build.VERSION.SDK_INT < 35 || ScreenCaptureService.isSessionActive || previous(this) != null) {
            stopSelf()
            return
        }
        val consent = intent.getParcelableExtra(CONSENT, Intent::class.java)
        if (consent == null) { stopSelf(); return }
        active = true
        soundRequested = intent.getBooleanExtra(REQUEST_PLAYBACK, false)
        try {
            createChannel()
            startForeground(NOTIFICATION, notification(if (soundRequested) "録画中（GO内部音声を取得）" else "録画中（映像のみ）", ACTION_END, "停止して自動切り出し"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val ps = requireNotNull(getSystemService(MediaProjectionManager::class.java))
                .getMediaProjection(intent.getIntExtra(RESULT_CODE, 0), consent)
                ?: error("Missing projection")
            projection = ps
            ps.registerCallback(projectionCallback, main)
            val dm = resources.displayMetrics
            require(dm.heightPixels > dm.widthPixels)
            val height = dm.heightPixels.coerceAtMost(1280).let { it - it % 2 }
            val width = ((dm.widthPixels.toLong() * height / dm.heightPixels).toInt()).let { it - it % 2 }
            val folder = staging(this)
            check(folder.isDirectory || folder.mkdirs())
            check(folder.usableSpace > STORAGE_LIMIT * (if (soundRequested) 2L else 1L) + 100_000_000L)
            if (soundRequested) playback = BattlePlaybackCapture(this, ps, File(folder, "playback.m4a"))
            val destination = File(folder, "incomplete.mp4")
            scheduleExpiry(this)
            if (destination.exists()) check(destination.delete())
            val screen = MediaRecorder(this)
            encoder = screen
            screen.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            screen.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            screen.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            screen.setVideoSize(width, height)
            screen.setVideoFrameRate(30)
            screen.setVideoEncodingBitRate(4_000_000)
            screen.setMaxDuration(MAX_MS)
            screen.setMaxFileSize(STORAGE_LIMIT)
            screen.setOutputFile(destination.absolutePath)
            screen.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) finishCapture()
            }
            screen.setOnErrorListener { _, _, _ -> finishCapture() }
            screen.prepare()
            display = ps.createVirtualDisplay("BattleRecorderPrivate", width, height, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, screen.surface, null, main)
            check(display != null)
            screen.start()
            videoStartNanos = System.nanoTime()
            started = true
            playback?.start()
            main.postDelayed(stopAtCap, MAX_MS.toLong() - 1_000)
        } catch (_: Exception) {
            playback?.requestStop()
            releaseCapture()
            staged(this).delete()
            done(if (soundRequested) "GOの内部音声を開始できませんでした。音声が必要なら端末の録画機能を利用してください。"
                else "録画を開始できませんでした。端末の録画機能を利用できます。", false)
        }
    }

    private fun finishCapture() {
        if (!active || !started || finalizing) return
        finalizing = true
        main.removeCallbacks(stopAtCap)
        // Finalize the on-disk container before OCR; never scan a partially written movie.
        val audio = playback
        audio?.requestStop()
        val usable = releaseCapture()
        val unfinished = File(staging(this), "incomplete.mp4")
        if (!usable || !unfinished.renameTo(staged(this))) {
            done("録画を保存できませんでした。", false)
            return
        }
        val source = previous(this)
        if (source == null || Build.VERSION.SDK_INT < 35) {
            done("録画の状態を確認できませんでした。", false)
            return
        }
        try {
            startForeground(NOTIFICATION, notification("録画終了：試合を自動で切り出し中", ACTION_CANCEL, "解析を中止"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } catch (_: Exception) {
            done("録画は一時保存しました。手動で区間を選べます。", true)
            return
        }
        scope.launch {
            var completed = false
            var saved = 0
            var missingSound = false
            val folder = staging(applicationContext)
            val capturedSound = File(folder, "playback.m4a")
            val joined = File(folder, "joined.mp4")
            try {
                withContext(Dispatchers.IO) {
                    if (soundRequested) {
                        if (audio?.finish() != true) {
                            missingSound = true
                            return@withContext
                        }
                        try {
                            BattlePlaybackCapture.join(staged(applicationContext), capturedSound, joined,
                                (audio.startNanos - videoStartNanos) / 1000)
                            java.nio.file.Files.move(joined.toPath(), staged(applicationContext).toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                        } catch (_: Exception) {
                            missingSound = true
                            return@withContext
                        }
                    }
                    val info = BattleClipExporter.inspect(applicationContext, source)
                    val candidates = BattleClipScanner.scan(applicationContext, source, info.durationUs / 1000) {}
                    for (clip in candidates) {
                        val plan = BattleClipExporter.boundaries(applicationContext, source, info, clip.startMs * 1000, clip.endMs * 1000)
                        BattleClipExporter.export(applicationContext, source, info, plan)
                        saved++
                    }
                }
                completed = saved > 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Retain the app-private staging input for the existing manual fallback.
            } finally {
                // An automatically found match does not prove other matches were absent.
                // Retain only the short-lived private source until the user discards it or it expires.
                done(when {
                    missingSound -> "GOの内部音声を確認できず、自動保存していません。無音の一時動画は手動で利用できます。"
                    completed -> "${saved}試合を別保存しました。一時録画から気づいた漏れを手動で保存できます。"
                    else -> "試合の境界を確定できませんでした（保存済み：${saved}）。手動で切り出せます。"
                }, true)
            }
        }
    }

    private fun releaseCapture(): Boolean {
        val recording = encoder.also { encoder = null }
        val usable = recording != null && started && runCatching { recording.stop() }.isSuccess
        started = false
        runCatching { display?.release() }
        display = null
        runCatching { recording?.release() }
        projection?.let { ps ->
            runCatching { ps.unregisterCallback(projectionCallback) }
            runCatching { ps.stop() }
        }
        projection = null
        return usable
    }

    private fun createChannel() {
        requireNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(CHANNEL, "対戦録画（試験版）", NotificationManager.IMPORTANCE_LOW))
    }

    private fun openPreview(manual: Boolean): PendingIntent = PendingIntent.getActivity(this, 16213,
        Intent(this, BattleClipActivity::class.java).apply {
            putExtra(PRIVATE_PREVIEW, manual)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun notification(label: String, action: String, actionLabel: String): Notification {
        val operation = PendingIntent.getService(this, if (action == ACTION_END) 1 else 2,
            Intent(this, BattleRecordingService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle(label)
            .setOngoing(true)
            .setContentIntent(openPreview(false))
            .addAction(Notification.Action.Builder(0, actionLabel, operation).build())
            .build()
    }

    private fun done(label: String, manual: Boolean) {
        active = false
        removeAuxiliary(this)
        if (manual) runCatching { scheduleExpiry(this) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(FINAL_NOTIFICATION,
                Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.presence_video_online)
                    .setContentTitle(label).setAutoCancel(true).setContentIntent(openPreview(manual)).build())
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        main.removeCallbacks(stopAtCap)
        playback?.requestStop()
        if (started) releaseCapture()
        active = false
        super.onDestroy()
    }
}

/** Inexact, app-private cleanup. Stale footage is also purged on the next visit or start. */
class BattleRecordingExpiry : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        BattleRecordingService.pruneExpired(context)
    }
}
