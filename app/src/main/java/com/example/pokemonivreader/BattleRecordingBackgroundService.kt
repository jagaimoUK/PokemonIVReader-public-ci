package com.example.pokemonivreader

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Process-owned, application context only. Activity merely presents the state. */
internal object BattleRecordingSessionOwner {
    private var instance: BattleRecordingSession? = null
    fun get(app: Application): BattleRecordingSession = instance ?: BattleRecordingSession(app).also { instance = it }
}

class BattleRecordingBackgroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val session by lazy { BattleRecordingSessionOwner.get(application) }
    private var activeId: String? = null
    private var latestStartId = 0
    private var notifications: Job? = null
    private var wakeLock: PowerManager.WakeLock?=null
    private var wakePolicy: BattleRecordingWakePolicy?=null
    private var wakeId:String?=null
    private var wakeFailed=false
    private fun releaseWake(expectedId:String?=null){
        if(expectedId!=null&&expectedId!=wakeId)return
        val held=wakeLock;wakeLock=null
        if(held!=null&&held.isHeld)runCatching{held.release()}
    }
    private fun updateWake(active:Boolean,progress:String){
        val decision=wakePolicy?.update(SystemClock.elapsedRealtime(),active,progress)?:return
        if(decision.action==BattleRecordingWakePolicy.Action.RELEASE){releaseWake();return}
        if(decision.action!=BattleRecordingWakePolicy.Action.ACQUIRE||wakeFailed)return
        releaseWake()
        try{
            val held=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PokemonIVReader:recording-analysis")
            held.setReferenceCounted(false);wakeLock=held;held.acquire(decision.maxMs)
        }catch(_:Exception){releaseWake();wakeFailed=true;session.wakeUnavailable()}
    }
    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId=startId
        val id = intent?.getStringExtra(EXTRA_ID)
        if (intent?.action == ACTION_CANCEL) {
            if (id != null && activeId == id) {releaseWake();session.interruptForeground(id, "処理を中止しました。保存済みの続行情報は残ります。",BattleLocalDiagnosticLog.Reason.USER_CANCELLED)}
            if (activeId == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        // Repeated intents must never launch a second decoder or stop the active one.
        if (activeId != null) return START_NOT_STICKY
        try {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "録画のバックグラウンド分析", NotificationManager.IMPORTANCE_LOW))
            val notice = notification(id, "録画処理を準備中…", null)
            if (Build.VERSION.SDK_INT >= 35) startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTICE, notice)
        } catch (_: Exception) {
            id?.let { session.interruptForeground(it, "バックグラウンド処理を開始できません。画面を開いて再試行してください。") }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        activeId = id
        if (id == null || !session.claimForeground(id, intent?.data, scope) { finished(id) }) {
            id?.let { session.interruptForeground(it,"元録画または処理IDを確認できません。録画を選び直してください。") }
            activeId = null
            releaseWake();wakePolicy=null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if(activeId != id)return START_NOT_STICKY
        wakeId=id;wakeFailed=false;wakePolicy=BattleRecordingWakePolicy(SystemClock.elapsedRealtime())
        updateWake(true,"start")
        notifications = scope.launch {
            try {while (isActive && activeId == id) {
                val total = session.selectedSource?.info?.durationUs?.div(1000L) ?: 0L
                val pct = if (session.phase == BattleRecordingSession.Phase.SCAN && total > 0L)
                    (session.scannedUntilMs.toDouble() * 100 / total).toInt().coerceIn(0,100) else session.backgroundPercent
                val paused=session.controller?.state?.value?.let{it!=BattleRecordingPause.State.RUNNING}==true
                updateWake(!paused&&!session.backgroundStopping, "${session.scannedUntilMs}|${session.backgroundPercent}|${session.message}")
                val eta = if(paused)"" else session.remainingSeconds?.let { " 残り約${it}秒（推定）" }.orEmpty()
                runCatching { manager.notify(NOTICE, notification(id, if(paused)"分析を一時停止中" else session.message + eta, pct)) }
                delay(1000L)
            }}finally{releaseWake(id)}
        }
        return START_NOT_STICKY
    }

    private fun notification(id: String?, text: String, pct: Int?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, BattleClipActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("対戦録画の処理中").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setProgress(100, pct ?: 0, pct == null)
        if (id != null) {
            val stop = PendingIntent.getService(this, id.hashCode(), Intent(this, BattleRecordingBackgroundService::class.java)
                .setAction(ACTION_CANCEL).setData(Uri.parse("recording-job://cancel/$id")).putExtra(EXTRA_ID,id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"中止",stop).build())
        }
        return builder.build()
    }

    private fun finished(id: String) {
        if (activeId != id) return
        activeId = null
        releaseWake(id);wakePolicy=null;wakeId=null
        notifications?.cancel();notifications = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(latestStartId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ requires stopping promptly. Do not wait for decoding or disk IO.
        activeId?.let { session.interruptForeground(it,"Androidのバックグラウンド処理時間上限です。前回の続行情報から再開できます。",BattleLocalDiagnosticLog.Reason.TIMEOUT) }
        activeId = null
        releaseWake();wakePolicy=null;wakeId=null
        notifications?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeId?.let { session.interruptForeground(it,"バックグラウンド処理が終了しました。保存済みの続行情報から再開できます。") }
        activeId = null
        releaseWake();wakePolicy=null;wakeId=null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "battle_recording_analysis"
        private const val NOTICE = 21803
        private const val EXTRA_ID = "recording_job_id"
        private const val ACTION_CANCEL = "com.example.pokemonivreader.RECORDING_CANCEL"
        fun start(context: Context,id:String,source:Uri) {
            require(source.scheme=="content")
            // Extend only the selected URI's read grant to this non-exported service lifetime. No persistent grant or URI write.
            ContextCompat.startForegroundService(context,Intent(context,BattleRecordingBackgroundService::class.java).putExtra(EXTRA_ID,id)
                .setData(source).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}
