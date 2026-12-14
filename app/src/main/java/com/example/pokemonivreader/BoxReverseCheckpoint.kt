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
        val slotStatuses: Map<Int, BoxSlotStatus.Observation> = emptyMap(),
        val savedRecords: Map<Int, BoxReverseAutoScan.SavedSlotRecord> = emptyMap(),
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
                excludedSlots = excludedSlots, slotStatuses = slotStatuses, savedRecords = savedRecords)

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

    data class ArchivedEntry(
        val state: State,
        val archivedAtMs: Long,
    ) {
        fun historyLabel(): String {
            val time = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.JAPAN)
                .format(java.util.Date(archivedAtMs))
            return "$time・${state.progressSummary()}\n次: ${state.nextTargetLabel()}"
        }
    }

    fun load(): State? = loadFromKey(KEY)

    fun loadArchived(): State? =
        loadArchivedHistory().firstOrNull()?.state ?: loadFromKey(ARCHIVED_KEY)

    fun loadArchivedHistory(): List<ArchivedEntry> {
        val raw = prefs.getString(ARCHIVED_HISTORY_KEY, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { idx ->
                    val wrapper = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val stateObj = wrapper.optJSONObject("state") ?: return@mapNotNull null
                    val state = parseState(stateObj) ?: return@mapNotNull null
                    ArchivedEntry(state, wrapper.optLong("archivedAtMs", 0L))
                }.take(MAX_ARCHIVE_HISTORY)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return loadFromKey(ARCHIVED_KEY)?.let { listOf(ArchivedEntry(it, 0L)) } ?: emptyList()
    }

    private fun loadFromKey(key: String): State? = runCatching {
        val raw = prefs.getString(key, null) ?: return null
        parseState(JSONObject(raw))
    }.getOrNull()

    private fun parseState(obj: JSONObject): State? = runCatching {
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
        // Bad or legacy evidence cannot invalidate the user's existing read progress.
        val statuses = mutableMapOf<Int, BoxSlotStatus.Observation>()
        obj.optJSONArray("slotStatusesV1")?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val index = row.optInt("index", -1)
                val cp = row.optInt("cp", -1)
                if (cps.getOrNull(index) != cp) continue
                val evidence = when (row.optString("badge")) {
                    "SHADOW" -> setOf(BoxSlotStatus.SHADOW)
                    "PURIFIED" -> setOf(BoxSlotStatus.PURIFIED)
                    "CONFLICT" -> setOf(BoxSlotStatus.SHADOW, BoxSlotStatus.PURIFIED)
                    "MANUAL_NORMAL" -> emptySet()
                    else -> continue
                }
                val manual = BoxSlotStatus.entries.firstOrNull { it.name == row.optString("manualStatus") && it != BoxSlotStatus.UNKNOWN }
                val status = BoxSlotStatus.Observation(cp,
                    if (manual != null) emptySet() else evidence, manual)
                if (status.badge()?.name != row.optString("badge")) continue
                statuses[index] = status.withEarlier(statuses[index])
            }
        }
        val links = mutableMapOf<Int, BoxReverseAutoScan.SavedSlotRecord>()
        obj.optJSONArray("savedRecordsV1")?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val index = row.optInt("index", -1)
                val cp = row.optInt("cp", -1)
                val id = row.optString("recordId")
                if (index in links) { links[index] = BoxReverseAutoScan.SavedSlotRecord(-1, ""); continue }
                links[index] = BoxReverseAutoScan.SavedSlotRecord(cp, id)
            }
        }
        val validated = BoxReverseAutoScan.validateSavedRecords(cps, slots.orEmpty(), links)
        State(cps, cpIndex, saved, tap, lastSavedLabel, collectingCps,
            obj.optBoolean("collectionComplete", true), obj.optBoolean("uncollectedPage", false), slots,
            obj.optBoolean("pendingPage", false), excluded, statuses, validated)
    }.getOrNull()

    fun save(state: State): Boolean = saveToKey(KEY, state)

    // Never clear the active key if its archive was rejected (or the active
    // JSON could not be read). Existing history and reader records are separate.
    fun archiveActiveAndClear(): Boolean = runCatching {
        val active = load()
        if (active == null && prefs.contains(KEY)) return false
        if (active != null && !archive(active)) return false
        clear()
    }.getOrDefault(false)

    fun archive(state: State): Boolean {
        if (state.collectedCps.isEmpty()) return false
        val stateJson = serializeState(state) ?: return false
        val now = System.currentTimeMillis()
        val existing = loadArchivedHistory().filterNot {
            it.state.collectedCps == state.collectedCps &&
                it.state.cpIndex == state.cpIndex &&
                it.state.saved == state.saved &&
                it.state.collectingCps == state.collectingCps &&
                it.state.slotStatuses == state.slotStatuses && it.state.savedRecords == state.savedRecords
        }
        val updated = (listOf(ArchivedEntry(state, now)) + existing).take(MAX_ARCHIVE_HISTORY)
        val historyJson = JSONArray()
        for (entry in updated) {
            val encoded = serializeState(entry.state) ?: continue
            historyJson.put(
                JSONObject()
                    .put("archivedAtMs", entry.archivedAtMs)
                    .put("state", encoded)
            )
        }
        return prefs.edit()
            .putString(ARCHIVED_KEY, stateJson.toString())
            .putString(ARCHIVED_HISTORY_KEY, historyJson.toString())
            .commit()
    }

    fun restoreArchived(index: Int): State? = runCatching {
        val history = loadArchivedHistory()
        val target = history.getOrNull(index) ?: return null
        val active = load()
        if (active == null && prefs.contains(KEY)) return null
        val targetJson = serializeState(target.state) ?: return null
        // Swap the active plan and archive together; never overwrite active
        // before its replacement archive is included in the same edit.
        val remaining = history.filterIndexed { i, _ -> i != index }
            .filterNot { active != null && it.state == active }.let { others ->
                if (active != null && active != target.state) {
                    listOf(ArchivedEntry(active, System.currentTimeMillis())) + others
                } else others
            }.take(MAX_ARCHIVE_HISTORY)
        val editor = prefs.edit().putString(KEY, targetJson.toString())
        if (remaining.isEmpty()) {
            editor.remove(ARCHIVED_KEY).remove(ARCHIVED_HISTORY_KEY)
        } else {
            val historyJson = JSONArray()
            for (entry in remaining) {
                val encoded = serializeState(entry.state) ?: return null
                historyJson.put(
                    JSONObject()
                        .put("archivedAtMs", entry.archivedAtMs)
                        .put("state", encoded)
                )
            }
            val firstJson = serializeState(remaining.first().state) ?: return null
            editor.putString(ARCHIVED_KEY, firstJson.toString())
            editor.putString(ARCHIVED_HISTORY_KEY, historyJson.toString())
        }
        if (editor.commit()) target.state else null
    }.getOrNull()

    private fun serializeState(state: State): JSONObject? {
        if (state.cpIndex !in state.collectedCps.indices && !(state.collectingCps && state.cpIndex == -1)) return null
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
        val statuses = BoxSlotStatus.checkpointEvidence(state.collectedCps, state.slotStatuses)
        if (statuses.isNotEmpty()) {
            val rows = JSONArray()
            for ((index, observation) in statuses.toSortedMap()) {
                rows.put(JSONObject().put("index", index).put("cp", observation.cp)
                    .put("badge", observation.badge()?.name).apply {
                        observation.manualStatus?.let { put("manualStatus", it.name) }
                    })
            }
            obj.put("slotStatusesV1", rows)
        }
        val links = BoxReverseAutoScan.validateSavedRecords(state.collectedCps, state.readSlots.orEmpty(), state.savedRecords)
        if (links.isNotEmpty()) {
            val rows = JSONArray()
            for ((index, link) in links.toSortedMap()) {
                rows.put(JSONObject().put("index", index).put("cp", link.cp).put("recordId", link.recordId))
            }
            obj.put("savedRecordsV1", rows)
        }
        obj.put("pendingPage", state.pendingPage)
        state.lastTapPoint?.let { (x, y) ->
            obj.put("tapX", x.toDouble()).put("tapY", y.toDouble())
        }
        state.lastSavedLabel?.takeIf { it.isNotBlank() }?.let {
            obj.put("lastSavedLabel", it)
        }
        return obj
    }

    private fun saveToKey(key: String, state: State): Boolean {
        val obj = serializeState(state) ?: return false
        return prefs.edit().putString(key, obj.toString()).commit()
    }

    // Completed plans are separate from the two recovery archives.
    fun saveCompletedReview(state: State, localCoverage: BoxProvisionalCapture.Receipt? = null): Boolean {
        if (!isCompletedReview(state)) return false
        val obj = serializeState(state) ?: return false
        if (localCoverage != null && validLocalCoverage(state, localCoverage)) {
            BoxProvisionalCapture.encode(localCoverage)?.let { obj.put("localBoxCoverageV1", it) }
        }
        return prefs.edit().putString(COMPLETED_REVIEW_KEY, obj.toString()).commit()
    }

    private fun isCompletedReview(state: State) =
        state.collectionComplete && state.collectingCps && state.remaining == 0 && state.savedRecords.isNotEmpty()

    private fun validLocalCoverage(state: State, receipt: BoxProvisionalCapture.Receipt): Boolean {
        if (!isCompletedReview(state) || state.cpIndex != -1 || state.pendingPage ||
            state.uncollectedPage || state.excludedSlots.isNotEmpty() || state.collectedCps.isEmpty() ||
            state.collectedCps.any { it == null || it !in 1..10000 }) return false
        val slots = state.collectedCps.indices.toSet()
        if (state.readSlots != slots || receipt.rows.isEmpty()) return false
        val known = BoxReverseAutoScan.validateSavedRecords(state.collectedCps, slots, state.savedRecords)
        if (known.size != state.savedRecords.size) return false
        if (BoxProvisionalCapture.isVerifiedEmptyCandidate(receipt)) {
            return known.keys == slots && receipt.rows.size == slots.size &&
                receipt.rows.all { row ->
                    row.dex != null && known[row.slot]?.let { it.cp == row.cp && it.recordId == row.id } == true
                }
        }
        val provisional = receipt.rows.associateBy { it.slot }
        if (provisional.size != receipt.rows.size ||
            known.any { (i, link) -> provisional[i]?.let { it.id != link.recordId || it.cp != link.cp } == true } ||
            known.keys + provisional.keys != slots ||
            receipt.rows.any { state.collectedCps.getOrNull(it.slot) != it.cp }) return false
        val ids = known.filterKeys { it !in provisional }.values.map { it.recordId } + receipt.rows.map { it.id }
        return ids.toSet().size == ids.size
    }

    /** Only the completed archive can provide the local proof; legacy restore remains unchanged. */
    fun loadCompletedLocalCoverage(batch: String, generation: String): BoxProvisionalCapture.Receipt? = runCatching {
        val obj = JSONObject(prefs.getString(COMPLETED_REVIEW_KEY, null) ?: return null)
        val state = parseState(obj) ?: return null
        val receipt = BoxProvisionalCapture.decode(obj.optString("localBoxCoverageV1"), batch, generation) ?: return null
        receipt.takeIf { validLocalCoverage(state, it) }
    }.getOrNull()


    fun loadCompletedReview(): State? = loadFromKey(COMPLETED_REVIEW_KEY)?.takeIf {
        it.collectionComplete && it.collectingCps && it.remaining == 0 && it.savedRecords.isNotEmpty()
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
        private const val ARCHIVED_HISTORY_KEY = "box_reverse_checkpoint_history_v1"
        private const val LAST_REPORT_KEY = "box_reverse_last_report_v1"
        private const val COMPLETED_REVIEW_KEY = "box_reverse_completed_review_v1"
        private const val MAX_ARCHIVE_HISTORY = 2
    }
}
