package com.example.pokemonivreader.overlayqueue

import android.app.Application
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class GoIndividualStopViewTest {
    @Test fun narrowLayoutShowsFullStatusAndKeepsStopReachable() {
        var stopped = false
        val popup = GoIndividualStopView(RuntimeEnvironment.getApplication()) { stopped = true }
        val content = GoStopPopupContent()
        content.beginIndividual("Stunky&cp131")
        val status = (1..35).joinToString("\n") { "Pokémon GOの検索結果を確認中 $it" }
        content.update(status)
        popup.render(content)
        popup.measure(View.MeasureSpec.makeMeasureSpec(164, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
        popup.layout(0, 0, popup.measuredWidth, popup.measuredHeight)
        assertEquals("処理対象 CP 131", popup.cpLabel.text.toString())
        assertEquals(status, popup.statusLabel.text.toString())
        assertNull(popup.statusLabel.ellipsize)
        assertTrue(popup.statusLabel.lineCount >= 35)
        assertTrue(popup.statusLabel.height > popup.statusScroll.height)
        assertTrue(popup.stopButton.bottom <= popup.statusScroll.top)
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
        assertEquals(View.GONE, popup.statusScroll.visibility)
        assertEquals("", popup.statusLabel.text.toString())
        content.update("次の個体を確認中")
        popup.render(content)
        assertEquals("次の個体を確認中", popup.statusLabel.text.toString())
        assertEquals(View.VISIBLE, popup.statusScroll.visibility)
    }
}
