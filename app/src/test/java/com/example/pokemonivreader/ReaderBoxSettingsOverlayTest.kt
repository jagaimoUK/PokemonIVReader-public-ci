package com.example.pokemonivreader

import android.app.Activity
import android.app.AlertDialog
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.RadioButton
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ReaderBoxSettingsOverlayTest {
    private lateinit var activity: Activity

    @Before fun setup() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        ShadowSettings.setCanDrawOverlays(true)
    }

    private fun field(popup: ReaderResumePopup, name: String) =
        popup.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(popup)

    private fun root(popup: ReaderResumePopup) = field(popup, "root") as View
    private fun menu(popup: ReaderResumePopup) = field(popup, "boxSettingsDialog") as AlertDialog

    private fun views(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun labels(v: View) = views(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun click(v: View, label: String) {
        assertTrue("Expected clickable: $label", views(v).filterIsInstance<TextView>().single { it.text.toString() == label }.performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun click(dialog: AlertDialog, label: String) = click(dialog.window!!.decorView, label)

    private fun review(log: String? = null, openLogs: (() -> Unit)? = null) = BoxReverseAutoScan.BoxCpReview(
        missing = emptyList(),
        message = "BOXを確認しています",
        canContinueCollection = true,
        collectedCps = listOf(547, 713, 496),
        savedCount = 0,
        diagnosticLog = log,
        onOpenLogs = openLogs,
    )

    @Test fun reviewKeepsRecoveryDirectAndSettingsHasBackResizeAndLifecycle() {
        val popup = ReaderResumePopup(activity)
        val decisions = mutableListOf<BoxReverseAutoScan.BoxCpDecision>()
        val metrics = activity.resources.displayMetrics
        val originalWidth = metrics.widthPixels
        try {
            metrics.widthPixels = (320 * metrics.density).toInt()
            assertTrue(popup.showBoxCpGaps(review("合成BOX診断")) { decisions += it })
            val first = root(popup)
            val initialWidth = (first.layoutParams as WindowManager.LayoutParams).width
            val direct = labels(first)
            for (label in listOf("CP手入力", "この画面を再読み取り", "操作を続ける", "個体値へ", "最初から読み直す")) {
                assertTrue("Keep $label in the BOX review overlay", label in direct)
            }
            assertFalse("Reset is deliberately grouped", "CPリストをリセット" in direct)
            assertFalse("Diagnostics are grouped", "ログコピー" in direct)

            click(first, "設定")
            val firstDialog = menu(popup)
            assertTrue(firstDialog.isShowing)
            assertFalse(labels(firstDialog.window!!.decorView).contains("評価方法"))
            click(firstDialog, "収集計画")
            assertTrue(labels(firstDialog.window!!.decorView).contains("CPリストをリセット"))
            firstDialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            firstDialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            assertTrue(firstDialog.isShowing)
            assertTrue(labels(firstDialog.window!!.decorView).containsAll(listOf("表示", "収集計画", "診断ログ")))
            assertSame(first, root(popup))
            assertTrue(decisions.isEmpty())

            click(firstDialog, "表示")
            click(firstDialog, "表示サイズ：拡大")
            assertFalse(firstDialog.isShowing)
            assertNotSame(first, root(popup))
            val expandedWidth = (root(popup).layoutParams as WindowManager.LayoutParams).width
            assertTrue(expandedWidth > initialWidth)
            assertTrue(expandedWidth < metrics.widthPixels)
            click(root(popup), "設定")
            val nextDialog = menu(popup)
            click(nextDialog, "表示")
            assertTrue(labels(nextDialog.window!!.decorView).contains("表示サイズ：標準"))
            click(nextDialog, "戻る")
            click(nextDialog, "診断ログ")
            assertTrue(labels(nextDialog.window!!.decorView).contains("ログコピー"))
            click(nextDialog, "戻る")
            click(nextDialog, "閉じる")
            assertFalse(nextDialog.isShowing)
            assertTrue(decisions.isEmpty())

            click(root(popup), "設定")
            click(menu(popup), "収集計画")
            click(menu(popup), "CPリストをリセット")
            assertEquals(listOf(BoxReverseAutoScan.BoxCpDecision.Reset), decisions)
            click(root(popup), "設定")
            val active = menu(popup)
            popup.dismiss()
            assertFalse(active.isShowing)
            assertFalse(popup.isShowing)
        } finally {
            metrics.widthPixels = originalWidth
            popup.dismiss()
        }
    }

    @Test fun stoppedBoxCanReadSettingsWithoutRestartingAnyScan() {
        val popup = ReaderResumePopup(activity)
        var starts = 0
        var openedLogs = 0
        try {
            popup.showBoxResume(
                state = BoxReverseCheckpoint.State(listOf(547), 0, 0),
                stopReasonText = "中断",
                stopLog = "読み取り停止の合成ログ",
                cpReport = "CP547",
                onOpenLogs = { openedLogs++ },
                onResume = { starts++ },
                onRestart = { starts++ },
            )
            assertTrue(labels(root(popup)).containsAll(listOf("この個体から再開", "最初から読み直す")))
            click(root(popup), "設定")
            val dialog = menu(popup)
            assertFalse(labels(dialog.window!!.decorView).contains("収集計画"))
            click(dialog, "診断ログ")
            assertTrue(labels(dialog.window!!.decorView).containsAll(listOf("ログコピー", "CPリストコピー")))
            click(dialog, "ログ一覧")
            assertEquals(0, starts)
            assertEquals(1, openedLogs)
            assertFalse(dialog.isShowing)
            assertFalse(popup.isShowing)
        } finally {
            popup.dismiss()
        }
    }

    @Test fun assessmentModeReflectsConfirmedStateAndResultsClearWithoutStartingCapture() {
        var enabled = false
        var acceptsWrite = true
        val changes = mutableListOf<Boolean>()
        val results = BoxPurificationPreviewSession()
        val setting = BoxPurifiedEvaluationSetting(
            isEnabled = { enabled },
            setEnabled = {
                if (acceptsWrite) {
                    enabled = it
                    changes += it
                    if (!enabled) results.clear()
                }
            },
        )
        var sendRequests = 0
        var requested: (() -> Boolean)? = null
        val popup = ReaderResumePopup(
            activity, setting,
            boxPreviewResults = { if (enabled) results.snapshot() else null },
            sendBoxPreview = { active, _ -> sendRequests++; requested = active },
        )
        val anchor = TextView(activity)
        activity.setContentView(anchor)
        var starts = 0
        val quick = com.example.pokemonivreader.readerquickmenu.ReaderQuickMenuPopup(
            activity,
            boxRead = { starts++ },
            boxSettings = popup::showIdleBoxSettings,
        )
        try {
            quick.toggle(anchor)
            assertTrue(quick.isShowing)
            val quickRoot = quick.javaClass.getDeclaredField("content").apply { isAccessible = true }.get(quick) as View
            click(quickRoot, "BOX設定")
            assertFalse(quick.isShowing)
            assertEquals(0, starts)
            val dialog = menu(popup)
            click(dialog, "評価方法")
            fun choice(prefix: String) = views(dialog.window!!.decorView).filterIsInstance<RadioButton>()
                .single { it.text.toString().startsWith(prefix) }
            assertTrue(choice("検出どおり").isChecked)
            assertFalse(choice("リトレーン後").isChecked)
            assertTrue(labels(dialog.window!!.decorView).any {
                "TL25以上・相棒CPブーストなし" in it && "実測CP・元の個体値・シャドウ記録は変更しません" in it
            })
            click(dialog, "リトレーン後として試算")
            assertTrue(choice("リトレーン後").isChecked)
            results.record(results.generation, "r1", BoxPurificationPreviewSession.Card(
                "リトレーン後の試算：合成個体", listOf(
                    "前提：TL25以上・相棒CPブーストなし",
                    "元の個体値（検索で使う）：5 / 14 / 15",
                    "実測CP1420 → 試算用CP1560",
                    "スーパーリーグ：上限超過",
                ),
            ))
            results.record(results.generation, "r2", BoxPurificationPreviewSession.Card(
                "リトレーン後の試算：合成未確認", listOf("試算保留：元のCPからPLを特定できません"),
            ))
            click(dialog, "戻る")
            click(dialog, "この回の試算")
            val displayed = labels(dialog.window!!.decorView).joinToString("\n")
            for (expected in listOf("元の個体値（検索で使う）：5 / 14 / 15", "実測CP1420 → 試算用CP1560",
                "スーパーリーグ：上限超過", "試算保留：元のCPからPLを特定できません")) {
                assertTrue(expected, expected in displayed)
            }
            assertFalse(displayed.contains("r1"))
            assertFalse(displayed.contains("r2"))
            assertEquals(0, sendRequests)
            click(dialog, "リトレーン後で厳選を試算")
            assertEquals(1, sendRequests)
            assertTrue(requested!!.invoke())
            click(dialog, "戻る")
            assertFalse("Leaving a pending preview invalidates its launch", requested!!.invoke())
            click(dialog, "この回の試算")
            assertFalse("Reopening cannot revive a stale send", requested!!.invoke())
            click(dialog, "戻る")
            click(dialog, "評価方法")
            click(dialog, "検出どおり")
            assertTrue(choice("検出どおり").isChecked)
            assertTrue(results.snapshot().cards.isEmpty())
            acceptsWrite = false
            click(dialog, "リトレーン後として試算")
            assertTrue(choice("検出どおり").isChecked)
            assertTrue(labels(dialog.window!!.decorView).any { "評価設定を確認できません" in it })
            val oldChoice = choice("リトレーン後")
            acceptsWrite = true
            dialog.dismiss()
            oldChoice.performClick()
            assertEquals("A detached control cannot change the mode", listOf(true, false), changes)
            popup.showIdleBoxSettings()
            assertFalse(labels(menu(popup).window!!.decorView).contains("この回の試算"))
            assertEquals(0, starts)
        } finally {
            quick.destroy()
            popup.dismiss()
        }
    }
}
