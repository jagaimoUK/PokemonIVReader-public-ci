package com.example.pokemonivreader

import kotlinx.coroutines.CancellationException

/** Do not clear the previous recording or analysis until the new source is readable. */
internal suspend fun <T> replaceRecordingAfterInspection(
    inspect: suspend () -> T,
    commit: (T) -> Unit,
    reject: () -> Unit,
): Boolean {
    val inspected = try {
        inspect()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        reject()
        return false
    }
    commit(inspected)
    return true
}

internal class BattleClipPublishUncertain : IllegalStateException(
    "保存結果を確認できません。重複を避けるため再保存を保留します。保存済みの試合を確認してください。",
)
internal class BattleClipBoundaryConflict : IllegalStateException(
    "別々の試合が同じ書き出し範囲になります。重複を避けるため、範囲を調整してください。",
)
internal class BattleReviewPublishUncertain : IllegalStateException(
    "分析ファイルの保存結果を確認できません。同じ保存は保留します。保存先を確認してください。",
)

/** Source-selection lifetime only. A new explicit source selection discards this
 * in-memory receipt ledger. It does not deduplicate across process/device/source.
 * Track both requested and actually encoded ranges, as keyframe widening can make
 * different requests refer to the same clip. An unknown publication is not retryable. */
internal class BattleClipSaveLedger<T : Any> {
    private data class Range(val start: Long, val end: Long)
    private data class Receipt<T>(val encoded: Range, val value: T)
    private val requested = mutableMapOf<Range, Receipt<T>>()
    private val encoded = mutableMapOf<Range, T>()
    private val uncertainRequested = mutableSetOf<Range>()
    private val uncertainEncoded = mutableSetOf<Range>()
    private fun request(plan: BattleClipPlan) = Range(plan.requestedStartUs, plan.requestedEndUs)
    private fun actual(plan: BattleClipPlan) = Range(plan.startUs, plan.endUs)

    fun findRequested(start: Long, end: Long): T? = requested[Range(start, end)]?.value
    fun uncertainRequested(start: Long, end: Long): Boolean = Range(start, end) in uncertainRequested
    fun find(plan: BattleClipPlan): T? {
        val prior = requested[request(plan)]
        // If the same selected source now resolves to different encoded
        // boundaries, we cannot safely claim it is the old saved recording.
        if (prior != null && prior.encoded != actual(plan)) throw BattleClipPublishUncertain()
        if (prior != null) return prior.value
        val encodedValue = encoded[actual(plan)] ?: return null
        val overlappingRequest = requested.any { (range, receipt) ->
            receipt.encoded == actual(plan) && range.start < plan.requestedEndUs && plan.requestedStartUs < range.end
        }
        // Two disjoint matches in one oversized GOP must not be presented as
        // two successfully exported matches when only one file exists.
        if (!overlappingRequest) throw BattleClipBoundaryConflict()
        return encodedValue
    }
    fun uncertain(plan: BattleClipPlan): Boolean = request(plan) in uncertainRequested || actual(plan) in uncertainEncoded
    fun markUncertain(plan: BattleClipPlan) {
        uncertainRequested += request(plan)
        uncertainEncoded += actual(plan)
    }
    fun record(plan: BattleClipPlan, value: T) {
        require(!uncertain(plan))
        require(find(plan)?.let { it == value } != false) { "Conflicting clip save receipt" }
        require(encoded[actual(plan)]?.let { it == value } != false) { "Conflicting encoded clip receipt" }
        requested[request(plan)] = Receipt(actual(plan), value)
        encoded[actual(plan)] = value
    }
    fun clear() {
        requested.clear(); encoded.clear(); uncertainRequested.clear(); uncertainEncoded.clear()
    }
}

/** Exact result and selected destination. Never silently re-create a receipt whose
 * file can no longer be verified; the caller asks the owner to check it. */
internal class BattleReviewSaveLedger<K : Any> {
    private val receipts = mutableMapOf<K, String>()
    private val uncertain = mutableSetOf<K>()
    fun find(key: K): String? = receipts[key]
    fun uncertain(key: K) = key in uncertain
    fun markUncertain(key: K) { uncertain += key }
    fun record(key: K, receipt: String) {
        require(key !in uncertain)
        require(receipts[key]?.let { it == receipt } != false)
        receipts[key] = receipt
    }
    fun clear() { receipts.clear(); uncertain.clear() }
}
