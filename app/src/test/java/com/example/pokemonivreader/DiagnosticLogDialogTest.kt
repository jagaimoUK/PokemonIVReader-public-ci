package com.example.pokemonivreader

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=android.app.Application::class)
class DiagnosticLogDialogTest {
    @Test fun reportIsSelectableAndCopiesOnlyAfterExplicitButtonPress() {
        val activity=Robolectric.buildActivity(Activity::class.java).setup().get()
        val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        ClipboardCopy.write(activity,"before","unchanged")
        val report="2026-11-07 / STOP / SCREEN_CHANGED\n2026-11-07 / CAPTURE / REVIEW"
        val dialog=DiagnosticLogDialog.show(activity,"停止ログ",report){}
        assertEquals("unchanged",clipboard.primaryClip!!.getItemAt(0).text.toString())
        fun selectable(view:android.view.View):TextView? {
            if(view is TextView && view.text.toString()==report)return view
            return if(view is android.view.ViewGroup)(0 until view.childCount).firstNotNullOfOrNull{selectable(view.getChildAt(it))}else null
        }
        assertTrue(selectable(dialog.window!!.decorView)!!.isTextSelectable)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertEquals(report,clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertTrue(dialog.isShowing)
        dialog.dismiss();activity.finish()
    }
    @Test fun tabsCopyTheSelectedLogOrBothWithoutManualSelection() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val dialog = DiagnosticLogDialog.showAutomationTabs(activity, "automatic sample", "window sample") {}
        fun find(view: android.view.View, label: String): TextView? = when {
            view is TextView && view.text.toString() == label -> view
            view is android.view.ViewGroup ->
                (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), label) }
            else -> null
        }
        fun click(label: String) = checkNotNull(find(dialog.window!!.decorView, label)).performClick()
        fun copied() = clipboard.primaryClip!!.getItemAt(0).text.toString()
        click("表示中をコピー")
        assertEquals("automatic sample", copied())
        click("GO単体撮影")
        click("表示中をコピー")
        assertEquals("window sample", copied())
        click("両方をコピー")
        assertTrue(copied().contains("automatic sample"))
        assertTrue(copied().contains("window sample"))
        dialog.dismiss(); activity.finish()
    }

    @Test fun tabbedCardsShowRelativeTimeMarkAllStarredLogsAndCopyBundle() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val autoStar = com.example.pokemonivreader.overlayqueue.GoAutomationMetrics.StopLogItem(
            timeMs = 100L, relativeTime = "5分前", timestamp = "2026-12-02 16:30:59 +0900",
            header = "5分前（12/02 16:30:59） / 停止 / INDIVIDUAL", summary = "id=err1",
            detail = "AUTO_ERR_DETAIL", starred = true,
        )
        val winStar = autoStar.copy(detail = "WIN_ERR_DETAIL", starred = true)
        val dialog = DiagnosticLogDialog.showAutomationTabs(
            activity, listOf(autoStar), listOf(winStar), "fallbackA", "fallbackW", "STAR_BUNDLE_ALL",
        ) {}
        fun findText(view: android.view.View, predicate: (String) -> Boolean): TextView? = when {
            view is TextView && predicate(view.text.toString()) -> view
            view is android.view.ViewGroup ->
                (0 until view.childCount).firstNotNullOfOrNull { findText(view.getChildAt(it), predicate) }
            else -> null
        }
        val root = dialog.window!!.decorView
        assertNotNull(findText(root) { it == "自動入力（★1）" })
        assertNotNull(findText(root) { it == "GO単体撮影（★1）" })
        val cardHeader = checkNotNull(findText(root) { it.startsWith("▶ ★ 5分前") })
        (cardHeader.parent as android.view.View).performClick()
        assertEquals("AUTO_ERR_DETAIL", clipboard.primaryClip!!.getItemAt(0).text.toString())
        checkNotNull(findText(root) { it == "★ 解決に必要なログをすべてコピー" }).performClick()
        assertEquals("STAR_BUNDLE_ALL", clipboard.primaryClip!!.getItemAt(0).text.toString())
        dialog.dismiss(); activity.finish()
    }

    @Test fun stopGuidanceDialogCopiesStarredBundle() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val dialog = DiagnosticLogDialog.buildStopGuidanceDialog(activity, "時間切れで停止しました", "BUNDLE_TEXT") {}
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("BUNDLE_TEXT", clipboard.primaryClip!!.getItemAt(0).text.toString())
        dialog.dismiss(); activity.finish()
    }

    @Test fun unifiedReaderAndBoxLogDialogFiltersAndCopiesStarredBundle() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val diag = ReaderDiagnostics(activity).apply {
            clear()
            recordBoxEvent(
                ReaderDiagnostics.BoxEventInput(
                    attemptId = "a99",
                    sessionId = "s99",
                    kind = "BOX_RECOLLECT",
                    stage = "READING_BOX_PAGE",
                    reason = "NO_PROGRESS",
                    automatic = false,
                    collected = 6,
                    missing = 1,
                    saved = 0,
                    nextIndex = 5,
                    trace = "recollect missing=1->1 result=NO_PROGRESS",
                    failed = true,
                )
            )
        }
        val dialog = DiagnosticLogDialog.showReaderAndBoxLogs(activity, diag, "=== BOX LIST ===") {}
        fun findText(view: android.view.View, predicate: (String) -> Boolean): TextView? = when {
            view is TextView && predicate(view.text.toString()) -> view
            view is android.view.ViewGroup ->
                (0 until view.childCount).firstNotNullOfOrNull { findText(view.getChildAt(it), predicate) }
            else -> null
        }
        val root = dialog.window!!.decorView
        assertNotNull(findText(root) { it.startsWith("すべて") })
        assertNotNull(findText(root) { it.startsWith("停止") })
        assertNotNull(findText(root) { it.startsWith("BOX") })
        checkNotNull(findText(root) { it == "★ 最新関連ログをすべてコピー" }).performClick()
        assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().contains("result=NO_PROGRESS"))
        checkNotNull(findText(root) { it == "BOX" || it.startsWith("BOX（") }).performClick()
        checkNotNull(findText(root) { it == "BOXリストをコピー" }).performClick()
        assertEquals("=== BOX LIST ===", clipboard.primaryClip!!.getItemAt(0).text.toString())
        dialog.dismiss(); activity.finish()
    }
}
