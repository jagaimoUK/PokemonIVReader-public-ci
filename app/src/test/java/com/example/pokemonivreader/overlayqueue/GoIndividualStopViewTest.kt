package com.example.pokemonivreader.overlayqueue

import android.app.Application
import android.content.res.Configuration
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class GoIndividualStopViewTest {
    @Test
    @Config(qualifiers = "w320dp-h480dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowLayoutWithLargeFontShowsFullStatusAndKeepsStopReachable() {
        val base = RuntimeEnvironment.getApplication()
        val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            fontScale = 1.6f
        })
        var stopped = false
        val popup = GoIndividualStopView(context) { stopped = true }
        val content = GoStopPopupContent().apply {
            beginIndividual("Stunky&cp131")
            update("Pokémon GOの検索結果と処理対象を確認中です。検索結果に同じCPの個体が複数あります。")
        }
        popup.render(content)
        val width = View.MeasureSpec.makeMeasureSpec(164, View.MeasureSpec.AT_MOST)
        val height = View.MeasureSpec.makeMeasureSpec(416, View.MeasureSpec.AT_MOST)
        popup.measure(width, height)
        popup.layout(0, 0, popup.measuredWidth, popup.measuredHeight)

        assertEquals("処理対象 CP 131", popup.cpLabel.text.toString())
        assertEquals(content.status, popup.statusLabel.text.toString())
        assertNull(popup.statusLabel.ellipsize)
        val wrappedText = popup.statusLabel.layout
        assertTrue(wrappedText.lineCount > 1)
        assertEquals(content.status.length, wrappedText.getLineEnd(wrappedText.lineCount - 1))
        assertTrue(wrappedText.height + popup.statusLabel.compoundPaddingTop +
            popup.statusLabel.compoundPaddingBottom <= popup.statusLabel.height)
        assertSame(popup, popup.statusLabel.parent)
        assertFalse(popup.statusLabel.isClickable)
        assertTrue(popup.stopButton.bottom <= popup.statusLabel.top)
        assertTrue(popup.statusLabel.bottom <= popup.height)
        popup.stopButton.performClick()
        assertTrue(stopped)
    }

    @Test fun statusWithoutAnIndividualIsAlsoShownSeparatelyFromStop() {
        val popup = GoIndividualStopView(RuntimeEnvironment.getApplication()) {}
        val content = GoStopPopupContent().apply { update("進捗を確認しています。") }
        popup.render(content)
        assertEquals(View.GONE, popup.cpLabel.visibility)
        assertEquals("進捗を確認しています。", popup.statusLabel.text.toString())
        assertNull(popup.statusLabel.ellipsize)
        assertEquals("⏹ 停止", popup.stopButton.text.toString())
    }

    @Test fun nextIndividualAndMissingCpClearThePreviousContent() {
        val popup = GoIndividualStopView(RuntimeEnvironment.getApplication()) {}
        val content = GoStopPopupContent()
        content.beginIndividual("Stunky&cp131")
        content.update("前の個体を確認中")
        popup.render(content)
        content.beginIndividual("Stunky")
        popup.render(content)
        assertEquals(View.GONE, popup.cpLabel.visibility)
        assertEquals(View.GONE, popup.statusLabel.visibility)
        assertEquals("", popup.statusLabel.text.toString())
        content.update("次の個体を確認中")
        popup.render(content)
        assertEquals("次の個体を確認中", popup.statusLabel.text.toString())
        assertEquals(View.VISIBLE, popup.statusLabel.visibility)
    }

    @Test fun stopButtonLongPressShowsHelpWithoutStoppingAndPolicyRecognizesOccludedTopCountBox() {
        var stopped = 0
        val popup = GoIndividualStopView(RuntimeEnvironment.getApplication()) { stopped++ }
        assertTrue(popup.stopButton.performLongClick())
        assertEquals(0, stopped)
        assertTrue((popup.background as android.graphics.drawable.GradientDrawable).cornerRadius > 0f)
        assertTrue((popup.stopButton.background as android.graphics.drawable.GradientDrawable).cornerRadius > 0f)

        val gridBars = listOf(
            GoWorkflowPolicy.Box(40, 400, 200, 412),
            GoWorkflowPolicy.Box(340, 400, 500, 412),
            GoWorkflowPolicy.Box(640, 400, 800, 412),
        )
        val occludedTopBox = GoWorkflowPolicy.observe(
            lines = listOf(
                GoWorkflowPolicy.Line("CP1500", GoWorkflowPolicy.Box(80, 310, 160, 335)),
                GoWorkflowPolicy.Line("CP1400", GoWorkflowPolicy.Box(380, 310, 460, 335)),
            ),
            width = 900,
            height = 1800,
            keyboard = false,
            close = null,
            visualBars = gridBars,
        )
        assertTrue(occludedTopBox.list)
        assertFalse(occludedTopBox.detail)
        assertNull(occludedTopBox.count)

        val coordinator = GoStopOverlayCoordinator()
        assertTrue(coordinator.requiresAccessibilityStopOverlay)
        coordinator.beginReader(showAccessibilityStopOverlay = false)
        assertFalse(coordinator.requiresAccessibilityStopOverlay)
        coordinator.releaseReader()
        assertTrue(coordinator.requiresAccessibilityStopOverlay)
        coordinator.beginReader(showAccessibilityStopOverlay = true)
        assertTrue(coordinator.requiresAccessibilityStopOverlay)
        coordinator.releaseAll()
        assertTrue(coordinator.requiresAccessibilityStopOverlay)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun separatedWindowsMakeStatusPassthroughAndMoveActionOnlyOnOverlap() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        var stopClicks = 0
        val overlay = GoAutomationStopOverlay(activity) { stopClicks++ }
        try {
            assertTrue(overlay.showIndividual("Stunky&cp131"))
            overlay.update("Pokémon GOの検索欄と重なる位置に表示される長いステータス文です。".repeat(3))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            val actions = checkNotNull(overlay.actionView)
            val status = checkNotNull(overlay.statusView)
            val aParams = actions.layoutParams as android.view.WindowManager.LayoutParams
            val sParams = status.layoutParams as android.view.WindowManager.LayoutParams

            // Separate windows: action is touchable; status is FLAG_NOT_TOUCHABLE passthrough.
            assertNotSame(actions, status)
            assertEquals(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, aParams.type)
            assertEquals(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, sParams.type)
            assertEquals(0, aParams.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            assertNotEquals(0, aParams.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            assertNotEquals(0, sParams.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            assertNotEquals(0, sParams.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

            // Layout both views explicitly for deterministic coordinate assertions.
            val dm = activity.resources.displayMetrics
            actions.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
            )
            actions.layout(aParams.x, aParams.y, aParams.x + actions.measuredWidth, aParams.y + actions.measuredHeight)
            status.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
            )
            status.layout(sParams.x, sParams.y, sParams.x + status.measuredWidth, sParams.y + status.measuredHeight)

            // Stopping works normally via actionView; passthrough status keeps target CP and wrapped text.
            assertTrue(actions.stopButton.performLongClick())
            assertEquals(0, stopClicks)
            actions.stopButton.performClick()
            assertEquals(1, stopClicks)
            assertEquals("処理対象 CP 131", status.cpLabel.text.toString())
            assertEquals(View.VISIBLE, status.cpLabel.visibility)
            assertNull(status.statusLabel.ellipsize)
            assertEquals(Int.MAX_VALUE, status.statusLabel.maxLines)

            // Capture OCR mask covers both windows when individual CP is shown, while touchableBounds excludes status.
            val touchRect = checkNotNull(overlay.touchableBounds())
            assertEquals(actions.width, touchRect.width())
            assertEquals(actions.height, touchRect.height())
            val maskRects = overlay.captureMaskRects()
            assertEquals(2, maskRects.size)

            // Search bar below actionView overlapping ONLY passthrough status needs no move and is NOT blocked.
            val statusOnlyTarget = android.graphics.Rect(sParams.x + 4, sParams.y + 4, sParams.x + 80, sParams.y + 40)
            if (!android.graphics.Rect.intersects(touchRect, statusOnlyTarget)) {
                assertEquals(false, overlay.avoidTapOverlap(statusOnlyTarget))
            }

            // Target intersecting actionView itself moves ONLY actionView (and syncs status) to safe position.
            val overlappingActionTarget = android.graphics.Rect(
                touchRect.left,
                touchRect.top,
                touchRect.right,
                touchRect.bottom,
            )
            assertEquals(true, overlay.avoidTapOverlap(overlappingActionTarget))
            val movedRect = checkNotNull(overlay.touchableBounds())
            assertFalse(android.graphics.Rect.intersects(movedRect, overlappingActionTarget))

            // If every safe candidate is blocked, avoidTapOverlap fails closed (null).
            val fullBlock = listOf(android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels))
            assertNull(overlay.avoidTapOverlap(movedRect, fullBlock))
        } finally {
            overlay.close()
        }
        assertNull(overlay.actionView)
        assertNull(overlay.statusView)
        assertNull(overlay.touchableBounds())
        assertTrue(overlay.captureMaskRects().isEmpty())
    }
}
