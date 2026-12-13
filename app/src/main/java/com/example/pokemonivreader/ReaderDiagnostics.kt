package com.example.pokemonivreader

import android.content.Context
import android.os.Build
import com.example.pokemonivreader.overlayqueue.GoAutomationMetrics
import com.example.pokemonivreader.overlayqueue.GoHoldWorkflow
import com.example.pokemonivreader.overlayqueue.GoLearningTarget
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bounded, private diagnostics. Never persist OCR text, images, names, IV, CP or record IDs. */
internal class ReaderDiagnostics(private val context: Context) {
    enum class SetupFailure { BUSY, PANEL_MISSING, ACCESSIBILITY_UNAVAILABLE }
    enum class CaptureFailure { IMAGE_TIMEOUT, SCREEN_CHANGED, PROCESS_EXCEPTION, IMAGE_ERROR }
    enum class LogFilter { ALL, STOP, BOX }

    data class BoxEventInput(
        val attemptId: String,
        val sessionId: String,
        val kind: String,
        val stage: String,
        val reason: String,
        val automatic: Boolean,
        val collected: Int,
        val missing: Int,
        val saved: Int,
        val nextIndex: Int,
        val trace: String,
        val failed: Boolean,
        val userStop: Boolean = false,
    )

    private val appContext = context.applicationContext
    private val version by lazy {
        @Suppress("DEPRECATION")
        val info = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0) }.getOrNull()
        "${info?.versionName ?: "unknown"} (${info?.longVersionCode ?: "unknown"})"
    }
    private val prefs = appContext.getSharedPreferences("reader_diagnostics_v1", Context.MODE_PRIVATE)
    private val counters = listOf("manual_saved", "manual_review", "manual_failed",
        "auto_saved", "auto_review", "auto_failed", "capture_failure", "start_failure", "scan_stop")
    private val types = setOf("CAPTURE", "SETUP", "STOP", "HOLD")
    private val boxKinds = setOf("BOX_STOP", "BOX_RECOLLECT", "BOX_PAGE", "BOX_COMPLETE")
    private val reasons = (SetupFailure.entries.map { it.name } + CaptureFailure.entries.map { it.name } +
        ReaderAutoScan.StopReason.entries.map { it.name } + GoHoldWorkflow.Reason.entries.map { it.name } +
        GoHoldWorkflow.Event.entries.map { it.name } + ReaderAutoScan.HoldState.entries.map { it.name } + listOf("REVIEW", "FAILED")).toSet()
    private val stages = (ReaderAutoScan.Stage.entries.map { it.name } + GoHoldWorkflow.Stage.entries.map { "HOLD_" + it.name } + listOf("START", "CAPTURE")).toSet()

    private fun add(counter:String, time:Long, success:Boolean) {
        if(counter !in counters)return
        val n=prefs.getLong(counter+"_n",0L)
        if(n>=1_000_000L)return
        prefs.edit().putLong(counter+"_n",n+1)
            .putLong(counter+"_ms",prefs.getLong(counter+"_ms",0L)+time.coerceIn(0,3_600_000))
            .putLong(counter+"_fail",prefs.getLong(counter+"_fail",0L)+if(success)0 else 1).apply()
    }
    private fun append(type:String, stage:String, reason:String, automatic:Boolean, saved:Int=0, retries:Int=0,
                       cpSeen:Boolean=false, ivSeen:Boolean=false, cpAmbiguous:Boolean=false, formAmbiguous:Boolean=false,
                       holdSuccess: Boolean = false, holdRole: GoLearningTarget = GoLearningTarget.PENDING) {
        if(type !in types || stage !in stages || reason !in reasons)return
        val entry=JSONObject().put("time",System.currentTimeMillis()).put("type",type)
            .put("stage",stage).put("reason",reason).put("automatic",automatic)
            .put("saved",saved.coerceIn(0,100000)).put("retries",retries.coerceIn(0,100000))
        if(type=="CAPTURE")entry.put("cpSeen",cpSeen).put("ivSeen",ivSeen)
            .put("cpAmbiguous",cpAmbiguous).put("formAmbiguous",formAmbiguous)
        if (type == "HOLD") entry.put("success", holdSuccess).put("role", holdRole.name)
        val old=runCatching { JSONArray(prefs.getString("records_v1","[]")) }.getOrDefault(JSONArray())
        val kept=JSONArray()
        for(i in maxOf(0,old.length()-49) until old.length())
            old.optJSONObject(i)?.let { kept.put(it) }
        kept.put(entry)
        prefs.edit().putString("records_v1",kept.toString()).apply()
        if (DiagnosticUpload.enabled && (type == "SETUP" || type == "STOP" || type == "CAPTURE" && reason != "REVIEW") &&
            reason !in setOf("USER_STOP","COMPLETED")) {
            DiagnosticUpload.offer(appContext,"READER",stage,reason) {
                listOf(DiagnosticUpload.Event("SUMMARY",stage,saved=saved,automatic=automatic))
            }
        }
    }
    @Synchronized fun captureResult(phase:OverlayIvProcessor.Phase, elapsed:Long, automatic:Boolean,
                                    cpSeen:Boolean=false, ivSeen:Boolean=false, cpAmbiguous:Boolean=false, formAmbiguous:Boolean=false) {
        val label=when(phase){
            OverlayIvProcessor.Phase.SAVED -> "saved"
            OverlayIvProcessor.Phase.REVIEW -> "review"
            OverlayIvProcessor.Phase.FAILED -> "failed"
            else -> return
        }
        add((if(automatic)"auto_" else "manual_")+label,elapsed,phase==OverlayIvProcessor.Phase.SAVED)
        if(label!="saved")append("CAPTURE","CAPTURE",label.uppercase(Locale.ROOT),automatic,
            cpSeen=cpSeen,ivSeen=ivSeen,cpAmbiguous=cpAmbiguous,formAmbiguous=formAmbiguous)
    }
    @Synchronized fun captureFailure(reason:CaptureFailure, automatic:Boolean, elapsed:Long){
        add("capture_failure",elapsed,false)
        append("CAPTURE","CAPTURE",reason.name,automatic)
    }
    @Synchronized fun setupFailure(reason:SetupFailure){
        add("start_failure",0,false)
        append("SETUP","START",reason.name,true)
    }
    @Synchronized fun scanStopped(stage:ReaderAutoScan.Stage, reason:ReaderAutoScan.StopReason, saved:Int, retries:Int){
        add("scan_stop",0,false)
        append("STOP",stage.name,reason.name,true,saved,retries)
    }
    @Synchronized fun holdEvent(stage: GoHoldWorkflow.Stage, event: GoHoldWorkflow.Event, success: Boolean,
                               target: GoLearningTarget = GoLearningTarget.PENDING) {
        // Successful repeated observations would displace the preceding tap and failure events.
        if (event != GoHoldWorkflow.Event.OBSERVE || !success)
            append("HOLD", "HOLD_" + stage.name, event.name, true, holdSuccess = success, holdRole = target)
    }

    @Synchronized fun holdResult(state: ReaderAutoScan.HoldState, result: GoHoldWorkflow.Result?,
                                target: GoLearningTarget = GoLearningTarget.PENDING) {
        append("HOLD", result?.let { "HOLD_" + it.stage.name } ?: "HOLD_DETAIL", state.name, true,
            holdSuccess = result?.tagged == true, holdRole = target)
        if (result != null) append("HOLD", "HOLD_" + result.stage.name, result.reason.name, true,
            holdSuccess = result.tagged, holdRole = target)
    }

    @Synchronized fun recordBoxEvent(input: BoxEventInput) {
        if (input.kind !in boxKinds) return
        val cleanAttempt = input.attemptId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(24)
        val cleanSession = input.sessionId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(24)
        val cleanStage = input.stage.filter { it.isLetterOrDigit() || it == '_' }.take(40)
        val cleanReason = input.reason.filter { it.isLetterOrDigit() || it == '_' }.take(48)
        val cleanTrace = input.trace.lineSequence().take(32).joinToString("\n") { it.take(220) }.take(3200)
        val entry = JSONObject()
            .put("time", System.currentTimeMillis())
            .put("attemptId", cleanAttempt)
            .put("sessionId", cleanSession)
            .put("kind", input.kind)
            .put("stage", cleanStage)
            .put("reason", cleanReason)
            .put("automatic", input.automatic)
            .put("collected", input.collected.coerceIn(0, 100000))
            .put("missing", input.missing.coerceIn(0, 100000))
            .put("saved", input.saved.coerceIn(0, 100000))
            .put("nextIndex", input.nextIndex.coerceIn(-1, 100000))
            .put("failed", input.failed)
            .put("userStop", input.userStop)
            .put("version", version)
            .put("trace", cleanTrace)
        val old = runCatching { JSONArray(prefs.getString("box_events_v1", "[]")) }.getOrDefault(JSONArray())
        val kept = JSONArray()
        for (i in maxOf(0, old.length() - 29) until old.length()) {
            old.optJSONObject(i)?.let { kept.put(it) }
        }
        kept.put(entry)
        prefs.edit().putString("box_events_v1", kept.toString()).apply()
        if (DiagnosticUpload.enabled && input.failed && !input.userStop) {
            DiagnosticUpload.offer(appContext,"BOX",cleanStage,cleanReason,
                DiagnosticUpload.boxOperation(cleanAttempt,cleanSession)) {
                listOf(DiagnosticUpload.Event(input.kind,cleanStage,collected=input.collected,
                    missing=input.missing,saved=input.saved,automatic=input.automatic))
            }
        }
    }

    private fun label(counter:String)=when(counter){
        "manual_saved" -> "手動読取・保存"
        "manual_review" -> "手動読取・要確認"
        "manual_failed" -> "手動読取・失敗"
        "auto_saved" -> "自動読取・保存"
        "auto_review" -> "自動読取・要確認"
        "auto_failed" -> "自動読取・失敗"
        "capture_failure" -> "画面取得・解析失敗"
        "start_failure" -> "自動読取の開始失敗"
        else -> "自動読取の停止"
    }
    fun report():String = counters.mapNotNull { counter ->
        val count=prefs.getLong(counter+"_n",0L)
        if(count==0L)null else label(counter)+"："+count+"回／失敗"+prefs.getLong(counter+"_fail",0L)+
            "回／平均"+(prefs.getLong(counter+"_ms",0L)/count)+"ms"
    }.joinToString("\n").ifEmpty{"まだ計測データがありません"}+
        "\n\n端末内だけに保存します。処理時間は取得・解析にかかった時間で、ゲームの反応速度ではありません。画像・名前・CP・個体値は記録しません。"

    private fun formatRecordLine(obj: JSONObject, format: SimpleDateFormat): String? {
        val type = obj.optString("type").takeIf { it in types } ?: return null
        val stage = obj.optString("stage").takeIf { it in stages } ?: return null
        val reason = obj.optString("reason").takeIf { it in reasons } ?: return null
        val timestamp = obj.optLong("time").coerceIn(0, System.currentTimeMillis() + 60_000)
        return format.format(Date(timestamp)) + " / " + type + " / " + stage + " / " + reason +
            " / 自動=" + obj.optBoolean("automatic") +
            (if (type == "CAPTURE") " / CP読取=" + obj.optBoolean("cpSeen") +
                " IV読取=" + obj.optBoolean("ivSeen") + " CP複数候補=" + obj.optBoolean("cpAmbiguous") +
                " 姿複数候補=" + obj.optBoolean("formAmbiguous")
            else if (type == "HOLD")
                " / role=" + (obj.optString("role", "HOLD").takeIf { it in setOf("HOLD", "PENDING") } ?: "HOLD") +
                    " / result=" + obj.optBoolean("success")
            else
                " / 保存数=" + obj.optInt("saved").coerceIn(0, 100000) +
                    " / 再試行=" + obj.optInt("retries").coerceIn(0, 100000))
    }

    @Synchronized fun stopReport():String {
        val rows=runCatching{JSONArray(prefs.getString("records_v1","[]"))}.getOrDefault(JSONArray())
        val format=SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",Locale.ROOT)
        val contents=(rows.length()-1 downTo 0).mapNotNull { index ->
            rows.optJSONObject(index)?.let { formatRecordLine(it, format) }
        }.joinToString("\n")
        return "読み取りの停止・要確認ログ（最新50件）\n"+contents.ifEmpty{"停止記録はありません"}
    }

    @Synchronized fun boxEventsReport(): String {
        val rows = runCatching { JSONArray(prefs.getString("box_events_v1", "[]")) }.getOrDefault(JSONArray())
        if (rows.length() == 0) return ""
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT)
        return buildString {
            appendLine("BOX認識・再収集ログ（最新30件）")
            for (i in rows.length() - 1 downTo 0) {
                val obj = rows.optJSONObject(i) ?: continue
                val kind = obj.optString("kind").takeIf { it in boxKinds } ?: continue
                val ts = format.format(Date(obj.optLong("time").coerceIn(0, System.currentTimeMillis() + 60_000)))
                val userNote = if (obj.optBoolean("userStop")) "（ユーザー停止・OCR失敗コード自体ではない）" else ""
                appendLine("$ts / $kind / ${obj.optString("stage")} / ${obj.optString("reason")}$userNote / attempt=${obj.optString("attemptId")} session=${obj.optString("sessionId")} / 収集=${obj.optInt("collected")} 未認識=${obj.optInt("missing")} 保存=${obj.optInt("saved")}")
                val trace = obj.optString("trace")
                if (trace.isNotBlank()) appendLine(trace)
                appendLine()
            }
        }.trimEnd()
    }

    private fun boxKindLabel(kind: String, reason: String, userStop: Boolean): String = when (kind) {
        "BOX_COMPLETE" -> "BOX完了"
        "BOX_RECOLLECT" -> if (reason == "OK" || reason == "PARTIAL_OK") "BOX再収集" else "BOX再収集失敗"
        "BOX_PAGE" -> "BOX認識欠落"
        else -> if (userStop) "BOXユーザー停止" else "BOX停止"
    }

    private fun readerItemsInternal(nowMs: Long): List<GoAutomationMetrics.StopLogItem> {
        val rows = runCatching { JSONArray(prefs.getString("records_v1", "[]")) }.getOrDefault(JSONArray())
        val shortFmt = SimpleDateFormat("MM/dd HH:mm:ss", Locale.ROOT)
        val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT)
        val out = ArrayList<GoAutomationMetrics.StopLogItem>(rows.length())
        for (i in rows.length() - 1 downTo 0) {
            val obj = rows.optJSONObject(i) ?: continue
            val line = formatRecordLine(obj, fullFmt) ?: continue
            val type = obj.optString("type")
            val stage = obj.optString("stage")
            val reason = obj.optString("reason")
            val timeMs = obj.optLong("time").coerceIn(0, System.currentTimeMillis() + 60_000)
            val relative = GoAutomationMetrics.formatRelativeTime(timeMs, nowMs)
            val shortTime = shortFmt.format(Date(timeMs))
            val isStop = type == "STOP" || type == "SETUP" || (type == "CAPTURE" && reason != "SAVED")
            val cancelled = reason == "USER_STOP"
            val failed = type != "HOLD" || !obj.optBoolean("success")
            out += GoAutomationMetrics.StopLogItem(
                timeMs = timeMs,
                relativeTime = relative,
                timestamp = fullFmt.format(Date(timeMs)),
                header = "$relative（$shortTime） / $type / $stage / $reason",
                summary = line.substringAfter(" / $reason / ", line),
                detail = line,
                operationId = if (isStop) "READER:$i" else null,
                failed = failed,
                cancelled = cancelled,
                finishedMs = timeMs,
            )
        }
        return out
    }

    private fun boxItemsInternal(lastScanReport: String?, nowMs: Long): List<Pair<String, GoAutomationMetrics.StopLogItem>> {
        val rows = runCatching { JSONArray(prefs.getString("box_events_v1", "[]")) }.getOrDefault(JSONArray())
        val shortFmt = SimpleDateFormat("MM/dd HH:mm:ss", Locale.ROOT)
        val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT)
        val out = ArrayList<Pair<String, GoAutomationMetrics.StopLogItem>>(rows.length() + 1)
        for (i in rows.length() - 1 downTo 0) {
            val obj = rows.optJSONObject(i) ?: continue
            val kind = obj.optString("kind").takeIf { it in boxKinds } ?: continue
            val stage = obj.optString("stage")
            val reason = obj.optString("reason")
            val attemptId = obj.optString("attemptId")
            val sessionId = obj.optString("sessionId")
            val userStop = obj.optBoolean("userStop")
            val failed = obj.optBoolean("failed")
            val collected = obj.optInt("collected")
            val missing = obj.optInt("missing")
            val saved = obj.optInt("saved")
            val nextIdx = obj.optInt("nextIndex", -1)
            val timeMs = obj.optLong("time").coerceIn(0, System.currentTimeMillis() + 60_000)
            val relative = GoAutomationMetrics.formatRelativeTime(timeMs, nowMs)
            val shortTime = shortFmt.format(Date(timeMs))
            val ts = fullFmt.format(Date(timeMs))
            val label = boxKindLabel(kind, reason, userStop)
            val userStopNote = if (userStop) "（ユーザー停止：OCR失敗コード自体ではない）" else ""
            val summary = "収集=${collected}件 / 未認識=${missing}件 / 保存=${saved}体 / reason=${reason}$userStopNote"
            val trace = obj.optString("trace")
            val detail = buildString {
                appendLine("$ts / $kind / $stage / $reason$userStopNote")
                appendLine("app=${obj.optString("version", version)} / attempt=$attemptId / session=$sessionId / 自動=${obj.optBoolean("automatic")}")
                appendLine("収集=${collected}件 / 未認識=${missing}件 / 保存=${saved}体 / nextIdx=$nextIdx")
                if (trace.isNotBlank()) {
                    appendLine("--- 認識・照合・状態工程 ---")
                    append(trace)
                }
            }.trimEnd()
            out += sessionId to GoAutomationMetrics.StopLogItem(
                timeMs = timeMs,
                relativeTime = relative,
                timestamp = ts,
                header = "$relative（$shortTime） / $label / $reason",
                summary = summary,
                detail = detail,
                operationId = "BOX:$attemptId",
                failed = failed,
                cancelled = userStop,
                finishedMs = timeMs,
            )
        }
        if (!lastScanReport.isNullOrBlank()) {
            val latestBoxTime = out.firstOrNull()?.second?.timeMs ?: 0L
            out += "LAST_REPORT" to GoAutomationMetrics.StopLogItem(
                timeMs = latestBoxTime,
                relativeTime = if (latestBoxTime > 0L) GoAutomationMetrics.formatRelativeTime(latestBoxTime, nowMs) else "最新",
                timestamp = "最新BOX検証リスト",
                header = "最新BOX検証リスト（認識工程・CP一覧）",
                summary = lastScanReport.lineSequence().take(3).joinToString(" / "),
                detail = lastScanReport,
                operationId = "BOX_REPORT",
                failed = false,
                cancelled = false,
                finishedMs = latestBoxTime,
            )
        }
        return out
    }

    private fun applyStars(
        readerItems: List<GoAutomationMetrics.StopLogItem>,
        boxPairs: List<Pair<String, GoAutomationMetrics.StopLogItem>>,
    ): Pair<List<GoAutomationMetrics.StopLogItem>, List<GoAutomationMetrics.StopLogItem>> {
        val allCombined = (readerItems.map { "READER" to it } + boxPairs)
            .sortedByDescending { it.second.timeMs }
        val primary = allCombined.firstOrNull { it.second.failed && !it.second.cancelled }?.second
            ?: allCombined.firstOrNull { it.second.failed }?.second
        val starredOps = mutableSetOf<String>()
        if (primary != null) {
            primary.operationId?.let(starredOps::add)
            val primaryPair = allCombined.firstOrNull { it.second === primary }
            val session = primaryPair?.first
            // Include the stop itself if primary was the preceding cause, or preceding BOX pipeline events in the same session.
            val windowEnd = primary.timeMs + 120_000L
            val windowStart = primary.timeMs - 600_000L
            var extra = 0
            for ((sess, item) in allCombined) {
                if (item === primary) continue
                val sameBoxSession = !session.isNullOrBlank() && session != "LAST_REPORT" && sess == session
                val nearStop = item.timeMs in windowStart..windowEnd &&
                    (item.operationId?.startsWith("BOX:") == true || item.operationId?.startsWith("READER:") == true)
                if ((sameBoxSession || nearStop) && extra < 4) {
                    item.operationId?.let {
                        starredOps += it
                        extra++
                    }
                }
            }
        }
        val starredReader = readerItems.map { it.copy(starred = it.operationId != null && it.operationId in starredOps) }
        val starredBox = boxPairs.map { (_, item) ->
            item.copy(starred = item.operationId != null && item.operationId in starredOps)
        }
        return starredReader to starredBox
    }

    @Synchronized fun itemsForFilter(
        filter: LogFilter,
        lastScanReport: String? = BoxReverseCheckpoint(appContext).loadLastScanReport(),
        nowMs: Long = System.currentTimeMillis(),
    ): List<GoAutomationMetrics.StopLogItem> {
        val (readerItems, boxItems) = applyStars(readerItemsInternal(nowMs), boxItemsInternal(lastScanReport, nowMs))
        val selected = when (filter) {
            LogFilter.ALL -> readerItems + boxItems
            LogFilter.STOP -> (readerItems + boxItems).filter { it.failed }
            LogFilter.BOX -> boxItems
        }
        return selected.sortedWith(compareByDescending<GoAutomationMetrics.StopLogItem> { it.timeMs }
            .thenBy { if (it.operationId == "BOX_REPORT") 1 else 0 })
    }

    @Synchronized fun latestRelatedBundleReport(
        lastScanReport: String? = BoxReverseCheckpoint(appContext).loadLastScanReport(),
        nowMs: Long = System.currentTimeMillis(),
    ): String? {
        val all = itemsForFilter(LogFilter.ALL, lastScanReport, nowMs)
        val starred = all.filter { it.starred }
        val picked = if (starred.isNotEmpty()) starred else all.take(2)
        if (picked.isEmpty()) return null
        return buildString {
            appendLine("PokemonIVReader 読み取り・BOX診断ログ / schema=1")
            append("app=$version / Android=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) / ${Build.MANUFACTURER} ${Build.MODEL}")
            for (item in picked) {
                appendLine()
                appendLine()
                appendLine("【${if (item.starred) "★ " else ""}${item.header}】")
                append(item.detail)
            }
        }
    }

    fun exportReport(): String = buildString {
        append(stopReport())
        val box = boxEventsReport()
        if (box.isNotBlank()) {
            appendLine()
            appendLine()
            append(box)
        }
        appendLine()
        appendLine()
        append(report())
    }

    @Synchronized fun clear(){check(prefs.edit().clear().commit())}
}
