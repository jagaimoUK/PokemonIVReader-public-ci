package com.example.pokemonivreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local, offline catalog. Generate full catalog with tools/build_catalog.py.
 * Form differences are NEVER silently inferred from Japanese base names.
 */
internal class PokemonCatalog private constructor(array: JSONArray, rankingProvider: () -> RankingEligibility) {
    constructor(context: Context) : this(CatalogUpdates.read(context), { RankingEligibility.get(context) })
    /** Data-only index, also used to verify an update before activation. */
    internal constructor(array: JSONArray) : this(array, { error("評価にはランキングが必要です") })
    data class Species(
        val id: String,
        val japanese: String,
        val form: String,
        val stats: EvolutionMath.Stats,
        val evolvesTo: List<String>,
        val label: String = "",
        val englishNames: List<String> = emptyList(),
        val types: Set<String> = emptySet(),
        val gender: GenderRecognizer.Gender = GenderRecognizer.Gender.UNKNOWN,
        val nextGender: Map<String, GenderRecognizer.Gender> = emptyMap(),
        val evolutionNote: String = ""
    ) {
        val displayName: String get() = PumpkinForms.displayName(id) ?: label.ifBlank {
            if (form == "normal") japanese else "$japanese（${formLabel(form)}）"
        }
    }
    data class Resolution(val species: Species?, val message: String)
    data class EvolutionDecision(
        val eligible: List<String>,
        val borderline: List<String>,
        val excluded: List<String>,
        val genderPending: List<String> = emptyList(),
        val cpExcluded: List<String> = emptyList()
    )
    private val byId: Map<String, Species>
    private val dexById: Map<String, Int>
    private val knownDexNumbers: Set<Int>
    private val byName: Map<String, List<Species>>
    private val byEnglishName: Map<String, List<Species>>
    private val byGenderAlias: Map<String, List<Species>>
    private val namesByLength: List<String>
    private val byDisplayName: Map<String, List<Species>>
    private val ranking by lazy(rankingProvider)
    val rankingProblem: String get() = ranking.problem
    val speciesCount: Int get() = byId.size

