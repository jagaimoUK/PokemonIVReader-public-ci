package com.example.pokemonivreader.overlayqueue

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.WindowManager
import android.widget.PopupMenu
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class GoPipPlacementGuideTest {
    private lateinit var context: Context
    private var controller: OverlayCopyQueueController? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("overlay_copy_queue.db")
        context.getSharedPreferences("overlay_copy_queue_settings", 0).edit().clear().commit()
        context.getSharedPreferences("overlay_queue_placement", 0).edit().clear().commit()
        context.getSharedPreferences("go_button_templates_v1", 0).edit().clear().commit()
        context.getSharedPreferences("pokemon_iv_reader", 0).edit().clear().commit()
        ShadowSettings.setCanDrawOverlays(true)
    }

    @After
    fun tearDown() {
        controller?.destroy()
        SearchOverlayVisibility.setActive(false)
    }

    @Test
    fun fullWorkflowOverlayLeavesNoSafeSpaceForStandardPipOnPortraitPhone() {
        val eval = GoPipPlacementGuide.evaluate(
            screenWidth = 1080,
            screenHeight = 2400,
            density = 2.75f,
            safeInsets = GoPipPlacementGuide.RectBox(0, 88, 0, 132),
        )
        val zoneIds = eval.zones.map { it.id }.toSet()
        assertTrue(zoneIds.containsAll(listOf(
            "search_bar", "search_clear", "cards_grid", "nickname_pencil",
            "name_bar_ok", "name_dialog_ok", "detail_menu", "tag_menu",
            "tag_list_rows", "tag_done", "detail_close", "select_all",
            "bulk_tag", "favorite_star", "search_bottom_ok",
        )))
        assertFalse(eval.hasSafePlacement)
        assertTrue(eval.safeCandidates.isEmpty())
        assertEquals(GoPipPlacementGuide.SmallWindowSource.DEFAULT_PIP, eval.smallWindowSource)
        val summary = GoPipPlacementGuide.summaryMessage(eval)
        assertTrue(summary.contains("安全な配置候補はありません"))
    }

    @Test
    fun safePlacementFinderFindsExactNonOverlappingCandidateWhenSmallWindowFits() {
        val eval = GoPipPlacementGuide.evaluate(
            screenWidth = 1080,
            screenHeight = 2400,
            density = 2.75f,
            safeInsets = GoPipPlacementGuide.RectBox(0, 0, 0, 0),
            // A hypothetical tiny 120x48 window can fit inside the top-left 0..0.07H strip (0..168px).
            smallWindowSizeOverride = 120 to 48,
        )
        assertTrue(eval.hasSafePlacement)
        val first = eval.safeCandidates.first()
        assertEquals(120, first.width)
        assertEquals(48, first.height)
        assertTrue(eval.workArea.left <= first.left && first.right <= eval.workArea.right)
        assertTrue(eval.workArea.top <= first.top && first.bottom <= eval.workArea.bottom)
        assertTrue(eval.zones.none { it.rect.intersects(first) })
        assertTrue(eval.assumedKeyboardZone?.intersects(first) != true)
        assertTrue(GoPipPlacementGuide.summaryMessage(eval).contains("安全な配置候補あり"))
    }

    @Test
    fun activeForeignPipReportsSizeAndConflictingStages() {
        // External PiP covering right-side TAG_MENU area (~x=600..1040, y=900..1150)
        val pip = GoPipPlacementGuide.RectBox(600, 900, 1040, 1150)
        val eval = GoPipPlacementGuide.evaluate(
            screenWidth = 1080,
            screenHeight = 2400,
            density = 2.75f,
            activePipBounds = listOf(pip),
        )
        assertEquals(GoPipPlacementGuide.SmallWindowSource.ACTIVE_PIP, eval.smallWindowSource)
        assertEquals(440, eval.smallWindowWidth)
        assertEquals(250, eval.smallWindowHeight)
        assertTrue(eval.conflictingZones.contains("TAG"))
        assertTrue(eval.conflictingZones.contains("個体選択"))
        assertTrue(GoPipPlacementGuide.summaryMessage(eval).contains("TAG"))
    }

    @Test
    fun dynamicLearnedYRatiosAndKeyboardExpandAffectedZones() {
        val dynamic = GoPipPlacementGuide.DynamicInput(
            firstCardNorm = doubleArrayOf(0.02, 0.12, 0.30, 0.40, 0.45),
            learnedYRatios = mapOf(GoLearningTarget.TAG_MENU to listOf(0.20f)),
        )
        val ime = listOf(GoPipPlacementGuide.RectBox(0, 1400, 1080, 2400))
        val eval = GoPipPlacementGuide.evaluate(
            screenWidth = 1080,
            screenHeight = 2400,
            density = 2.75f,
            keyboardBounds = ime,
            dynamicInput = dynamic,
        )
        val cards = eval.zones.single { it.id == "cards_grid" }.rect
        val tagMenu = eval.zones.single { it.id == "tag_menu" }.rect
        assertTrue(cards.top <= (2400 * 0.12f).toInt() + 1)
        assertTrue(tagMenu.top <= (2400 * 0.15f).toInt() + 1)
        assertTrue(eval.zones.any { it.id == "active_ime_0" })
        assertNull(eval.assumedKeyboardZone)
    }

    @Test
    fun menuToggleShowsNonTouchableGuideWithoutAffectingCoveredRectsAndHidesOnCapture() {
        val c = OverlayCopyQueueController.get(context).also { controller = it }
        c.foreignPipBoundsProvider = { listOf(Rect(620, 950, 1040, 1180)) }
        c.keyboardBoundsProvider = { emptyList() }
        c.openPanel()

        val panelField = OverlayCopyQueueController::class.java.getDeclaredField("panel").apply { isAccessible = true }
        val statusField = OverlayCopyQueueController::class.java.getDeclaredField("inputStatus").apply { isAccessible = true }
        val guideField = OverlayCopyQueueController::class.java.getDeclaredField("pipGuideView").apply { isAccessible = true }
        val panel = panelField.get(c) as View

        fun autoInputSubmenu(): android.view.Menu {
            val menu = PopupMenu(context, panel).menu
            c.populateOtherMenu(menu)
            return (0 until menu.size()).map(menu::getItem).single { it.title == "自動入力" }.subMenu!!
        }

        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val coveredBefore = OverlayCopyQueueController.coveredRects().size

        val initialMenu = autoInputSubmenu()
        val showItem = (0 until initialMenu.size()).map(initialMenu::getItem).single { it.title == "小窓の配置ガイド" }
        assertTrue(initialMenu.performIdentifierAction(showItem.itemId, 0))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val guideView = guideField.get(c) as? GoPipPlacementGuideView
        assertNotNull(guideView)
        val lp = guideView!!.layoutParams as WindowManager.LayoutParams
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        // Guide must never appear in coveredRects so existing tap-safety checks remain untouched.
        assertEquals(coveredBefore, OverlayCopyQueueController.coveredRects().size)

        // Render the guide view cleanly without exceptions.
        guideView.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
        )
        guideView.layout(0, 0, 1080, 2400)
        val bitmap = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        guideView.draw(Canvas(bitmap))
        bitmap.recycle()

        val status = (statusField.get(c) as TextView).text.toString()
        assertTrue(status.contains("小窓の配置ガイド"))

        // Hides during screen capture / tap pause and restores cleanly.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val restore = OverlayCopyQueueController.pauseVisualOverlay(persistent = true)
        assertEquals(View.INVISIBLE, guideView.visibility)
        restore()
        assertEquals(View.VISIBLE, guideView.visibility)

        // Collapsing panel keeps the guide visible so the user can drag external PiP around GO.
        c.closePanel()
        assertNotNull(guideField.get(c))

        // Reopen panel and toggle off via menu.
        c.openPanel()
        val openMenu = autoInputSubmenu()
        val hideItem = (0 until openMenu.size()).map(openMenu::getItem).single { it.title == "小窓の配置ガイドを隠す" }
        assertTrue(openMenu.performIdentifierAction(hideItem.itemId, 0))
        assertNull(guideField.get(c))

        // Re-enable and verify destroy() cleans up the guide window.
        val menuAgain = autoInputSubmenu()
        val showAgain = (0 until menuAgain.size()).map(menuAgain::getItem).single { it.title == "小窓の配置ガイド" }
        assertTrue(menuAgain.performIdentifierAction(showAgain.itemId, 0))
        assertNotNull(guideField.get(c))
        c.destroy()
        assertNull(guideField.get(c))
    }
}
