package com.example.pokemonivreader

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BoxBadgeTemplateMatcherDeviceTest {
    private val grid = Rect(0, 0, 1035, 800)
    private val background = 0xfff4faf6.toInt()
    private val lavender = 0xffc999eb.toInt()
    private val cyan = 0xff80e0e4.toInt()

    @Test fun realShapeSilhouettesAcrossColumnsAndScales() {
        for (column in 0..2) for (purified in listOf(false, true)) {
            val left = column * 345
            val x = left + 4 + 40 * column
            val y = 270
            val w = if (purified) 72 else 54
            val h = if (purified) 73 else 60
            val rows = if (purified) BoxBadgeTemplateMatcher.purifiedRows else BoxBadgeTemplateMatcher.shadowRows
            val result = BoxStatusBadge.detectWithReason(left, left + 345, 100, grid, emptyList()) { px, py ->
                if (px in x until x+w && py in y until y+h &&
                    rows[(py-y)*24/h][(px-x)*24/w] == '#') {
                    if (purified) cyan else lavender
                } else background
            }
            assertEquals("native matcher must be exercised", "opencv", result.engine)
            assertEquals(setOf(if (purified) BoxSlotStatus.PURIFIED else BoxSlotStatus.SHADOW), result.evidence)
        }
    }

    @Test fun rejectsBlankSolidColorAndOccludedMark() {
        val blank = BoxStatusBadge.detectWithReason(0, 345, 100, grid, emptyList()) { _, _ -> background }
        assertTrue(blank.evidence.isEmpty())
        val solid = BoxStatusBadge.detectWithReason(0, 345, 100, grid, emptyList()) { _, _ -> lavender }
        assertEquals("opencv", solid.engine)
        assertTrue(solid.evidence.isEmpty())
        val blocked = BoxStatusBadge.detectWithReason(0, 345, 100, grid, listOf(Rect(55, 245, 100, 300))) { _, _ -> lavender }
        assertEquals(BoxStatusBadge.Reason.OBSCURED, blocked.reason)
    }
}