    init {
        val list = mutableListOf<Species>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val stats = item.optJSONArray("stats") ?: continue
            if (stats.length() < 3) continue
            val evolutions = item.optJSONArray("next") ?: JSONArray()
            val english = item.optJSONArray("englishNames") ?: JSONArray()
            val types = item.optJSONArray("types") ?: JSONArray()
            list += Species(
                item.optString("id"), item.optString("ja"), item.optString("form", "normal"),
                EvolutionMath.Stats(stats.optInt(0), stats.optInt(1), stats.optInt(2)),
                (0 until evolutions.length()).map { evolutions.optString(it) },
                item.optString("display"),
                (0 until english.length()).map { english.optString(it) }.filter(String::isNotBlank),
                (0 until types.length()).map { types.optString(it) }.filter(String::isNotBlank).toSet(),
                GenderRecognizer.Gender.fromStored(item.optString("gender")),
                item.optJSONObject("nextGender")?.let { rules ->
                    rules.keys().asSequence().associateWith { GenderRecognizer.Gender.fromStored(rules.optString(it)) }
                } ?: emptyMap(), item.optString("evolutionNote")
            )
        }
        byId = list.filter { it.id.isNotBlank() && it.japanese.isNotBlank() }.associateBy { it.id }
        dexById = buildMap {
            for (i in 0 until array.length()) {
                val row = array.optJSONObject(i) ?: continue
                val dex = row.optInt("dex", -1)
                if (dex > 0) put(row.optString("id"), dex)
            }
        }
        knownDexNumbers = dexById.values.toSet()
        byName = byId.values.groupBy { normalize(it.japanese) }
        namesByLength = byName.keys.sortedByDescending { it.length }
        byDisplayName = byId.values.groupBy { normalize(it.displayName) }
        // Explicit aliases cover punctuation and forms. Base English names map
        // to ALL corresponding forms, so a bare name never guesses a form.
        // Old nine-species dictionaries remain compatible via their English IDs.
        byEnglishName = byId.values.flatMap { species ->
            val baseId = if (species.form in setOf("alolan", "galarian", "hisuian", "paldean")) {
                species.id.removeSuffix("_${species.form}")
            } else species.id
            species.englishNames.ifEmpty { listOf(baseId) }
                .map { normalizeEnglish(it) to species }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.distinctBy { it.id } }
        // Missing symbols retain all candidates. Only observed gender/type can disambiguate.
        byGenderAlias = byId.values.flatMap { species ->
            (species.englishNames + species.japanese + species.displayName)
                .flatMap(PokemonNameKey::genderAliases).distinct().map { it to species }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.distinctBy { it.id } }

    }

    fun findById(id: String): Species? = byId[id]

    /** Exact species tokens only: never accept a broad GO filter as a Pokémon name. */
    fun isKnownGoSearchSpecies(token: String): Boolean {
        val name = token.trim()
        if (name.isEmpty()) return false
        val dex = name.toIntOrNull()
        if (dex != null) return dex in knownDexNumbers
        val english = normalizeEnglish(name)
        return byId.containsKey(name.lowercase(java.util.Locale.ROOT)) ||
            byEnglishName.containsKey(english) || byGenderAlias.containsKey(english) ||
            byName.containsKey(normalize(name)) || byDisplayName.containsKey(normalize(name))
    }

    private fun genderFromFilters(filters: List<String>): GenderRecognizer.Gender? {
        val terms = filters.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
        val hasFemale = "female" in terms
        val hasMale = "male" in terms
        return when {
            hasFemale && !hasMale -> GenderRecognizer.Gender.FEMALE
            hasMale && !hasFemale -> GenderRecognizer.Gender.MALE
            else -> null
        }
    }

    /** A bulk operation must use one exact GO species, even if a name also matches a nickname. */
    fun goSearchDexNumber(token: String, filters: List<String> = emptyList()): Int? {
        val name = token.trim()
        if (name.isEmpty()) return null
        name.toIntOrNull()?.let { return it.takeIf(knownDexNumbers::contains) }
        val matches = goSearchSpeciesMatches(name)
        val numbers = matches.map { dexById[it.id] }.distinct()
        numbers.singleOrNull()?.let { return it }
        val expectedGender = genderFromFilters(filters) ?: return null
        return matches.filter { it.gender == expectedGender }.map { dexById[it.id] }.distinct().singleOrNull()
    }

    /** Fill only a missing ordinary source number. Never infer a form or expand it to a family. */
    internal fun missingCleanupDex(token: String, filters: List<String>): Int? {
        if (filters.any { it.trim().lowercase(java.util.Locale.ROOT) in setOf("alola", "galar", "hisui", "paldea") })
            return null
        val name = token.trim()
        val source = goSearchSpeciesMatches(name).singleOrNull() ?: return null
        if (source.id in dexById || source.form != "normal") return null
        val (number, ja, en) = cleanupSupplement[source.id] ?: return null
        if (number in knownDexNumbers || source.japanese != ja || source.englishNames.firstOrNull() != en)
            return null
        return number.takeIf { name == ja || name.equals(en, true) }
    }

    internal fun missingCleanupScope(token: String, filters: List<String>): Int? {
        val numeric = token.toIntOrNull() ?: return missingCleanupDex(token, filters)
        val source = cleanupSupplement.values.singleOrNull { it.first == numeric } ?: return null
        return missingCleanupDex(source.second, filters)
    }

    private fun goSearchSpeciesMatches(name: String): List<Species> {
        val english = normalizeEnglish(name)
        val japanese = normalize(name)
        return (listOfNotNull(byId[name.lowercase(java.util.Locale.ROOT)]) +
            byEnglishName[english].orEmpty() + byGenderAlias[english].orEmpty() +
            byName[japanese].orEmpty() + byDisplayName[japanese].orEmpty()).distinctBy { it.id }
    }

    private fun cleanEnglishSpeciesName(species: Species): String? =
        species.englishNames.firstOrNull { name ->
            name.isNotBlank() && !name.contains('_') && !name.contains('(') && !name.contains(')') &&
                name.none { it in "&!,;:|\r\n" }
        }

    internal fun goEnglishSpeciesName(species: Species): String? =
        if (species.id == "flabebe") "Flabébé" else cleanEnglishSpeciesName(species)

    internal fun goRegionalFiltersForSpecies(species: Species): List<String> {
        val regionsByForm = mapOf("alolan" to "alola", "galarian" to "galar",
            "hisuian" to "hisui", "paldean" to "paldea")
        regionsByForm[species.form]?.let { return listOf(it) }
        val dex = dexById[species.id] ?: return emptyList()
        return byId.values.asSequence()
            .filter { dexById[it.id] == dex }
            .mapNotNull { regionsByForm[it.form] }
            .distinct().sorted().map { "!$it" }.toList()
    }

    /** Older exports omit an explicit regional term for the ordinary source form. */
    internal fun cleanupSourceRegionalFilters(dex: Int?, terms: List<String>): List<String> {
        val regions = setOf("alola", "galar", "hisui", "paldea")
        if (dex == null || terms.any { it.trim().removePrefix("!").lowercase(java.util.Locale.ROOT) in regions })
            return emptyList()
        val normal = byId.values.firstOrNull { it.form == "normal" && dexById[it.id] == dex }
        return normal?.let(::goRegionalFiltersForSpecies).orEmpty()
    }

    /** Human-readable GO search token, preserving the imported language where possible.
     * Numeric IDs convert only when the target GO display language is explicitly known (ja/en).
     * Never fall back to Locale.getDefault() or guess a nickname/form. */
    fun goSearchSpeciesName(
        token: String,
        locale: java.util.Locale? = null,
        filters: List<String> = emptyList(),
    ): String? {
        val number = goSearchDexNumber(token, filters) ?: return null
        val name = token.trim()
        val exactMatch = byId.containsKey(name.lowercase(java.util.Locale.ROOT)) ||
            byEnglishName.containsKey(normalizeEnglish(name)) ||
            byName.containsKey(normalize(name)) || byDisplayName.containsKey(normalize(name))
        if (name.toIntOrNull() == null && !name.contains('_') && !name.contains('(') &&
            !name.contains(')') && exactMatch) return name
        if (name.toIntOrNull() == null && !exactMatch && genderFromFilters(filters) == null) return null
        val language = locale?.language?.lowercase(java.util.Locale.ROOT) ?: return null
        val allRows = byId.values.filter { dexById[it.id] == number }
        val gender = genderFromFilters(filters)
        val rows = if (gender != null && allRows.any { it.gender != GenderRecognizer.Gender.UNKNOWN })
            allRows.filter { it.gender == gender || it.gender == GenderRecognizer.Gender.UNKNOWN }
        else allRows
        return when (language) {
            "ja" -> rows.map { it.japanese }.filter { it.isNotBlank() }.distinct().singleOrNull()
            "en" -> rows.mapNotNull(::cleanEnglishSpeciesName)
                .distinctBy { it.lowercase(java.util.Locale.ROOT) }.singleOrNull()
            else -> null
        }
    }

    /** Disambiguate a species-name prefix from longer base species names in the same language. */
    fun goSearchPrefixExclusions(
        token: String,
        locale: java.util.Locale? = null,
        filters: List<String> = emptyList(),
    ): List<String> {
        val dex = goSearchDexNumber(token, filters) ?: return emptyList()
        val resolved = goSearchSpeciesName(token, locale, filters)?.trim() ?: return emptyList()
        val prefix = resolved.lowercase(java.util.Locale.ROOT)
        if (prefix.isEmpty()) return emptyList()
        val japaneseScript = resolved.any {
            Character.UnicodeScript.of(it.code) in setOf(
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HAN,
            )
        }
        val latinScript = resolved.any { it in 'a'..'z' || it in 'A'..'Z' }
        if (!japaneseScript && !latinScript) return emptyList()
        return byId.values.asSequence().filter { dexById[it.id] != dex }
            .mapNotNull { species ->
                if (japaneseScript) species.japanese.takeIf {
                    it.isNotBlank() && it.none { c -> c in "&!,;|\r\n" }
                } else cleanEnglishSpeciesName(species)
            }
            .filter { name ->
                name.length > prefix.length && name.lowercase(java.util.Locale.ROOT).startsWith(prefix)
            }.distinctBy { it.lowercase(java.util.Locale.ROOT) }.take(20).toList()
    }

    /** A mixed regional Pokédex entry needs an explicit GO form scope before removing tags. */
    fun hasSafeRegionalResetScope(token: String, filters: List<String>): Boolean {
        val dex = goSearchDexNumber(token, filters) ?: return false
        val regionsByForm = mapOf("alolan" to "alola", "galarian" to "galar",
            "hisuian" to "hisui", "paldean" to "paldea")
        val regions = byId.values.asSequence().filter { dexById[it.id] == dex }
            .mapNotNull { regionsByForm[it.form] }.toSet()
        if (regions.isEmpty()) return true
        val terms = filters.map { it.lowercase(java.util.Locale.ROOT) }.toSet()
        val included = terms.intersect(regionsByForm.values.toSet())
        if (included.isNotEmpty()) return included.size == 1 && included.single() in regions &&
            "!${included.single()}" !in terms
        return regions.all { "!$it" in terms }
    }

    /** A '+' reset is safe only for a fully normal-form family, including ALL descendants. */
    private fun verifiedGoEvolutionRoot(token: String, filters: List<String> = emptyList()): Species? {
        val raw = token.trim()
        if (raw.isBlank() || raw.contains('(') || raw.contains('_')) return null
        val matches = raw.toIntOrNull()?.let { dex ->
            byId.values.filter { dexById[it.id] == dex }
        } ?: byId.values.filter { species ->
            species.japanese == raw || species.englishNames.firstOrNull()?.equals(raw, ignoreCase = true) == true
        }.ifEmpty {
            goSearchDexNumber(raw, filters)?.let { dex -> byId.values.filter { dexById[it.id] == dex } }.orEmpty()
        }
        var current = matches.singleOrNull() ?: return null
        val visited = mutableSetOf<String>()
        while (true) {
            if (!visited.add(current.id) || current.form != "normal") return null
            val parents = byId.values.filter { current.id in it.evolvesTo }
            if (parents.isEmpty()) break
            current = parents.singleOrNull() ?: return null
        }
        if (current.evolvesTo.isEmpty()) return null
        val todo = java.util.ArrayDeque<String>().apply { add(current.id) }
        val descendants = mutableSetOf<String>()
        while (!todo.isEmpty()) {
            val id = todo.removeFirst()
            if (!descendants.add(id)) return null // Unexpected cycle or shared evolution edge.
            val species = byId[id] ?: return null
            val dex = dexById[id] ?: return null
            if (species.form != "normal" || byId.values.count { dexById[it.id] == dex } != 1) return null
            species.evolvesTo.forEach(todo::addLast)
        }
        return current
    }

    /** Stable internal identity for reset deduplication, independent of input language and dex notation. */
    fun goSearchEvolutionFamilyKey(token: String, filters: List<String> = emptyList()): String? =
        verifiedGoEvolutionRoot(token, filters)?.let { "family_" + dexById[it.id] }

    /** GO-visible token; locale is mandatory when a numeric species is used. */
    fun goSearchEvolutionFamilyToken(
        token: String,
        locale: java.util.Locale? = null,
        filters: List<String> = emptyList(),
    ): String? {
        val root = verifiedGoEvolutionRoot(token, filters) ?: return null
        val name = when {
            locale?.language == "ja" -> root.japanese
            locale?.language == "en" -> cleanEnglishSpeciesName(root)
            token.trim().toIntOrNull() != null -> return null
            token.any { it in 'a'..'z' || it in 'A'..'Z' } -> cleanEnglishSpeciesName(root)
            else -> root.japanese
        }
        return name?.takeIf { it.isNotBlank() }?.let { "+$it" }
    }

    /** Resolve the evolution root used to consolidate family cleanup queries via '+PokemonName'. */
    private fun cleanupFamilyRoot(token: String, filters: List<String> = emptyList()): Species? {
        val raw = token.trim()
        if (raw.isBlank() || raw.startsWith('+') || raw.contains('(') || raw.contains('_')) return null
        val matches = raw.toIntOrNull()?.let { dex ->
            byId.values.filter { dexById[it.id] == dex }
        } ?: byId.values.filter { species ->
            species.japanese == raw || species.englishNames.firstOrNull()?.equals(raw, ignoreCase = true) == true
        }.ifEmpty {
            goSearchDexNumber(raw, filters)?.let { dex -> byId.values.filter { dexById[it.id] == dex } }.orEmpty()
        }
        if (matches.isEmpty()) return null
        val formByRegion = mapOf(
            "alola" to "alolan", "galar" to "galarian", "hisui" to "hisuian", "paldea" to "paldean"
        )
        val normalizedFilters = filters.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
        val includedRegions = normalizedFilters.mapNotNull(formByRegion::get).toSet()
        val excludedRegions = normalizedFilters.mapNotNull {
            if (it.startsWith('!')) formByRegion[it.removePrefix("!")] else null
        }.toSet()
        var candidates = when {
            includedRegions.isNotEmpty() -> matches.filter { it.form in includedRegions }
            excludedRegions.isNotEmpty() -> matches.filter { it.form !in excludedRegions }
            else -> matches.filter { it.form == "normal" }.ifEmpty { matches }
        }
        genderFromFilters(filters)?.let { g ->
            candidates.filter { it.gender == g }.takeIf { it.isNotEmpty() }?.let { candidates = it }
        }
        if (candidates.mapNotNull { dexById[it.id] }.distinct().size != 1) return null
        var current = candidates.firstOrNull { it.form == "normal" && it.evolvesTo.isNotEmpty() }
            ?: candidates.firstOrNull { it.form == "normal" }
            ?: candidates.first()
        val visited = mutableSetOf<String>()
        while (visited.add(current.id)) {
            val parents = byId.values.filter { current.id in it.evolvesTo }
            if (parents.isEmpty()) break
            if (parents.mapNotNull { dexById[it.id] }.distinct().size != 1) return null
            current = parents.firstOrNull { it.form == "normal" } ?: parents.first()
        }
        return current
    }

    /** GO-visible '+PokemonName' cleanup family token; numeric tokens require a known GO display language. */
    fun goSearchCleanupFamilyToken(
        token: String,
        locale: java.util.Locale? = null,
        filters: List<String> = emptyList(),
    ): String? {
        val root = cleanupFamilyRoot(token, filters) ?: return null
        val trimmed = token.trim()
        val name = when {
            locale?.language == "ja" -> root.japanese
            locale?.language == "en" -> goEnglishSpeciesName(root)
            trimmed.toIntOrNull() != null -> return null
            trimmed.any { it in 'a'..'z' || it in 'A'..'Z' } -> goEnglishSpeciesName(root)
            else -> root.japanese
        }
        return name?.takeIf { it.isNotBlank() && it.none { c -> c in "&!,;:|\r\n" } }?.let { "+$it" }
    }

    // Merge evolution edges from every known form. A representative form can omit a regional branch.
    private val cleanupFamilyEdges by lazy {
        val neighbors = mutableMapOf<Int, MutableSet<Int?>>()
        for (species in byId.values) {
            val from = dexById[species.id]
            for (evolution in species.evolvesTo) {
                val to = dexById[evolution]
                if (from != null) neighbors.getOrPut(from) { mutableSetOf() }.add(to)
                if (to != null) neighbors.getOrPut(to) { mutableSetOf() }.add(from)
            }
        }
        neighbors
    }

    internal fun goSearchCleanupDexScope(token: String): Set<Int>? {
        val family = token.startsWith("+")
        val name = token.removePrefix("+")
        if (name.isBlank() || name.any { !it.isLetterOrDigit() && it !in " .’'♀♂-" }) return null
        val numeric = name.toIntOrNull()
        val roots = if (numeric != null) setOf(numeric).takeIf { numeric in knownDexNumbers } ?: return null
        else {
            val matches = goSearchSpeciesMatches(name)
            if (matches.isEmpty() || matches.any { it.id !in dexById }) return null
            matches.mapTo(mutableSetOf()) { dexById.getValue(it.id) }
        }
        if (!family) return roots
        val possible = roots.toMutableSet()
        val pending = ArrayDeque(roots)
        while (pending.isNotEmpty()) {
            for (neighbor in cleanupFamilyEdges[pending.removeFirst()].orEmpty()) {
                if (neighbor == null) return null
                if (possible.add(neighbor)) pending.addLast(neighbor)
            }
        }
        return possible
    }

    /** Preserve regional scope separation on consolidated cleanup roots when the query lacks an explicit region. */
    internal fun cleanupFamilyRegionalFilters(token: String, filters: List<String>): List<String> {
        val regions = setOf("alola", "galar", "hisui", "paldea")
        if (filters.any { it.trim().removePrefix("!").lowercase(java.util.Locale.ROOT) in regions })
            return emptyList()
        val root = cleanupFamilyRoot(token, filters)
            ?: return cleanupSourceRegionalFilters(goSearchDexNumber(token, filters), filters)
        return goRegionalFiltersForSpecies(root)
    }

    /** Exact OCR species/alias only. Visual comparison never searches unrelated species. */
    fun visualCandidates(name: String): List<Species> {
        if (PumpkinForms.familyFromText(name) != null) return emptyList()
        val exact=(byEnglishName[normalizeEnglish(name)] ?: byName[normalize(name)]
            ?: byDisplayName[normalize(name)] ?: byGenderAlias[normalizeEnglish(name)]).orEmpty()
        return exact.flatMap { byName[normalize(it.japanese)].orEmpty() }.distinctBy { it.id }
    }

    private val genderBaseNames by lazy {
        byGenderAlias.keys.filter { it.length >= 3 }.sortedByDescending { it.length }
    }

    /** Fallback candidate lookup when OCR has trailing/leading symbol noise on a multi-form or known name. */
    fun looseVisualCandidates(name: String): List<Species> {
        val exact = visualCandidates(name)
        if (exact.isNotEmpty()) return exact
        if (PumpkinForms.familyFromText(name) != null) return emptyList()
        val trimmed = name.trim().trim { !it.isLetter() }
        if (trimmed.isNotEmpty() && trimmed != name) {
            val trimmedExact = visualCandidates(trimmed)
            if (trimmedExact.isNotEmpty()) return trimmedExact
        }
        val cleaned = normalize(name)
        if (cleaned.length >= 2) {
            val noAsciiNoise = cleaned.replace(Regex("[a-z0-9]+$"), "").replace(Regex("^[a-z0-9]+"), "")
            if (noAsciiNoise.length >= 2 && noAsciiNoise != cleaned) {
                val strippedExact = visualCandidates(noAsciiNoise)
                if (strippedExact.isNotEmpty()) return strippedExact
            }
            val matchedName = namesByLength.firstOrNull { it.length >= 3 && cleaned.contains(it) }
            if (matchedName != null) {
                return byName[matchedName].orEmpty().distinctBy { it.id }
            }
        }
        val cleanedEn = normalizeEnglish(name)
        if (cleanedEn.length >= 3) {
            val genderBase = genderBaseNames.firstOrNull { cleanedEn.contains(it) }
            if (genderBase != null) {
                return byGenderAlias[genderBase].orEmpty()
                    .flatMap { comparisonCandidates(it.id) }
                    .distinctBy { it.id }
            }
        }
        return emptyList()
    }

    private val correctionSearch by lazy {
        byId.values.map { species ->
            val names=listOf(species.displayName,species.japanese)+species.englishNames
            species to (names.map(PokemonNameKey::english)+names.flatMap(PokemonNameKey::genderAliases)).distinct()
        }
    }
    /** Manual correction searches the catalog independently of failed OCR candidates. */
    fun searchSpecies(query:String):List<Species> {
        val key=PokemonNameKey.english(query)
        if(key.isBlank())return emptyList()
        return correctionSearch.asSequence().filter { (_,names) -> names.any { it.contains(key) } }
            .take(30).map{it.first}.toList()
    }
    fun comparisonCandidates(id:String):List<Species> {
        val species=byId[id] ?: return emptyList()
        val base=PokemonNameKey.genderAliases(species.japanese).firstOrNull() ?: species.japanese
        return visualCandidates(base).ifEmpty { listOf(species) }
    }

    fun hasGenderForms(name: String): Boolean = (byGenderAlias[normalizeEnglish(name)] ?: byName[normalize(name)]).orEmpty()
        .map { it.gender }.filter { it in setOf(GenderRecognizer.Gender.MALE, GenderRecognizer.Gender.FEMALE) }.distinct().size > 1

    fun requiresGender(id: String): Boolean {
        val visited = mutableSetOf<String>()
        fun walk(s: Species): Boolean {
            if (!visited.add(s.id)) return false
            return hasGenderForms(s.japanese) || s.nextGender.isNotEmpty() || s.evolvesTo.any { byId[it]?.let(::walk) == true }
        }
        return byId[id]?.let(::walk) == true
    }

    fun recognize(ocr: String, observedTypes: Set<String> = emptySet(),
                  observedGender: GenderRecognizer.Gender = GenderRecognizer.Gender.UNKNOWN,
                  observedTypesComplete: Boolean = false, observedTypeCount: Int? = null): Resolution {
        if (observedTypeCount != null && (observedTypeCount !in 1..2 ||
                observedTypes.size > observedTypeCount ||
                observedTypesComplete && observedTypes.size != observedTypeCount))
            return Resolution(null, "タイプ名とアイコン数が一致しません")
        val cleaned = normalize(ocr)
        if (cleaned.isBlank()) return Resolution(null, "名前が読み取れませんでした")
        if (PumpkinForms.familyFromText(ocr) != null) {
            val id = PumpkinForms.explicitId(ocr)
                ?: return Resolution(null, "バケッチャ・パンプジンのサイズ未確認。Height OCRまたは履歴から確定してください")
            return Resolution(byId[id], if (id in byId) "" else "サイズ別フォームが図鑑にありません")
        }
        // Exact English match only: "Mewtwo" must never resolve to "Mew".
        // Never guess a normal form when regional variants share the same name.
        val englishCandidates = (byEnglishName[normalizeEnglish(ocr)] ?: byGenderAlias[normalizeEnglish(ocr)]).orEmpty()
        if (englishCandidates.isNotEmpty()) {
            return resolveCandidates(englishCandidates, observedTypes, observedGender, observedTypesComplete, observedTypeCount)
        }
        val explicit = byDisplayName[cleaned].orEmpty().filter { cleaned != normalize(it.japanese) }
        if (explicit.size == 1) return resolveCandidates(explicit, observedTypes, observedGender, observedTypesComplete, observedTypeCount)
        val form = when {
            cleaned.contains("アローラ") -> "alolan"
            cleaned.contains("ガラル") -> "galarian"
            cleaned.contains("ヒスイ") -> "hisuian"
            cleaned.contains("パルデア") -> "paldean"
            else -> null
        }
        // Prefer longest species name to prevent substring collisions.
        val longest = if (cleaned in byName) cleaned else namesByLength.firstOrNull { cleaned.contains(it) }
        if (longest == null) return Resolution(
            null,
            if (speciesCount < 500) "図鑑が${speciesCount}種類しかありません（全種辞書の生成が必要）"
            else "図鑑の名前と一致しません（読み取り文字・性別記号・名前の表記を確認）"
        )
        val candidates = byName[longest].orEmpty().filter { form == null || it.form == form }
        return resolveCandidates(candidates, observedTypes, observedGender, observedTypesComplete, observedTypeCount)
    }

    /** Observed types may be partial (the trainer often hides the second icon).
     * A partial observation is accepted only when it leaves exactly one form.
     */
    private fun resolveCandidates(candidates: List<Species>, observedTypes: Set<String>, observedGender: GenderRecognizer.Gender,
                                  observedTypesComplete: Boolean, observedTypeCount: Int?): Resolution {
        if (candidates.isEmpty()) return Resolution(null, "姿が辞書と一致しません")
        val compatible = candidates.filter {
            (observedTypes.isEmpty() || if (observedTypesComplete) it.types == observedTypes
                else it.types.isNotEmpty() && it.types.containsAll(observedTypes)) &&
                // One readable label plus two visible badges can exclude a single-type form.
                // A count alone is not enough: at least one label must agree with the catalog.
                (observedTypes.isEmpty() || observedTypeCount == null || it.types.size == observedTypeCount) &&
                (observedGender == GenderRecognizer.Gender.UNKNOWN || it.gender == GenderRecognizer.Gender.UNKNOWN || it.gender == observedGender)
        }
        if (compatible.size == 1) return Resolution(compatible.single(), "")
        val genderSplit = candidates.map { it.gender }.distinct().size > 1
        val message = when {
            genderSplit && observedGender == GenderRecognizer.Gender.UNKNOWN -> "性別記号を読み取れずオス／メスを区別できません"
            compatible.isEmpty() && observedGender != GenderRecognizer.Gender.UNKNOWN -> "読み取った性別・タイプと図鑑が一致しません"
            observedTypes.isEmpty() -> "タイプ表示を読み取れず地方・フォルムを区別できません"
            compatible.isEmpty() -> "読み取ったタイプと図鑑が一致しません（${observedTypes.joinToString("/")}）"
            else -> "タイプだけでは地方・フォルムを区別できません（${observedTypes.joinToString("/")}）"
        }
        return Resolution(null, "$message：${candidates.joinToString { it.displayName }}")
    }

    internal fun canonicalCosmeticSpecies(compatible: List<Species>): Species? {
        if (compatible.size < 2) return null
        val groups = listOf(
            "pikachu" to setOf(
                "pikachu", "pikachu_5th_anniversary", "pikachu_flying", "pikachu_horizons",
                "pikachu_kariyushi", "pikachu_libre", "pikachu_pop_star", "pikachu_rock_star",
                "pikachu_shaymin",
            ),
            "tatsugiri_curly" to setOf(
                "tatsugiri_curly", "tatsugiri_droopy", "tatsugiri_stretchy",
            ),
        )
        val ids = compatible.map { it.id }.toSet()
        for ((canonicalId, allowedIds) in groups) {
            if (ids.all { it in allowedIds }) {
                val target = compatible.firstOrNull { it.id == canonicalId } ?: continue
                if (compatible.all { it.stats == target.stats && it.types == target.types && it.gender == target.gender }) {
                    return target
                }
            }
        }
        return null
    }

    /** The selection mode controls only score eligibility; CP and form stay unchanged. */
    /** Confirmed normal-family branches only. CP/rank and actual export are never consulted. */
    fun purificationPreviewTargets(current: Species, observedGender: GenderRecognizer.Gender):
            List<BoxPurificationPreview.Target> {
        val effectiveGender = if (observedGender == GenderRecognizer.Gender.UNKNOWN) current.gender else observedGender
        if (current.gender != GenderRecognizer.Gender.UNKNOWN && current.gender != effectiveGender) return emptyList()
        val seen = mutableSetOf(current.id)
        val eligible = mutableListOf<BoxPurificationPreview.Target>()
        fun visit(parent: Species) {
            for (id in parent.evolvesTo) {
                if (eligible.size >= 24) return
                val child = byId[id] ?: continue
                if (id.split('_', '-').any { it in setOf("shadow", "mega", "primal") }) continue
                val required = parent.nextGender[id] ?: GenderRecognizer.Gender.UNKNOWN
                if (required != GenderRecognizer.Gender.UNKNOWN && effectiveGender != required) continue
                if (child.gender != GenderRecognizer.Gender.UNKNOWN && effectiveGender != child.gender) continue
                if (!seen.add(id)) continue
                eligible += BoxPurificationPreview.Target(id, child.displayName, child.stats)
                visit(child)
            }
        }
        visit(current)
        return eligible
    }

    fun evaluate(current: Species, cp: Int, iv: IntArray,
                 shadow: ShadowRecognizer.State = ShadowRecognizer.State.NORMAL,
                 gender: GenderRecognizer.Gender = GenderRecognizer.Gender.UNKNOWN): EvolutionDecision {
        if (shadow == ShadowRecognizer.State.UNKNOWN) return EvolutionDecision(emptyList(), emptyList(), emptyList())
        val effectiveGender = if (gender == GenderRecognizer.Gender.UNKNOWN) current.gender else gender
        if (current.gender != GenderRecognizer.Gender.UNKNOWN && effectiveGender != current.gender)
            return EvolutionDecision(emptyList(), emptyList(), emptyList())
        val selectionMode = ranking.mode
        val eligible = mutableListOf<String>()
        val borderline = mutableListOf<String>()
        val excluded = mutableListOf<String>()
        val genderPending = mutableListOf<String>()
        val cpExcluded = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        fun traverse(s: Species, sexUncertain: Boolean = false) {
            if (!seen.add(s.id)) return
            val bounds = if (s.id == current.id) {
                EvolutionMath.Bounds(cp, cp)
            } else EvolutionMath.evolvedCp(cp, iv, current.stats, s.stats)
            val target = ShadowRecognizer.targetName(s.displayName, shadow)
            if (!ranking.allows(target, selectionMode)) {
                excluded += target
            } else {
                when (bounds?.verdict() ?: "UNCERTAIN") {
                    "OVER" -> { excluded += target; cpExcluded += target }
                    else -> if (sexUncertain) genderPending += target
                        else if (bounds?.verdict() == "OK") eligible += target else borderline += target
                }
            }
            // Never stop the evolution walk just because this stage scores <70.
            s.evolvesTo.forEach { id -> byId[id]?.let { child ->
                val required = s.nextGender[id] ?: GenderRecognizer.Gender.UNKNOWN
                if (required == GenderRecognizer.Gender.UNKNOWN || effectiveGender == required || effectiveGender == GenderRecognizer.Gender.UNKNOWN) {
                    traverse(child, sexUncertain || required != GenderRecognizer.Gender.UNKNOWN && effectiveGender == GenderRecognizer.Gender.UNKNOWN)
                } else excluded += ShadowRecognizer.targetName(child.displayName, shadow)
            } }
        }
        traverse(current)
        return EvolutionDecision(eligible, borderline, excluded, genderPending, cpExcluded)
    }

    companion object {
        // Cleanup-only supplement for bundled rows skipped by the released-battle-species feed.
        // PokeAPI/pokeapi@8ad646541e6b13fd4a51734ea7444bfd4da224be, data/v2/csv:
        // pokemon_species_names (JA 11 + EN 9 exact same unique ID), one pokemon, one
        // pokemon_forms row, normal local form only. No display qualifiers or ':'.
        private val cleanupSupplement = mapOf(
            "archaludon" to Triple(1018, "ブリジュラス", "Archaludon"),
            "arctovish" to Triple(883, "ウオチルドン", "Arctovish"),
            "arctozolt" to Triple(881, "パッチルドン", "Arctozolt"),
            "brutebonnet" to Triple(986, "アラブルタケ", "Brute Bonnet"),
            "capsakid" to Triple(951, "カプサイジ", "Capsakid"),
            "chewtle" to Triple(833, "カムカメ", "Chewtle"),
            "chi_yu" to Triple(1004, "イーユイ", "Chi-Yu"),
            "chien_pao" to Triple(1002, "パオジアン", "Chien-Pao"),
            "cosmoem" to Triple(790, "コスモウム", "Cosmoem"),
            "cosmog" to Triple(789, "コスモッグ", "Cosmog"),
            "cufant" to Triple(878, "ゾウドウ", "Cufant"),
            "cyclizar" to Triple(967, "モトトカゲ", "Cyclizar"),
            "ditto" to Triple(132, "メタモン", "Ditto"),
            "dracovish" to Triple(882, "ウオノラゴン", "Dracovish"),
            "dracozolt" to Triple(880, "パッチラゴン", "Dracozolt"),
            "farigiraf" to Triple(981, "リキキリン", "Farigiraf"),
            "fezandipiti" to Triple(1016, "キチキギス", "Fezandipiti"),
            "finizen" to Triple(963, "ナミイルカ", "Finizen"),
            "fluttermane" to Triple(987, "ハバタクカミ", "Flutter Mane"),
            "glastrier" to Triple(896, "ブリザポス", "Glastrier"),
            "gouging_fire" to Triple(1020, "ウガツホムラ", "Gouging Fire"),
            "greattusk" to Triple(984, "イダイナキバ", "Great Tusk"),
            "iron_boulder" to Triple(1022, "テツノイワオ", "Iron Boulder"),
            "iron_crown" to Triple(1023, "テツノカシラ", "Iron Crown"),
            "iron_leaves" to Triple(1010, "テツノイサハ", "Iron Leaves"),
            "ironbundle" to Triple(991, "テツノツツミ", "Iron Bundle"),
            "ironhands" to Triple(992, "テツノカイナ", "Iron Hands"),
            "ironjugulis" to Triple(993, "テツノコウベ", "Iron Jugulis"),
            "ironmoth" to Triple(994, "テツノドクガ", "Iron Moth"),
            "ironthorns" to Triple(995, "テツノイバラ", "Iron Thorns"),
            "irontreads" to Triple(990, "テツノワダチ", "Iron Treads"),
            "ironvaliant" to Triple(1006, "テツノブジン", "Iron Valiant"),
            "manaphy" to Triple(490, "マナフィ", "Manaphy"),
            "milcery" to Triple(868, "マホミル", "Milcery"),
            "munkidori" to Triple(1015, "マシマシラ", "Munkidori"),
            "okidogi" to Triple(1014, "イイネイヌ", "Okidogi"),
            "pecharunt" to Triple(1025, "モモワロウ", "Pecharunt"),
            "phione" to Triple(489, "フィオネ", "Phione"),
            "pincurchin" to Triple(871, "バチンウニ", "Pincurchin"),
            "pyukumuku" to Triple(771, "ナマコブシ", "Pyukumuku"),
            "rabsca" to Triple(954, "ベラカス", "Rabsca"),
            "raging_bolt" to Triple(1021, "タケルライコ", "Raging Bolt"),
            "rellor" to Triple(953, "シガロコ", "Rellor"),
            "roaringmoon" to Triple(1005, "トドロクツキ", "Roaring Moon"),
            "sandyshocks" to Triple(989, "スナノケガワ", "Sandy Shocks"),
            "screamtail" to Triple(985, "サケブシッポ", "Scream Tail"),
            "shedinja" to Triple(292, "ヌケニン", "Shedinja"),
            "slitherwing" to Triple(988, "チヲハウハネ", "Slither Wing"),
            "spectrier" to Triple(897, "レイスポス", "Spectrier"),
            "ting_lu" to Triple(1003, "ディンルー", "Ting-Lu"),
            "veluza" to Triple(976, "ミガルーサ", "Veluza"),
            "walking_wake" to Triple(1009, "ウネルミナモ", "Walking Wake"),
            "wo_chien" to Triple(1001, "チオンジェン", "Wo-Chien"),
        )

        @Volatile private var cached: PokemonCatalog? = null
        fun get(context: Context): PokemonCatalog = cached ?: synchronized(this) {
            cached ?: PokemonCatalog(context.applicationContext).also { cached = it }
        }
        @Synchronized fun invalidate() { cached = null }
        private val japaneseSeparators = Regex("[\\s・･_\\-]+")
        fun normalize(s: String): String = PokemonNameKey.typography(s)
            .replace(japaneseSeparators, "")
            .replace("ポケモン", "")
        private fun normalizeEnglish(s: String): String = PokemonNameKey.english(s)
        fun formLabel(form: String): String = when (form) {
            "alolan" -> "アローラ"
            "galarian" -> "ガラル"
            "hisuian" -> "ヒスイ"
            "paldean" -> "パルデア"
            "small", "average", "large", "super" -> PumpkinForms.formLabel(form)
            else -> form
        }
    }
}


