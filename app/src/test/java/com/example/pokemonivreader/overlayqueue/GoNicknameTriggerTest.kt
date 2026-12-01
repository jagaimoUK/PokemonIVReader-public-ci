package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.*
import org.junit.Test

class GoNicknameTriggerTest {
    private val template = SyntheticGoButtonFixtures.template(24, 24, .39f, 8)
    private val row = GoButtonMatcher.Box(105, 225, 185, 245)

    private fun frame(vararg centers: Pair<Int, Int>, scale: Float = 1f, dim: Boolean = false): GoButtonMatcher.Gray {
        val width = 320
        val height = 600
        val pixels = FloatArray(width * height) { if (dim) 35f else 110f }
        val size = (template.image.width * scale).toInt()
        val pencil = GoButtonMatcher.resize(template.image, size, size)
        for ((x, y) in centers) for (dy in 0 until size) for (dx in 0 until size) {
            val v = pencil.pixels[dy * size + dx]
            pixels[(y + dy) * width + x + dx] = if (dim) v * .58f - 28f else v
        }
        return GoButtonMatcher.Gray(width, height, pixels)
    }

    private fun detect(image: GoButtonMatcher.Gray, hint: GoButtonMatcher.Box? = null) =
        GoButtonMatcher.detectPencil(image, listOf(template), hint) { false }

    @Test fun manualSearchUsesLearnedBandWithoutNameRow() {
        assertEquals(203, detect(frame(191 to 223))?.box?.cx?.toInt())
    }

    @Test fun autoSearchUsesTheNameRowAndCanRecoverFromAMovedPencil() {
        assertEquals(232, detect(frame(220 to 221), row)?.box?.cx?.toInt())
        assertEquals(140, detect(frame(128 to 262), row)?.box?.cx?.toInt())
        val displacedRow = row.copy(top = 344, bottom = 364)
        assertEquals(232, detect(frame(220 to 344), displacedRow)?.box?.cx?.toInt())
    }

    @Test fun contrastAndScaleFallbackStillRejectsASeparateCompetitorOutsideTheHint() {
        val match = detect(frame(215 to 221, scale = 1.35f, dim = true), row)
        assertNotNull(match)
        assertEquals(231, match!!.box.cx.toInt())
        assertNull(detect(frame(215 to 220, 46 to 243, dim = true), row))
        assertNull(detect(frame(), row))
    }

    @Test fun diagnosticsDistinguishMissingTemplatesFromCompetingPencils() {
        val missing = GoButtonMatcher.PencilDiagnostics()
        assertNull(GoButtonMatcher.detectPencil(frame(), emptyList(), null, missing) { false })
        assertEquals("no_templates", missing.reason)
        assertEquals(0, missing.templateCount ?: -1)

        val competing = GoButtonMatcher.PencilDiagnostics()
        val image = frame(215 to 220, 46 to 243, dim = true)
        assertNull(GoButtonMatcher.detectPencil(image, listOf(template), row, competing) { false })
        assertEquals("competing_candidate", competing.reason)
        assertEquals(1, competing.validTemplateCount ?: -1)
        assertTrue(competing.candidateCount >= 2)
        assertNotNull(competing.bestScore)
        assertNotNull(competing.nextScore)
        assertTrue(competing.evidence().contains("contrastBounds=0,"))
    }

    @Test fun frameAgeUsesTheCapturedFrameAndRespectsTheInputDeadlineAndCancellation() {
        assertNull(GoNicknameTrigger.invalid(5_000, 4_900, 8_000, true))
        assertEquals(GoNicknameTrigger.Status.FRAME_EXPIRED,
            GoNicknameTrigger.invalid(8_900, 4_900, 10_000, true))
        assertEquals(GoNicknameTrigger.Status.INPUT_DEADLINE,
            GoNicknameTrigger.invalid(8_000, 7_999, 8_000, true))
        assertEquals(GoNicknameTrigger.Status.SCREEN_CHANGED,
            GoNicknameTrigger.invalid(5_000, 4_900, 8_000, false))
        var checks = 0
        assertNull(GoButtonMatcher.detectPencil(frame(215 to 220), listOf(template), row) { ++checks > 8 })
    }

    @Test fun hintScalesOriginalPixelsOnlyForAFreshMatchingFrameGeometry() {
        val source = GoNicknameTrigger.Frame(8, GoWorkflowPolicy.Box(10, 20, 650, 1220), 640, 1200, 100)
        val hint = GoNicknameTrigger.Hint(source, GoButtonMatcher.Box(210, 450, 370, 490))
        assertEquals(row, hint.forFrame(source.copy(capturedAt = 750)))
        assertNull(hint.forFrame(source.copy(windowId = 9)))
        assertNull(hint.forFrame(source.copy(width = 320)))
        assertNull(hint.forFrame(source.copy(bounds = source.bounds.copy(left = 0))))
        assertNull(hint.forFrame(source.copy(capturedAt = 4_100)))
    }
}
