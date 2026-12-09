package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core

@RunWith(AndroidJUnit4::class)
class GoDetailMenuShapeComparisonTest {
    private enum class Glyph { MENU_BARS, APPRAISAL_RIBBON_ONLY, CLOSE_X, HASH_TAG, PLUS, EMPTY_DISK, TWO_MENUS }

    private data class Fixture(
        val name: String,
        val width: Int = 460,
        val cxFrac: Double = .862,
        val cyFrac: Double = .941,
        val radiusFrac: Double = .080,
        val expected: Boolean = true,
        val glyph: Glyph = Glyph.MENU_BARS,
        val darkened: Boolean = false,
        val grayscale: Boolean = false,
        val includeAppraisalAbove: Boolean = true,
    ) {
        val height = (width * 2.226).roundToInt()
        val cx = (width * cxFrac).toFloat()
        val cy = (height * cyFrac).toFloat()

        private fun drawTealButton(canvas: Canvas, x: Float, y: Float, r: Float, drawGlyph: (Canvas, Paint) -> Unit) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val diskColor = when {
                grayscale -> Color.rgb(62, 62, 62)
                darkened -> Color.rgb(22, 58, 62)
                else -> Color.rgb(28, 122, 128)
            }
            val fgColor = when {
                grayscale -> Color.rgb(226, 226, 226)
                darkened -> Color.rgb(140, 178, 176)
                else -> Color.rgb(206, 248, 244)
            }
            paint.style = Paint.Style.FILL
            paint.color = diskColor
            canvas.drawCircle(x, y, r, paint)
            paint.style = Paint.Style.STROKE
            paint.color = fgColor
            paint.strokeWidth = maxOf(1.5f, r * .05f)
            canvas.drawCircle(x, y, r * .92f, paint)
            paint.color = fgColor
            paint.strokeCap = Paint.Cap.ROUND
            drawGlyph(canvas, paint)
        }

        private fun drawRibbon(canvas: Canvas, x: Float, y: Float, r: Float, paint: Paint) {
            paint.strokeWidth = maxOf(1.5f, r * .10f)
            canvas.drawCircle(x, y - r * .16f, r * .28f, paint)
            canvas.drawLine(x - r * .14f, y + r * .10f, x - r * .20f, y + r * .46f, paint)
            canvas.drawLine(x + r * .14f, y + r * .10f, x + r * .20f, y + r * .46f, paint)
        }

        private fun drawBars(canvas: Canvas, x: Float, y: Float, r: Float, paint: Paint) {
            paint.strokeWidth = maxOf(2f, r * .14f)
            val halfW = r * .44f
            val dy = r * .27f
            for (row in -1..1) {
                canvas.drawLine(x - halfW, y + row * dy, x + halfW, y + row * dy, paint)
            }
        }

        fun render(): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(when {
                grayscale -> Color.rgb(190, 190, 190)
                darkened -> Color.rgb(108, 114, 112)
                else -> Color.rgb(248, 250, 248)
            })
            val r = (width * radiusFrac).toFloat()

            // Optional appraisal ribbon circle directly above bottom-right menu (matches detail UI)
            if (includeAppraisalAbove) {
                drawTealButton(canvas, cx, height * .835f, r * .82f) { c, p ->
                    drawRibbon(c, cx, height * .835f, r * .82f, p)
                }
            }

