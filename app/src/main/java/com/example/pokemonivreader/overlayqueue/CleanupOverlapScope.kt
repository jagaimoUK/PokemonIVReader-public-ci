package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.PokemonCatalog
import java.util.Locale

/** Overapproximates the candidates so cleanup can continue only when the scopes are disjoint. */
internal class CleanupOverlapScope private constructor(
    private val dexes: Set<Int>,
    private val statuses: Set<String>,
    private val regions: Set<String>,
) {
    fun overlaps(other: CleanupOverlapScope): Boolean =
        dexes.any(other.dexes::contains) && statuses.any(other.statuses::contains) &&
            regions.any(other.regions::contains)

    companion object {
        private val regional = setOf("alola", "galar", "hisui", "paldea")
        private val specialStatuses = setOf("shadow", "purified")
        private val genders = setOf("male", "female", "genderless")
        private val sizes = setOf("xxs", "xs", "xl", "xxl")
        private val known = regional + specialStatuses + genders + sizes

        // These familiar filters can only narrow the set. Ignore them for the
        // conservative overlap estimate; keep them unchanged in the actual query.
        private val narrowOnly = Regex("(?:cp(?:[0-9]{1,5}(?:-[0-9]{0,5})?|-[0-9]{1,5})|[0-4](?:-[0-4])?(?:attack|defense|hp)|[0-4]\\*|favorite)")

        fun parse(query: String, catalog: PokemonCatalog, allowSupplement: Boolean = false): CleanupOverlapScope? {
            if (query.any { it in ",;:|\r\n" }) return null
            val terms = query.split('&').map(String::trim)
            val filters = terms.drop(1).map { it.lowercase(Locale.ROOT) }.toSet()
            if (filters.any {
                val term = it.removePrefix("!")
                "!$it" in filters || (term !in known && !narrowOnly.matches(term) &&
                    !(term.startsWith("#") && term.length > 1))
            }) return null
            fun candidates(values: Set<String>): Set<String>? {
                val included = filters.intersect(values)
                if (included.size > 1) return null
                val excluded = filters.mapNotNull { it.takeIf { it.startsWith("!") }?.drop(1) }.toSet()
                return ((included.ifEmpty { values }) - excluded).takeIf { it.isNotEmpty() }
            }
            val statuses = candidates(specialStatuses + "ordinary") ?: return null
            val regions = candidates(regional + "ordinary") ?: return null
            candidates(genders) ?: return null
            candidates(sizes + "ordinary") ?: return null
            val dexes = catalog.goSearchCleanupDexScope(terms.first()) ?: run {
                if (!allowSupplement) return null
                setOf(catalog.missingCleanupScope(terms.first(), terms.drop(1)) ?: return null)
            }
            return CleanupOverlapScope(dexes, statuses, regions)
        }
    }
}
