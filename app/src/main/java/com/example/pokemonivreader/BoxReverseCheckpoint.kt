package com.example.pokemonivreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Persists collected box CPs and reverse-scan progress so an interrupted scan can resume cleanly. */
internal class BoxReverseCheckpoint(context: Context) {
    private val prefs = context.getSharedPreferences("reader_box_reverse_v1", Context.MODE_PRIVATE)

    data class State(
        val collectedCps: List<Int?>,
        val cpIndex: Int,
        val saved: Int,
        val lastTapPoint: Pair<Float, Float>? = null,
        val lastSavedLabel: String? = null,
        val collectingCps: Boolean = false,
        val automaticIvStart: Boolean = true,
    ) {
        val total: Int get() = collectedCps.size
        val remaining: Int get() = (cpIndex + 1).coerceIn(0, total)
        val currentOrdinal: Int get() = (total - cpIndex).coerceIn(1, total.coerceAtLeast(1))
        val nextCp: Int? get() = collectedCps.getOrNull(cpIndex)

        fun toResumeState(): BoxReverseAutoScan.ResumeState =
            BoxReverseAutoScan.ResumeState(collectedCps, cpIndex, saved, lastTapPoint,
                lastSavedLabel = lastSavedLabel, collectingCps = collectingCps, automaticIvStart = automaticIvStart)

        fun progressSummary(): String = buildString {
            append("評価保存 ${saved}体・残り ${remaining}/${total}体")
            val skipped = (total - remaining - saved).coerceAtLeast(0)
            if (skipped > 0) append("・保留／スキップ ${skipped}体")
        }

        fun nextTargetLabel(): String {
            val cp = nextCp?.let { "CP$it" } ?: "一覧でCP未認識"
            val position = if (nextCp == null) missingCpPosition(collectedCps, cpIndex) else boxPosition(cpIndex)
            return "${currentOrdinal}/${total}体目（$cp・$position）"
        }

        fun nextResumeHint(): String? {
            val parts = mutableListOf<String>()
            lastSavedLabel?.takeIf { it.isNotBlank() }?.let { parts += "直前保存: $it" }
            if (nextCp == null) {
                for (i in (cpIndex - 1) downTo 0) {
                    val cp = collectedCps[i]
                    if (cp != null) {
                        val ord = total - i
                        parts += "その先の目印（一覧CP） ${ord}体目・CP$cp"
                        break
                    }
                }
            }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" / ")
        }

        fun skipped(): State? {
            if (cpIndex <= 0) return null
            return copy(cpIndex = cpIndex - 1)
        }
    }

    fun load(): State? = runCatching {
        val raw = prefs.getString(KEY, null) ?: return null
        val obj = JSONObject(raw)
        val arr = obj.getJSONArray("cps")
        if (arr.length() == 0) return null
        val cps = List(arr.length()) { idx ->
            if (arr.isNull(idx)) null else arr.getInt(idx)
        }
        val cpIndex = obj.getInt("cpIndex")
        if (cpIndex !in cps.indices) return null
        val saved = obj.optInt("saved", 0).coerceAtLeast(0)
        val tap = if (obj.has("tapX") && obj.has("tapY")) {
            obj.getDouble("tapX").toFloat() to obj.getDouble("tapY").toFloat()
        } else null
        val lastSavedLabel = obj.optString("lastSavedLabel", "").takeIf { it.isNotBlank() }
        State(cps, cpIndex, saved, tap, lastSavedLabel,
            obj.optBoolean("collectingCps", false), obj.optBoolean("automaticIvStart", true))
    }.getOrNull()

    fun save(state: State): Boolean {
        if (state.collectedCps.isEmpty() || state.cpIndex !in state.collectedCps.indices) return false
        val cpsJson = JSONArray()
        for (cp in state.collectedCps) {
            if (cp == null) cpsJson.put(JSONObject.NULL) else cpsJson.put(cp)
        }
        val obj = JSONObject()
            .put("cps", cpsJson)
            .put("cpIndex", state.cpIndex)
            .put("saved", state.saved)
            .put("collectingCps", state.collectingCps)
            .put("automaticIvStart", state.automaticIvStart)
        state.lastTapPoint?.let { (x, y) ->
            obj.put("tapX", x.toDouble()).put("tapY", y.toDouble())
        }
        state.lastSavedLabel?.takeIf { it.isNotBlank() }?.let {
            obj.put("lastSavedLabel", it)
        }
        return prefs.edit().putString(KEY, obj.toString()).commit()
    }

    fun clear(): Boolean = prefs.edit().remove(KEY).commit()

    fun saveLastScanReport(report: String): Boolean =
        prefs.edit().putString(LAST_REPORT_KEY, report.take(150_000)).commit()

    fun loadLastScanReport(): String? =
        prefs.getString(LAST_REPORT_KEY, null)?.takeIf { it.isNotBlank() }

    companion object {
        fun boxPosition(index: Int): String =
            "一覧の開始位置から${index / 3 + 1}行目・${listOf("左", "中央", "右")[index % 3]}"

        fun missingCpPosition(cps: List<Int?>, index: Int): String {
            val row = index / 3
            val column = listOf("左", "中央", "右")[index % 3]
            if (row == 0) return "一覧の先頭行・$column"
            fun rowLabel(start: Int, end: Int): String? =
                cps.subList(start, end).takeIf { values -> values.any { it != null } }
                    ?.joinToString("／") { it?.let { cp -> "CP$cp" } ?: "未認識" }
            rowLabel((row - 1) * 3, row * 3)?.let { return "$it のすぐ下・$column" }
            rowLabel(row * 3, minOf((row + 1) * 3, cps.size))?.let { return "同じ行 $it・$column" }
            if ((row + 1) * 3 < cps.size) {
                rowLabel((row + 1) * 3, minOf((row + 2) * 3, cps.size))?.let {
                    return "$it のすぐ上・$column"
                }
            }
            return "近くにCPの目印なし・$column"
        }

        private const val KEY = "box_reverse_checkpoint_v1"
        private const val LAST_REPORT_KEY = "box_reverse_last_report_v1"
    }
}
