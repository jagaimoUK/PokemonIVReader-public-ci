package com.example.pokemonivreader

import android.graphics.Rect
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxShadowBadgeTest {
    private val lavender = 0xffc999eb.toInt()
    private val background = 0xfff4faf6.toInt()

    private fun flame(x: Float, y: Float): Boolean {
        val halfWidth = when {
            y < .43f || y > .60f -> return false
            y < .47f -> .014f
            y < .50f -> .038f
            y < .55f -> .071f
            y < .58f -> .056f
            else -> .031f
        }
        val center = if (y < .47f) .30f else .28f
        return abs(x - center) < halfWidth
    }

    @Test fun detectsPositiveMarkerInAllColumnsAtDifferentScales() {
        for (width in listOf(160, 291, 360)) {
            for (column in 0..2) {
                val left = column * width
                val cpY = 100 + column * 230
                val result = BoxShadowBadge.detect(left, left + width, cpY,
                    Rect(0, 0, width * 3, 950), emptyList()) { x, y ->
                    if (flame((x - left).toFloat() / width, (y - cpY).toFloat() / width)) lavender
                    else background
                }
                assertEquals(setOf(BoxSlotStatus.SHADOW), result)
            }
        }
    }

    @Test fun absentClippedObscuredOrDifferentShapeAndColorCarryNoEvidence() {
        val grid = Rect(0, 0, 291 * 3, 800)
        val cpY = 100
        fun detect(visible: Rect = grid, obscured: List<Rect> = emptyList(),
                   ink: (Float, Float) -> Int): Set<BoxSlotStatus> =
            BoxShadowBadge.detect(0, 291, cpY, visible, obscured) { x, y ->
                ink(x / 291f, (y - cpY) / 291f)
            }
        val marker: (Float, Float) -> Int = { x, y -> if (flame(x, y)) lavender else background }
        assertTrue(detect { _, _ -> background }.isEmpty())
        assertTrue(detect { x, y -> if (flame(x, y)) 0xff83b9eb.toInt() else background }.isEmpty())
        assertTrue(detect { x, y -> if (flame(x - .19f, y)) lavender else background }.isEmpty())
        assertTrue(detect { x, y ->
            if (x in .21f..35f && y in .43f..60f) lavender else background
        }.isEmpty())
        assertTrue(detect(visible = Rect(0, 0, 873, 260), ink = marker).isEmpty())
        assertTrue(detect(obscured = listOf(Rect(70, 220, 90, 270)), ink = marker).isEmpty())
    }
}
