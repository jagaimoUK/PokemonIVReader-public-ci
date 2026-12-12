package com.example.pokemonivreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxSavedHistoryStatusTest {
    @Test fun rejectsWrongCpDeletedOrDuplicateIdAndPreservesManualChoice() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
        val key = "auto_iv_records_v1"
        fun record(id: String, cp: Int, method: String = "box_no_badge") =
            JSONObject().put("recordId", id).put("cp", cp).put("recognitionReady", true)
                .put("ivReliable", true).put("shadowState", "UNKNOWN").put("shadowMethod", method)
                .put("attack", 1).put("defense", 2).put("hp", 3).put("source", "ピカチュウ")
        val initial = JSONArray().put(record("first", 500)).put(record("second", 500, "manual"))
            .put(record("dup", 600)).put(record("dup", 700)).toString()
        assertTrue(prefs.edit().putString(key, initial).commit())
        assertFalse(AutoIvRecords.updateBoxStatus(context, "first", 501, BoxSlotStatus.SHADOW, false))
        assertFalse(AutoIvRecords.updateBoxStatus(context, "deleted", 500, BoxSlotStatus.SHADOW, true))
        assertFalse(AutoIvRecords.updateBoxStatus(context, "dup", 600, BoxSlotStatus.SHADOW, true))
        assertFalse(AutoIvRecords.updateBoxStatus(context, "second", 500, BoxSlotStatus.SHADOW, false))
        assertEquals(initial, prefs.getString(key, null))
        assertTrue(AutoIvRecords.updateBoxStatus(context, "first", 500, BoxSlotStatus.SHADOW, false))
        val saved = JSONArray(prefs.getString(key, "[]"))
        assertEquals(4, saved.length())
        assertEquals("SHADOW", saved.getJSONObject(0).getString("shadowState"))
        assertEquals("UNKNOWN", saved.getJSONObject(1).getString("shadowState"))
        assertEquals(1, saved.getJSONObject(0).getInt("attack"))
        assertEquals(500, saved.getJSONObject(0).getInt("cp"))
        assertEquals(mapOf(0 to BoxSlotStatus.SHADOW),
            AutoIvRecords.boxSavedStatuses(context, mapOf(
                0 to BoxReverseAutoScan.SavedSlotRecord(500, "first"),
                1 to BoxReverseAutoScan.SavedSlotRecord(600, "dup"),
                2 to BoxReverseAutoScan.SavedSlotRecord(501, "first"))))
    }
}
