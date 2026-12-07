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
        val collectionComplete: Boolean = true,
        val uncollectedPage: Boolean = false,
        val readSlots: Set<Int>? = null,
        val pendingPage: Boolean = false,
        val excludedSlots: Set<Int> = emptySet(),
    ) {
        val total: Int get() = collectedCps.size
        val remaining: Int get() = readSlots?.let { slots ->
            collectedCps.indices.count { it !in slots && it !in excludedSlots }
        } ?: if (cpIndex < 0) 0 else (0..cpIndex.coerceAtMost(total - 1)).count { it !in excludedSlots }
        val currentOrdinal: Int get() = (total - cpIndex).coerceIn(1, total.coerceAtLeast(1))
        val nextCp: Int? get() = collectedCps.getOrNull(cpIndex)

        fun toResumeState(): BoxReverseAutoScan.ResumeState =
            BoxReverseAutoScan.ResumeState(collectedCps, cpIndex, saved, lastTapPoint,
                lastSavedLabel = lastSavedLabel, collectingCps = collectingCps, collectionComplete = collectionComplete,
                uncollectedPage = uncollectedPage, readSlots = readSlots, pendingPage = pendingPage,
                excludedSlots = excludedSlots)

        fun progressSummary(): String = buildString {
            if (collectingCps) {
                val missingCount = collectedCps.indices.count { collectedCps[it] == null && it !in excludedSlots }
                append("一覧CP ${collectedCps.count { it != null }}件・未認識 ${missingCount}件")
                if (!collectionComplete || uncollectedPage) append("・未収集あり")
                append("・評価保存 ${saved}体")
                return@buildString
            }
            append("評価保存 ${saved}体・残り ${remaining}/${total}体")
            val skipped = (total - remaining - saved - excludedSlots.count { it in collectedCps.indices }).coerceAtLeast(0)
            if (skipped > 0) append("・保留／スキップ ${skipped}体")
        }

        fun nextTargetLabel(): String {
            if (collectingCps) return if (cpIndex in collectedCps.indices) {
                missingCpPosition(collectedCps, cpIndex)
            } else "ボックス一覧のCP収集"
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

    fun load(): State? = loadFromKey(KEY)

    fun loadArchived(): State? = loadFromKey(ARCHIVED_KEY)

    private fun loadFromKey(key: String): State? = runCatching {
        val raw = prefs.getString(key, null) ?: return null
        val obj = JSONObject(raw)
        val arr = obj.getJSONArray("cps")
        val cps = List(arr.length()) { idx ->
            if (arr.isNull(idx)) null else arr.getInt(idx)
        }
        val cpIndex = obj.getInt("cpIndex")
        val collectingCps = obj.optBoolean("collectingCps", false)
        if (cpIndex !in cps.indices && !(collectingCps && cpIndex == -1)) return null
        val saved = obj.optInt("saved", 0).coerceAtLeast(0)
        val tap = if (obj.has("tapX") && obj.has("tapY")) {
            obj.getDouble("tapX").toFloat() to obj.getDouble("tapY").toFloat()
        } else null
        val lastSavedLabel = obj.optString("lastSavedLabel", "").takeIf { it.isNotBlank() }
        val slots = obj.optJSONArray("readSlots")?.let { records ->
            (0 until records.length()).map { records.getInt(it) }.filter { it in cps.indices }.toSet()
        }
        val excluded = obj.optJSONArray("excludedSlots")?.let { records ->
            (0 until records.length()).map { records.getInt(it) }.filter { it in cps.indices }.toSet()
        }.orEmpty()
        State(cps, cpIndex, saved, tap, lastSavedLabel, collectingCps,
            obj.optBoolean("collectionComplete", true), obj.optBoolean("uncollectedPage", false), slots,
            obj.optBoolean("pendingPage", false), excluded)
    }.getOrNull()

    fun save(state: State): Boolean = saveToKey(KEY, state)

    fun archive(state: State): Boolean = saveToKey(ARCHIVED_KEY, state)

    private fun saveToKey(key: String, state: State): Boolean {
        if (state.cpIndex !in state.collectedCps.indices && !(state.collectingCps && state.cpIndex == -1)) return false
        val cpsJson = JSONArray()
        for (cp in state.collectedCps) {
            if (cp == null) cpsJson.put(JSONObject.NULL) else cpsJson.put(cp)
        }
        val obj = JSONObject()
            .put("cps", cpsJson)
            .put("cpIndex", state.cpIndex)
            .put("saved", state.saved)
            .put("collectingCps", state.collectingCps)
            .put("collectionComplete", state.collectionComplete)
            .put("uncollectedPage", state.uncollectedPage)
        state.readSlots?.let { obj.put("readSlots", JSONArray(it.sorted())) }
        if (state.excludedSlots.isNotEmpty()) {
            obj.put("excludedSlots", JSONArray(state.excludedSlots.filter { it in state.collectedCps.indices }.sorted()))
        }
        obj.put("pendingPage", state.pendingPage)
        state.lastTapPoint?.let { (x, y) ->
            obj.put("tapX", x.toDouble()).put("tapY", y.toDouble())
        }
        state.lastSavedLabel?.takeIf { it.isNotBlank() }?.let {
            obj.put("lastSavedLabel", it)
        }
        return prefs.edit().putString(key, obj.toString()).commit()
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
            if (index !in cps.indices) return "一覧のCPを目印にしてください"
            val row = index / 3
            val column = listOf("左", "中央", "右")[index % 3]
            val anchors = (row - 1..row + 1).mapNotNull { nearby ->
                if (nearby < 0) return@mapNotNull null
                val values = (0..2).mapNotNull { col ->
                    val slot = nearby * 3 + col
                    cps.getOrNull(slot)?.takeIf { slot != index }?.let { "${listOf("左", "中", "右")[col]}CP$it" }
                }
                if (values.isEmpty()) null else {
                    val position = when {
                        nearby < row -> "上"
                        nearby > row -> "下"
                        else -> "同じ行"
                    }
                    "$position ${values.joinToString("／")}"
                }
            }
            val target = cps[index]?.let { "CP$it・" }.orEmpty()
            return "$target${column}列（${anchors.joinToString("、").ifEmpty { "周囲のCP未認識" }}）"
        }

        private const val KEY = "box_reverse_checkpoint_v1"
        private const val ARCHIVED_KEY = "box_reverse_checkpoint_archived_v1"
        private const val LAST_REPORT_KEY = "box_reverse_last_report_v1"
    }
}