            when (glyph) {
                Glyph.MENU_BARS -> drawTealButton(canvas, cx, cy, r) { c, p -> drawBars(c, cx, cy, r, p) }
                Glyph.APPRAISAL_RIBBON_ONLY -> drawTealButton(canvas, cx, cy, r) { c, p -> drawRibbon(c, cx, cy, r, p) }
                Glyph.CLOSE_X -> drawTealButton(canvas, cx, cy, r) { c, p ->
                    p.strokeWidth = maxOf(2f, r * .12f)
                    val a = r * .36f
                    c.drawLine(cx - a, cy - a, cx + a, cy + a, p)
                    c.drawLine(cx - a, cy + a, cx + a, cy - a, p)
                }
                Glyph.HASH_TAG -> drawTealButton(canvas, cx, cy, r) { c, p ->
                    p.strokeWidth = maxOf(2f, r * .11f)
                    val a = r * .36f
                    c.drawLine(cx - a, cy - r * .14f, cx + a, cy - r * .14f, p)
                    c.drawLine(cx - a, cy + r * .14f, cx + a, cy + r * .14f, p)
                    c.drawLine(cx - r * .14f, cy - a, cx - r * .14f, cy + a, p)
                    c.drawLine(cx + r * .14f, cy - a, cx + r * .14f, cy + a, p)
                }
                Glyph.PLUS -> drawTealButton(canvas, cx, cy, r) { c, p ->
                    p.strokeWidth = maxOf(2f, r * .14f)
                    val a = r * .38f
                    c.drawLine(cx - a, cy, cx + a, cy, p)
                    c.drawLine(cx, cy - a, cx, cy + a, p)
                }
                Glyph.EMPTY_DISK -> drawTealButton(canvas, cx, cy, r) { _, _ -> Unit }
                Glyph.TWO_MENUS -> {
                    drawTealButton(canvas, cx, cy, r) { c, p -> drawBars(c, cx, cy, r, p) }
                    val cx2 = width * .78f
                    val cy2 = height * .89f
                    drawTealButton(canvas, cx2, cy2, r * .85f) { c, p -> drawBars(c, cx2, cy2, r * .85f, p) }
                }
            }
            return bitmap
        }
    }

    @Test fun compareLegacyPublicAndOpenCvPrioritizedOnIdenticalFrames() {
        assertTrue(OpenCVLoader.initLocal())
        val threads = Core.getNumThreads()
        Core.setNumThreads(1)
        val fixtures = listOf(
            Fixture("menu_460_teal", width = 460),
            Fixture("menu_1220_teal", width = 1220),
            Fixture("menu_360_small", width = 360),
            Fixture("menu_1220_darkened", width = 1220, darkened = true),
            Fixture("menu_720_grayscale", width = 720, grayscale = true),
            Fixture("menu_460_moved", width = 460, cxFrac = .83, cyFrac = .91),
            Fixture("neg_appraisal_ribbon", width = 460, expected = false, glyph = Glyph.APPRAISAL_RIBBON_ONLY),
            Fixture("neg_close_x", width = 460, expected = false, glyph = Glyph.CLOSE_X),
            Fixture("neg_hash_tag", width = 460, expected = false, glyph = Glyph.HASH_TAG),
            Fixture("neg_plus", width = 460, expected = false, glyph = Glyph.PLUS),
            Fixture("neg_empty_disk", width = 460, expected = false, glyph = Glyph.EMPTY_DISK),
            Fixture("neg_competing", width = 1220, expected = false, glyph = Glyph.TWO_MENUS),
        )
        val bitmaps = fixtures.map(Fixture::render)

        val base = bitmaps[0]
        val baseGray = GoButtonTemplateStore.gray(base)
        val ratio = baseGray.width.toFloat() / base.width
        val tw = (fixtures[0].width * fixtures[0].radiusFrac * 2 * ratio).roundToInt().coerceIn(12, 48)
        val tx = (fixtures[0].cx * ratio - tw / 2f).roundToInt().coerceIn(0, baseGray.width - tw)
        val ty = (fixtures[0].cy * ratio - tw / 2f).roundToInt().coerceIn(0, baseGray.height - tw)
        val tPixels = FloatArray(tw * tw) { i -> baseGray.pixels[(ty + i / tw) * baseGray.width + tx + i % tw] }
        val learnedTemplate = GoButtonMatcher.Template(GoButtonMatcher.Gray(tw, tw, tPixels), fixtures[0].cyFrac.toFloat())

        fun runLegacy(bmp: Bitmap, templates: List<GoButtonMatcher.Template>): GoButtonMatcher.Box? {
            if (templates.isEmpty()) return null
            val gray = GoButtonTemplateStore.gray(bmp)
            val region = GoButtonMatcher.Box((gray.width * .7f).toInt(),
                (gray.height * .85f).toInt(), gray.width, gray.height)
            val m = (GoButtonMatcher.detect(gray, templates, region = region)
                ?: GoButtonMatcher.detect(gray, templates, contrastInvariant = true, region = region))?.box ?: return null
            val r = bmp.width.toFloat() / gray.width
            return GoButtonMatcher.Box((m.left * r).roundToInt(), (m.top * r).roundToInt(),
                (m.right * r).roundToInt(), (m.bottom * r).roundToInt())
        }

        fun runOpenCvPrioritized(bmp: Bitmap, templates: List<GoButtonMatcher.Template>): GoButtonMatcher.Box? {
            val s = GoDetailMenuShape.find(bmp)
            if (s.box != null) return s.box
            if (s.reason in setOf("ambiguous", "no_menu_bars")) return null
            return runLegacy(bmp, templates)
        }

        fun benchmark(label: String, detect: (Bitmap) -> Pair<GoButtonMatcher.Box?, String>): Pair<Int, Int> {
            val samples = mutableListOf<Long>()
            val errs = mutableListOf<Double>()
            var hits = 0
            var falseHits = 0
            repeat(4) { round ->
                for ((i, f) in fixtures.withIndex()) {
                    val before = System.nanoTime()
                    val (box, info) = detect(bitmaps[i])
                    val elapsed = System.nanoTime() - before
                    if (round != 0) {
                        samples += elapsed
                    } else {
                        val loc = box != null && abs(box.cx - f.cx) <= .020 * f.width && abs(box.cy - f.cy) <= .020 * f.width
                        if (f.expected && loc) hits++
                        if (!f.expected && box != null) falseHits++
                        if (f.expected && box != null) errs += hypot((box.cx - f.cx).toDouble(), (box.cy - f.cy).toDouble())
                        Log.i("DetailMenuBenchmark", "$label ${f.name} expected=${f.expected} loc=$loc box=$box $info")
                    }
                }
            }
            val ordered = samples.sorted()
            val pos = fixtures.count { it.expected }
            val neg = fixtures.size - pos
            val meanErr = if (errs.isNotEmpty()) errs.average() else -1.0
            val maxErr = errs.maxOrNull() ?: -1.0
            Log.i("DetailMenuBenchmark", "$label matched=$hits/$pos false=$falseHits/$neg " +
                "median_ms=${ordered[ordered.size / 2] / 1_000_000.0} " +
                "p95_ms=${ordered[(.95 * ordered.size).roundToInt() - 1] / 1_000_000.0} " +
                "max_ms=${ordered.last() / 1_000_000.0} mean_err_px=$meanErr max_err_px=$maxErr")
            return hits to falseHits
        }

        try {
            val legacyPublic = benchmark("legacy_public_unlearned") { bmp -> runLegacy(bmp, emptyList()) to "legacy" }
            val legacyLearned = benchmark("legacy_with_template") { bmp -> runLegacy(bmp, listOf(learnedTemplate)) to "learned" }
            val ocvOnly = benchmark("opencv_only") { bmp ->
                val r = GoDetailMenuShape.find(bmp)
                r.box to "reason=${r.reason} score=${r.score}"
            }
            val ocvPrioritized = benchmark("opencv_prioritized") { bmp ->
                runOpenCvPrioritized(bmp, listOf(learnedTemplate)) to "prio"
            }
            assertEquals(0 to 0, legacyPublic)
            assertEquals(0, ocvOnly.second)
            assertEquals(0, ocvPrioritized.second)
            assertEquals(fixtures.count { it.expected }, ocvOnly.first)
            assertEquals(fixtures.count { it.expected }, ocvPrioritized.first)
            assertTrue(ocvPrioritized.first >= legacyLearned.first)
        } finally {
            bitmaps.forEach(Bitmap::recycle)
            Core.setNumThreads(threads)
        }
    }
}
