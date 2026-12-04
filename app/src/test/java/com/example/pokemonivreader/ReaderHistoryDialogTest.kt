package com.example.pokemonivreader

import android.app.AlertDialog
import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
class ReaderHistoryDialogTest {
    private lateinit var context: Context
    @Before fun setup() {
        context=RuntimeEnvironment.getApplication()
        context.getSharedPreferences("pokemon_iv_reader",0).edit().clear().commit()
        ShadowSettings.setCanDrawOverlays(true)
        ShadowToast.reset()
        assertTrue(AutoIvRecords.save(context,"quiet-delete",JSONObject()
            .put("recordId","quiet-delete").put("name","Stunky").put("cp",131)
            .put("attack",3).put("defense",0).put("hp",15),insert=true))
    }
    @Test fun deletingClosesQuietlyAndUndoRemainsAvailableOnReopen() {
        ReaderHistoryDialog.show(context)
        val first=ShadowAlertDialog.getLatestAlertDialog()
        first.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(first.isShowing)
        assertSame(first,ShadowAlertDialog.getLatestAlertDialog())
        assertEquals(0,ShadowToast.shownToastCount())
        assertTrue(AutoIvRecords.load(context).isEmpty());assertTrue(AutoIvRecords.canUndo(context))
        ReaderHistoryDialog.show(context)
        val undo=ShadowAlertDialog.getLatestAlertDialog()
        undo.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1,AutoIvRecords.load(context).size)
    }
    @Test fun cancellationPreservesHistoryWithoutNotification() {
        ReaderHistoryDialog.show(context)
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1,AutoIvRecords.load(context).size)
        assertEquals(0,ShadowToast.shownToastCount())
    }

    @Test fun uncheckedSpeciesStayAndTheButtonCountsSelectedIndividuals() {
        saveQuagsire("row-2", 500)
        saveQuagsire("row-3", 600)

        ReaderHistoryDialog.show(context)
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val delete = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val list = dialog.listView
        assertEquals(2, list.count)
        assertEquals("ヌオー（2件）", list.adapter.getItem(0).toString())
        assertEquals("未認識（1件）", list.adapter.getItem(1).toString())
        assertTrue(list.isItemChecked(0))
        assertTrue(list.isItemChecked(1))
        assertEquals("3 件を削除", delete.text)

        list.performItemClick(list.getChildAt(0), 0, 0)
        assertEquals("1 件を削除", delete.text)
        list.performItemClick(list.getChildAt(1), 1, 1)
        assertEquals("0 件を削除", delete.text)
        assertFalse(delete.isEnabled)
        list.performItemClick(list.getChildAt(1), 1, 1)
        assertTrue(delete.isEnabled)
        delete.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(setOf("row-2", "row-3"), AutoIvRecords.load(context).map { it.recordId }.toSet())
        assertEquals(1, AutoIvRecords.undoDelete(context))
        assertEquals(setOf("quiet-delete", "row-2", "row-3"), AutoIvRecords.load(context).map { it.recordId }.toSet())
    }

    @Test fun deletingAllDisplayedSpeciesKeepsLaterRecordsOfTheSameSpecies() {
        saveQuagsire("row-2", 500)
        saveQuagsire("row-3", 600)
        ReaderHistoryDialog.show(context)
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        saveQuagsire("later", 700)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf("later"), AutoIvRecords.load(context).map { it.recordId })
        assertEquals(3, AutoIvRecords.undoDelete(context))
        assertEquals(setOf("quiet-delete", "row-2", "row-3", "later"),
            AutoIvRecords.load(context).map { it.recordId }.toSet())
    }

    @Test fun tallSettingsMenuStaysInsideTheVisibleAreaOnSmallScreens() {
        val menuTop = com.example.pokemonivreader.readerquickmenu.menuTop(24, 380, 290, 338, 356, 4)
        assertEquals(24, menuTop)
        assertEquals(380, menuTop + 356)
        assertEquals(98, com.example.pokemonivreader.readerquickmenu.menuTop(24, 710, 46, 94, 280, 4))
    }

    @Test fun groupsRecordsBySpeciesAndDeletesSelectedSpeciesOnly() {
        saveQuagsire("row-2", 500)
        saveQuagsire("row-3", 600)

        val groups = AutoIvRecords.speciesGroups(context)
        assertEquals(2, groups.size)
        assertEquals("ヌオー", groups[0].species)
        assertEquals(2, groups[0].count)

        assertEquals(2, AutoIvRecords.deleteMany(context, groups[0].keys))
        val remaining = AutoIvRecords.speciesGroups(context)
        assertEquals(1, remaining.size)
        assertNotEquals("ヌオー", remaining.single().species)
    }

    private fun saveQuagsire(id: String, cp: Int) {
        assertTrue(AutoIvRecords.save(context, id, JSONObject()
            .put("recordId", id).put("sourceId", "quagsire").put("source", "ヌオー")
            .put("cp", cp).put("attack", 1).put("defense", 14).put("hp", 14), insert = true))
    }
}
