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

    @Test fun uncheckedRowsStayAndTheButtonTracksCounts() {
        assertTrue(AutoIvRecords.save(context, "second", JSONObject()
            .put("recordId", "second").put("cp", 600), insert = true))
        ReaderHistoryDialog.show(context)
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val delete = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val list = dialog.listView
        assertTrue(list.isItemChecked(0))
        assertTrue(list.isItemChecked(1))
        assertEquals("2 件を削除", delete.text)
        list.performItemClick(list.getChildAt(0), 0, 0)
        assertEquals("1 件を削除", delete.text)
        val kept = AutoIvRecords.load(context).first().recordId
        delete.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf(kept), AutoIvRecords.load(context).map { it.recordId })
        assertEquals(1, AutoIvRecords.undoDelete(context))
        assertEquals(2, AutoIvRecords.load(context).size)
    }

    @Test fun tallSettingsMenuStaysInsideTheVisibleAreaOnSmallScreens() {
        val menuTop = com.example.pokemonivreader.readerquickmenu.menuTop(24, 380, 290, 338, 356, 4)
        assertEquals(24, menuTop)
        assertEquals(380, menuTop + 356)
        assertEquals(98, com.example.pokemonivreader.readerquickmenu.menuTop(24, 710, 46, 94, 280, 4))
    }

    @Test fun groupsRecordsBySpeciesAndDeletesSelectedSpeciesOnly() {
        assertTrue(AutoIvRecords.save(context, "row-2", JSONObject()
            .put("recordId", "row-2").put("sourceId", "quagsire").put("source", "ヌオー")
            .put("cp", 500).put("attack", 0).put("defense", 15).put("hp", 15), insert = true))
        assertTrue(AutoIvRecords.save(context, "row-3", JSONObject()
            .put("recordId", "row-3").put("sourceId", "quagsire").put("source", "ヌオー")
            .put("cp", 600).put("attack", 1).put("defense", 14).put("hp", 14), insert = true))

        val groups = AutoIvRecords.speciesGroups(context)
        assertEquals(2, groups.size)
        assertEquals("ヌオー", groups[0].species)
        assertEquals(2, groups[0].count)

        assertEquals(2, AutoIvRecords.deleteMany(context, groups[0].keys))
        val remaining = AutoIvRecords.speciesGroups(context)
        assertEquals(1, remaining.size)
        assertNotEquals("ヌオー", remaining.single().species)
    }
}
