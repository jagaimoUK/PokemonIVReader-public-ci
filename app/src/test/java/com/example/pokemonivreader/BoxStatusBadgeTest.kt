package com.example.pokemonivreader

import android.graphics.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxStatusBadgeTest {
    private fun legacyDetect(
        left: Int, right: Int, cpY: Int, grid: Rect, obscured: List<Rect>,
        pixel: (Int, Int) -> Int,
    ) = BoxStatusBadge.detectLegacy(left, right, cpY, grid, obscured, pixel).evidence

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

    private val cyan = 0xff8cdbf0.toInt()
    private val white = 0xfffefefe.toInt()

    private fun purifiedRay(dx: Float, dy: Float, diagonals: Boolean = true): Boolean =
        (0 until 8).any { ray ->
            val axis = ray % 2 == 0
            if (!axis && !diagonals) return@any false
            val angle = ray * PI / 4
            val along = dx * cos(angle) + dy * sin(angle)
            val across = abs(dy * cos(angle) - dx * sin(angle))
            along in .013..(if (axis) .092 else .067) &&
                across < if (axis) .011 else .009
        }

    private fun purifiedMarker(x: Float, y: Float): Int {
        val dx = x - .28f
        val dy = y - .52f
        return when {
            hypot(dx, dy) < .013f -> white
            purifiedRay(dx, dy) -> cyan
            else -> background
        }
    }

    @Test fun reportsWhyExistingMarkerDetectionDidNotProduceEvidence() {
        val grid = Rect(0, 0, 873, 800)
        val marker: (Int, Int) -> Int = { x, y ->
            if (flame(x / 291f, (y - 100) / 291f)) lavender else background
        }
        fun inspect(visible: Rect = grid, overlay: List<Rect> = emptyList(),
                    ink: (Int, Int) -> Int = marker) =
            BoxStatusBadge.detectLegacy(0, 291, 100, visible, overlay, ink)
        val hit = inspect()
        assertEquals(setOf(BoxSlotStatus.SHADOW), hit.evidence)
        assertEquals(BoxStatusBadge.Reason.DETECTED, hit.reason)
        assertEquals(BoxStatusBadge.Reason.CLIPPED, inspect(Rect(0, 0, 873, 260)).reason)
        assertEquals(BoxStatusBadge.Reason.OBSCURED, inspect(overlay = listOf(Rect(70, 220, 90, 270))).reason)
        assertEquals(BoxStatusBadge.Reason.NO_COLOR, inspect(ink = { _, _ -> background }).reason)
        val rejected = inspect(ink = { _, _ -> lavender })
        assertEquals(BoxStatusBadge.Reason.SHAPE_REJECTED, rejected.reason)
        assertTrue(rejected.evidence.isEmpty())
    }

    @Test fun detectsPositiveMarkerInAllColumnsAtDifferentScales() {
        for (width in listOf(160, 291, 360)) {
            for (column in 0..2) {
                val left = column * width
                val cpY = 100 + column * 230
                val result = legacyDetect(left, left + width, cpY,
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
            legacyDetect(0, 291, cpY, visible, obscured) { x, y ->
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
    @Test fun detectsPurifiedBadgeAtSeveralScalesAndInEachColumn() {
        for (width in listOf(140, 220, 291, 360)) {
            for (column in 0..2) {
                val left = column * width
                val cpY = 250
                val result = legacyDetect(left, left + width, cpY,
                    Rect(0, 0, width * 3, 950), emptyList()) { x, y ->
                    purifiedMarker((x - left).toFloat() / width, (y - cpY).toFloat() / width)
                }
                assertEquals("width=$width column=$column", setOf(BoxSlotStatus.PURIFIED), result)
            }
        }
    }

    @Test fun rejectsShinyStarsSnowGlobeBlueGlowAndObscuredPurifiedBadge() {
        val grid = Rect(0, 0, 873, 800)
        val cpY = 100
        fun detect(
            visible: Rect = grid,
            overlays: List<Rect> = emptyList(),
            ink: (Float, Float) -> Int,
        ) = legacyDetect(0, 291, cpY, visible, overlays) { x, y ->
            ink(x / 291f, (y - cpY) / 291f)
        }
        // The shiny indicator is above the state-badge area.
        assertTrue(detect { x, y ->
            if (listOf(.23f to .13f, .28f to .18f, .33f to .12f).any { (cx, cy) ->
                    abs(x - cx) + abs(y - cy) < .025f
                }) 0xff2168ab.toInt() else background
        }.isEmpty())
        // A cyan snowflake on the opposite side cannot attach to the slot's state.
        assertTrue(detect { x, y -> purifiedMarker(x - .43f, y) }.isEmpty())
        // Even in the state-badge area an outlined globe and a diffuse glow lack the rays.
        assertTrue(detect { x, y ->
            val radius = hypot(x - .28f, y - .52f)
            if (radius in .072f..092f) cyan else background
        }.isEmpty())
        assertTrue(detect { x, y ->
            if (hypot(x - .28f, y - .52f) < .092f) cyan else background
        }.isEmpty())
        assertTrue(detect { x, y ->
            if (purifiedRay(x - .28f, y - .52f, diagonals = false)) cyan else background
        }.isEmpty())
        assertTrue(detect { x, y ->
            if (hypot(x - .28f, y - .52f) < .013f) 0xff495870.toInt()
            else purifiedMarker(x, y)
        }.isEmpty())
        assertTrue(detect(visible = Rect(0, 0, 873, 260), ink = ::purifiedMarker).isEmpty())
        assertTrue(detect(overlays = listOf(Rect(70, 220, 90, 270)), ink = ::purifiedMarker).isEmpty())
    }

    @Test fun mixedEvidenceIsUnknownAndDoesNotLeakToAnotherSlotWithTheSameCp() {
        val width = 291
        val cpY = 100
        val grid = Rect(0, 0, width * 3, 800)
        val rows = listOf(
            BoxGridCpReader.BoxRow(listOf(500, 500, 500), cpY),
            BoxGridCpReader.BoxRow(listOf(600, 700), 400),
        )
        val observations = BoxSlotStatus.observe(rows) { slot ->
            val left = slot.column * width
            val rowY = rows[slot.row].centerY
            val overlay = Rect(width + 90, 525, width + 150, 550)
            legacyDetect(left, left + width, rowY, grid, listOf(overlay)) { x, y ->
                val nx = (x - left).toFloat() / width
                val ny = (y - rowY).toFloat() / width
                when (slot) {
                    BoxGridCpReader.Slot(0, 0), BoxGridCpReader.Slot(1, 1) -> purifiedMarker(nx, ny)
                    BoxGridCpReader.Slot(0, 1) -> if (flame(nx, ny)) lavender else background
                    BoxGridCpReader.Slot(1, 0) -> background
                    else -> {
                        val star = purifiedMarker(nx - .05f, ny)
                        if (star != background) star else if (flame(nx, ny)) lavender else background
                    }
                }
            }
        }
        assertEquals(BoxSlotStatus.PURIFIED, observations.getValue(BoxGridCpReader.Slot(0, 0)).hint)
        assertEquals(BoxSlotStatus.SHADOW, observations.getValue(BoxGridCpReader.Slot(0, 1)).hint)
        val mixed = observations.getValue(BoxGridCpReader.Slot(0, 2))
        assertEquals(setOf(BoxSlotStatus.SHADOW, BoxSlotStatus.PURIFIED), mixed.evidence)
        assertEquals(BoxSlotStatus.UNKNOWN, mixed.hint)
        assertNull(observations.getValue(BoxGridCpReader.Slot(1, 0)).badge())
        assertNull(observations.getValue(BoxGridCpReader.Slot(1, 1)).badge())
    }

}
