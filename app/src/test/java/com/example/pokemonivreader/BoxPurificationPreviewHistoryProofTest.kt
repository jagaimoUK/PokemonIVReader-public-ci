package com.example.pokemonivreader

import android.app.Application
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
@Config(sdk = [28], application = Application::class)
class BoxPurificationPreviewHistoryProofTest {
    @Test fun actualHistoryReadAndStaleEvidenceNeverChangesOriginalRecords() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("pokemon_iv_reader", Context.MODE_PRIVATE)
        val key = "auto_iv_records_v1"
        val a = BoxPurificationPreviewPacket.Measured("wooper",454,listOf(10,12,12),listOf("quagsire"))
        val first = BoxPurificationPreviewSession.Evidence("a",a)
        val second = BoxPurificationPreviewSession.Evidence("b",a)
        fun row(id: String): JSONObject = JSONObject().put("recordId",id).put("source","ウパー").put("sourceId","wooper")
            .put("cp",454).put("attack",10).put("defense",12).put("hp",12).put("status","confirmed")
            .put("recognitionReady",true).put("ivReliable",true).put("shadowState","SHADOW").put("shadowMethod","box_shadow_badge")
        fun save(vararg rows: JSONObject): String = JSONArray(rows.toList()).toString().also {
            assertTrue(prefs.edit().putString(key,it).commit())
        }
        val original = save(row("a"),row("b"))
        val proof = checkNotNull(AutoIvRecords.revalidateBoxPurificationPreview(context,listOf(first,second)))
        assertTrue(AutoIvRecords.isBoxPurificationProofCurrent(context,proof))
        assertNull(AutoIvRecords.revalidateBoxPurificationPreview(context,listOf(first,first)))
        assertEquals(original,prefs.getString(key,null))
        listOf(
            row("a").put("cp",474), row("a").put("shadowState","PURIFIED"),
            row("a").put("shadowMethod","manual"), row("a").put("cpMethod","manual"),
            row("a").put("sourceId","wooper_paldean"), row("a").put("attack",12),
            row("a").put("ivReliable",false), row("a").put("status","pending"),
        ).forEach { changedRow ->
            val changed=save(changedRow,row("b"))
            assertNull(AutoIvRecords.revalidateBoxPurificationPreview(context,listOf(first,second)))
            assertFalse(AutoIvRecords.isBoxPurificationProofCurrent(context,proof))
            assertEquals(changed,prefs.getString(key,null))
        }
        save(row("a"),row("a"))
        assertNull(AutoIvRecords.revalidateBoxPurificationPreview(context,listOf(first)))
        assertNull(AutoIvRecords.revalidateBoxPurificationPreview(context,listOf(second)))
    }
}
