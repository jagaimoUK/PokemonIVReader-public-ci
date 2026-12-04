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
}
