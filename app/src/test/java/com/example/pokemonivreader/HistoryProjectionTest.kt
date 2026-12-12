package com.example.pokemonivreader

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class)
class HistoryProjectionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
    private fun record(id: String, cp: Int = 500) = JSONObject()
        .put("recordId",id).put("sourceId","quagsire").put("source","ヌオー")
        .put("cp",cp).put("attack",0).put("defense",11).put("hp",12)
        .put("ivReliable",true).put("shadowState","NORMAL")

    private fun visualRecord(
        id: String, name: String, types: List<String> = emptyList(), badgeCount: Int = 1,
    ): JSONObject = record(id)
        .put("sourceId", "").put("source", "要確認").put("shadowState", "SHADOW")
        .put("nameCandidate", name).put("formMethod", "catalog_types_v3")
        .put("observedTypes", JSONArray(types)).put("typeBadgeCount", badgeCount)
        .put("observedTypesComplete", badgeCount == types.size)

    private fun JSONObject.withSavedImage(name: String, speciesId: String): JSONObject {
        val candidates = PokemonCatalog.get(context).visualCandidates(name).map { it.id }.sorted()
        return put("visualModel", VisualMemoryIndex.MODEL).put("visualSpeciesId", speciesId)
            .put("visualCandidateIds", JSONArray(candidates))
    }

    private fun storeImage(id: String, position: Int) {
        val vector = FloatArray(VisualMemoryIndex.DIMENSIONS) { if (it == position) 1f else 0f }
        assertTrue(VisualFormMemory.store(context).capture(id, vector, byteArrayOf(1, 2, 3)))
    }
    @Before fun prepare() {
        prefs.edit().clear().commit()
        PokemonCatalog.invalidate(); RankingEligibility.invalidate()
    }
    @Test fun unchangedHistoryAndUnchangedRowsReuseEvaluation() {
        prefs.edit().putString("auto_iv_records_v1",JSONArray((0 until 200).map { record("r$it") }).toString()).commit()
        val first = AutoIvRecords.load(context)
        assertEquals(200,first.size)
        assertSame(first,AutoIvRecords.load(context))
        assertTrue(AutoIvRecords.save(context,"r199",record("r199",600)))
        val changed = AutoIvRecords.load(context)
        for (i in 0 until 199) assertSame(first[i],changed[i])
        assertEquals(600,changed.last().cp)
        // Compare the incremental projection with a fresh full evaluation.
        PokemonCatalog.invalidate(); RankingEligibility.invalidate()
        assertEquals(changed,AutoIvRecords.load(context))
    }
    @Test fun policyAndCatalogChangesInvalidateProjection() {
        assertTrue(AutoIvRecords.save(context,"one",record("one"),insert=true))
        val first = AutoIvRecords.load(context)
        prefs.edit().putString(RankingEligibility.MODE_KEY,RankingEligibility.Mode.ALL_SPECIES.name).commit()
        val all = AutoIvRecords.load(context)
        assertNotSame(first.single(),all.single())
        PokemonCatalog.invalidate()
        assertNotSame(all.single(),AutoIvRecords.load(context).single())
        RankingEligibility.invalidate()
        assertNotSame(all.single(),AutoIvRecords.load(context).single())
    }
    @Test fun deletionLegacyIdentityAndCorruptStorageNeverReturnStaleRows() {
        prefs.edit().putString("auto_iv_records_v1",JSONArray(listOf(record(""),record(""))).toString()).commit()
        val legacy = AutoIvRecords.load(context)
        assertEquals(2,legacy.map { it.recordId }.toSet().size)
        assertTrue(legacy.all { it.recordId.isNotBlank() })
        prefs.edit().putString("auto_iv_records_v1","[]").commit()
        assertTrue(AutoIvRecords.load(context).isEmpty())
        prefs.edit().putString("auto_iv_records_v1","invalid").commit()
        assertTrue(AutoIvRecords.load(context).isEmpty())
    }

    @Test fun historyProjectsAConfirmedImageDespiteBadgeCountWithoutRewritingRawRows() {
        val name = "Zigzagoon"
        val raw = JSONArray(listOf(
            visualRecord("no-type", name).withSavedImage(name, "zigzagoon_galarian"),
            visualRecord("count-only", name, listOf("normal"), 2).withSavedImage(name, "zigzagoon"),
            visualRecord("typed-only", name, listOf("normal"), 2),
            visualRecord("conflicting-types", name, listOf("electric", "steel"), 2)
                .withSavedImage(name, "zigzagoon_galarian"),
            visualRecord("changed-candidates", name).withSavedImage(name, "zigzagoon_galarian")
                .put("visualCandidateIds", JSONArray(listOf("zigzagoon_galarian"))),
        )).toString()
        assertTrue(prefs.edit().putString("auto_iv_records_v1", raw).commit())
        val history = AutoIvRecords.load(context).associateBy { it.recordId }
        assertEquals("zigzagoon_galarian", history.getValue("no-type").sourceId)
        assertEquals("zigzagoon", history.getValue("count-only").sourceId)
        assertEquals("zigzagoon_galarian", history.getValue("typed-only").sourceId)
        assertFalse(history.getValue("conflicting-types").ready)
        assertFalse(history.getValue("changed-candidates").ready)
        assertTrue(history.values.all { it.shadow == ShadowRecognizer.State.SHADOW })
        assertEquals(raw, prefs.getString("auto_iv_records_v1", null))
    }

    @Test fun savedReadingAndImageRetryUseTheSameRuleWithoutTeachingPredictions() {
        val name = "Zigzagoon"
        val memory = VisualFormMemory.store(context)
        storeImage("normal-reference", 0)
        storeImage("regional-reference", 1)
        assertTrue(memory.teach("normal-reference", "zigzagoon", "manual"))
        assertTrue(memory.teach("regional-reference", "zigzagoon_galarian", "manual"))

        assertTrue(AutoIvRecords.save(context, "new", visualRecord("new", name).withSavedImage(name, "zigzagoon_galarian"),
            insert = true))
        assertTrue(AutoIvRecords.save(context, "retry", visualRecord("retry", name, listOf("normal"), 2), insert = true))
        assertTrue(AutoIvRecords.save(context, "conflict", visualRecord("conflict", name, listOf("dark", "normal"), 2),
            insert = true))
        assertTrue(AutoIvRecords.save(context, "ambiguous", visualRecord("ambiguous", name), insert = true))
        storeImage("retry", 0)
        storeImage("conflict", 0)
        storeImage("ambiguous", 2)
        val before = AutoIvRecords.load(context).associateBy { it.recordId }
        assertTrue(before.getValue("new").ready)
        assertEquals("zigzagoon_galarian", before.getValue("new").sourceId)
        assertEquals("zigzagoon_galarian", before.getValue("retry").sourceId)
        assertTrue(AutoIvRecords.retryVisual(context, before.getValue("retry")).contains("見本"))
        assertTrue(AutoIvRecords.retryVisual(context, before.getValue("conflict")).contains("一致しません"))
        assertTrue(AutoIvRecords.retryVisual(context, before.getValue("ambiguous")).contains("一致が不十分"))

        PokemonCatalog.invalidate()
        val after = AutoIvRecords.load(context).associateBy { it.recordId }
        assertEquals("zigzagoon", after.getValue("retry").sourceId)
        assertTrue(after.getValue("retry").ready)
        assertEquals("zigzagoon_galarian", after.getValue("conflict").sourceId)
        assertFalse(after.getValue("ambiguous").ready)
        assertEquals(setOf("normal-reference", "regional-reference"), memory.read().samples.map { it.recordId }.toSet())
    }

    @Test fun imageRetryUsesObservedGenderAndLeavesGenderDependentEvolutionPending() {
        val name = "Meowstic"
        val memory = VisualFormMemory.store(context)
        storeImage("male-reference", 0)
        storeImage("female-reference", 1)
        assertTrue(memory.teach("male-reference", "meowstic", "manual"))
        assertTrue(memory.teach("female-reference", "meowstic_female", "manual"))
        val prior = visualRecord("inferred", name).withSavedImage(name, "meowstic")
            .put("gender", "MALE").put("genderMethod", "species")
        val observed = visualRecord("observed", name).withSavedImage(name, "meowstic")
            .put("gender", "MALE").put("genderMethod", "icon")
        val evolution = visualRecord("evolution", "Burmy").withSavedImage("Burmy", "burmy_plant")
            .put("shadowState", "NORMAL").put("cp", 180)
        assertTrue(prefs.edit().putString(RankingEligibility.MODE_KEY, RankingEligibility.Mode.ALL_SPECIES.name)
            .putString("auto_iv_records_v1", JSONArray(listOf(prior, observed, evolution)).toString()).commit())
        storeImage("inferred", 1)
        storeImage("observed", 1)
        val before = AutoIvRecords.load(context).associateBy { it.recordId }
        assertEquals("meowstic", before.getValue("inferred").sourceId)
        assertTrue(AutoIvRecords.retryVisual(context, before.getValue("inferred")).contains("見本"))
        assertTrue(AutoIvRecords.retryVisual(context, before.getValue("observed")).contains("一致しません"))
        val after = AutoIvRecords.load(context).associateBy { it.recordId }
        assertEquals("meowstic_female", after.getValue("inferred").sourceId)
        assertEquals(GenderRecognizer.Gender.FEMALE, after.getValue("inferred").gender)
        assertEquals("meowstic", after.getValue("observed").sourceId)
        assertTrue(after.getValue("evolution").genderRelevant)
        assertTrue(after.getValue("evolution").genderPending.isNotEmpty())
    }
}
