package com.example.pokemonivreader

import android.content.Context
import com.example.pokemonivreader.overlayqueue.OverlayQueueStore
import java.text.Normalizer

/** Height-field evidence is not a live Pokémon GO inventory or identity check. */
internal object ReaderTallest {
    const val TAGGED = "#tallest"
    private val marker = Regex("""(?<![\p{L}\d])T\s*A\s*L\s*L\s*E\s*S\s*T(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val ja = Regex("""(?:一|1)番背が高い|背が(?:一|1)番高い""")
    private val normal = Regex("""(?<![\p{L}\d])HEIGHT(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val jaNormal = Regex("""(?:高さ|たかさ)""")
    private val region = Regex("!?(?:alola|galar|hisui|paldea)")

    fun hasMarker(raw: String): Boolean {
        val folded = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        if (normal.containsMatchIn(folded)) return false
        return marker.containsMatchIn(folded) || ja.containsMatchIn(folded.replace(Regex("\\s+"), ""))
    }

    /** Null means there is no usable observation, including conflicting readings. */
    fun heightStatus(raw: String): Boolean? {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val tallest = hasMarker(normalized)
        val height = normal.containsMatchIn(normalized) || jaNormal.containsMatchIn(normalized)
        return when {
            tallest && !height -> true
            height && !marker.containsMatchIn(normalized) && !ja.containsMatchIn(normalized) -> false
            else -> null
        }
    }

    fun observedCps(context: Context): Set<Int> {
        val store = OverlayQueueStore(context)
        return try {
            AutoIvRecords.tallestCps(context) + store.tallestCps()
        } finally {
            store.close()
        }
    }

    /** GO search cannot exclude an untagged height marker. Protect its observed CP. */
    fun protectCleanup(query: String, observedCps: Set<Int>): String? {
        if (observedCps.isEmpty()) return query
        if (observedCps.any { it !in 1..10000 } || query.any { it in "|\n\r" }) return null
        val terms = query.split('&')
        val exact = terms.mapNotNull { Regex("(?i)cp([0-9]{1,5})").matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
        if (exact.isNotEmpty()) return query.takeUnless { exact.any { cp -> cp in observedCps } }
        val existing = terms.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
        return (listOf(query) + observedCps.sorted().map { "!cp$it" }.filterNot { it in existing })
            .joinToString("&").takeIf { it.length <= 2000 }
    }

    fun previousSearch(candidate: String, currentCp: Int): String =
        candidate.split('&').filterNot {
            it == "cp$currentCp" || it == "!$TAGGED" || Regex("[0-4](?:attack|defense|hp)").matches(it)
        }.plus(listOf(TAGGED, "!cp$currentCp")).joinToString("&")

    fun isPreviousSearch(query: String): Boolean {
        val terms = query.split('&')
        if (!Regex("[1-9][0-9]{0,4}").matches(terms.first())) return false
        val filters = terms.drop(1)
        return filters.count { it == TAGGED } == 1 && filters.count { Regex("!cp[0-9]{1,5}").matches(it) } == 1 &&
            filters.all { it == TAGGED || Regex("!cp[0-9]{1,5}").matches(it) ||
                it in setOf("shadow", "!shadow", "purified", "!purified") || region.matches(it) }
    }

    fun <T> replaceTag(
        current: T,
        previous: List<T>,
        apply: (T, Boolean, (Boolean, String) -> Unit) -> Boolean,
        done: (Boolean, String) -> Unit,
    ) {
        fun removePrevious(index: Int) {
            if (index == previous.size) {
                done(true, "tallest タグの更新が完了しました")
                return
            }
            if (!apply(previous[index], false) { ok, reason ->
                if (ok) removePrevious(index + 1) else done(false, "新しいタグは確認済みです。$reason")
            }) done(false, "新しいタグは確認済みです。ユーザー補助が無効です")
        }
        if (!apply(current, true) { ok, reason ->
            if (ok) removePrevious(0) else done(false, reason)
        }) done(false, "タグ更新には読み取りアプリのユーザー補助を有効にしてください")
    }

    /** Candidate search only. IV buckets and CP can match more than one individual. */
    fun candidateSearch(
        dex: Int, cp: Int, a: Int, d: Int, h: Int, shadow: Boolean, regionTerms: List<String>, status: String? = null,
    ): String? {
        if (dex !in 1..99999 || cp !in 1..10000 || listOf(a,d,h).any { it !in 0..15 } ||
            regionTerms.any { !region.matches(it) } || regionTerms.size != regionTerms.distinct().size ||
            regionTerms.any { it.startsWith('!') && it.drop(1) in regionTerms } ||
            regionTerms.count { !it.startsWith('!') } > 1) return null
        fun bucket(iv: Int): Int = when (iv) {
            0 -> 0
            in 1..5 -> 1
            in 6..10 -> 2
            in 11..14 -> 3
            else -> 4
        }
        val scope = when (status) {
            "normal" -> if (shadow) return null else listOf("!shadow", "!purified")
            "purified" -> if (shadow) return null else listOf("purified")
            "shadow" -> if (!shadow) return null else listOf("shadow")
            null -> listOf(if (shadow) "shadow" else "!shadow")
            else -> return null
        }
        return (listOf(dex.toString(), "cp$cp", "${bucket(a)}attack", "${bucket(d)}defense",
            "${bucket(h)}hp") + scope + regionTerms + "!$TAGGED")
            .joinToString("&")
    }
}
