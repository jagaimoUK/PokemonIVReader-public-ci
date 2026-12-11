package com.example.pokemonivreader

import java.text.Normalizer

/** Height-field evidence is not a live Pokémon GO inventory or identity check. */
internal object ReaderTallest {
    const val TAGGED = "#tallest"
    private val marker = Regex("""(?<![\p{L}\d])T\s*A\s*L\s*L\s*E\s*S\s*T(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val ja = Regex("""(?:一|1)番背が高い|背が(?:一|1)番高い""")
    private val normal = Regex("""(?<![\p{L}\d])HEIGHT(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val region = Regex("!?(?:alola|galar|hisui|paldea)")

    fun hasMarker(raw: String): Boolean {
        val folded = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        if (normal.containsMatchIn(folded)) return false
        return marker.containsMatchIn(folded) || ja.containsMatchIn(folded.replace(Regex("\\s+"), ""))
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
