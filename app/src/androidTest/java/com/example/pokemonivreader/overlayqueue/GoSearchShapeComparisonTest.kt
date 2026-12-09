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
class GoSearchShapeComparisonTest {
    private enum class Style {
        COLLAPSED,
        OPEN_NO_TEXT,
        DIMMED_OPEN,
        OPEN_WITH_QUERY_ZERO_MONS,
        COLLAPSED_WITH_QUERY_TIGHT,
        NEG_BACK_ARROW_ONLY,
        NEG_RING_NO_HANDLE,
        NEG_COMPETING,
    }

    private data class Fixture(
        val name: String,
        val width: Int = 460,
        val cxFrac: Double = .432,
        val cyFrac: Double = .146,
        val sizeFrac: Double = .046,
        val expected: Boolean = true,
        val style: Style = Style.COLLAPSED,
    ) {
        val height = (width * 2.226).roundToInt()
        val cx = (width * cxFrac).toFloat()
        val cy = (height * cyFrac).toFloat()
        val hasOcrSearchWord: Boolean get() = style == Style.COLLAPSED

        private fun drawMagnifier(canvas: Canvas, x: Float, y: Float, size: Float, ink: Int) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
                strokeCap = Paint.Cap.ROUND
            }
            val headR = size * .29f
            val hcx = x - size * .12f
            val hcy = y - size * .12f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(1.5f, size * .16f)
            canvas.drawCircle(hcx, hcy, headR, paint)
            val startX = hcx + headR * .707f
            val startY = hcy + headR * .707f
            val endX = x + size * .46f
            val endY = y + size * .46f
            canvas.drawLine(startX, startY, endX, endY, paint)
        }

        fun render(): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val dim = style == Style.DIMMED_OPEN
            canvas.drawColor(if (dim) Color.rgb(112, 118, 112) else Color.rgb(248, 250, 246))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val ink = if (dim) Color.rgb(24, 34, 36) else Color.rgb(54, 85, 88)

            // Box top tabs (distractors inside top ROI)
            paint.style = Paint.Style.FILL
            paint.color = if (dim) Color.rgb(58, 66, 66) else Color.rgb(118, 134, 134)
            paint.textSize = width * .034f
            canvas.drawText("TAGS   POKÉMON   EGGS", width * .14f, height * .078f, paint)
            canvas.drawText("5296 / 5300", width * .39f, height * .096f, paint)

            // Search bar pill background
            paint.color = if (dim) Color.rgb(92, 98, 92) else Color.rgb(236, 239, 231)
            val pillLeft = when (style) {
                Style.COLLAPSED, Style.COLLAPSED_WITH_QUERY_TIGHT -> width * .045f
                else -> width * .15f
            }
            canvas.drawRoundRect(pillLeft, cy - width * .045f, width * .955f, cy + width * .045f, width * .045f, width * .045f, paint)

            val size = (width * sizeFrac).toFloat()
            if (style in setOf(Style.OPEN_NO_TEXT, Style.DIMMED_OPEN, Style.OPEN_WITH_QUERY_ZERO_MONS, Style.NEG_BACK_ARROW_ONLY)) {
                // Left '<' back arrow
                paint.style = Paint.Style.STROKE
                paint.color = ink
                paint.strokeWidth = maxOf(1.5f, size * .14f)
                paint.strokeCap = Paint.Cap.ROUND
                val ax = width * .095f
                val d = size * .30f
                canvas.drawLine(ax + d * .6f, cy - d, ax - d * .6f, cy, paint)
                canvas.drawLine(ax - d * .6f, cy, ax + d * .6f, cy + d, paint)
            }

            when (style) {
                Style.COLLAPSED -> {
                    drawMagnifier(canvas, cx, cy, size, ink)
                    paint.style = Paint.Style.FILL
                    paint.color = ink
                    paint.textSize = width * .042f
                    canvas.drawText("Search", cx + width * .04f, cy + width * .014f, paint)
                }
                Style.OPEN_NO_TEXT, Style.DIMMED_OPEN -> drawMagnifier(canvas, cx, cy, size, ink)
                Style.OPEN_WITH_QUERY_ZERO_MONS, Style.COLLAPSED_WITH_QUERY_TIGHT -> {
                    drawMagnifier(canvas, cx, cy, size, ink)
                    paint.style = Paint.Style.FILL
                    paint.color = ink
                    paint.textSize = width * .038f
                    canvas.drawText("!prev&!#send&age0", cx + size * .85f, cy + width * .014f, paint)
                    // Clear '×' button at right of search pill
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = maxOf(1.5f, size * .12f)
                    val clx = width * .89f
                    val cr = size * .28f
                    canvas.drawLine(clx - cr, cy - cr, clx + cr, cy + cr, paint)
                    canvas.drawLine(clx - cr, cy + cr, clx + cr, cy - cr, paint)
                    // Empty-box banner message around y=.27H (must not confuse ROI)
                    paint.style = Paint.Style.FILL
                    paint.textSize = width * .036f
                    canvas.drawText("No Pokémon (0)", width * .32f, height * .27f, paint)
                }
                Style.NEG_BACK_ARROW_ONLY -> Unit
                Style.NEG_RING_NO_HANDLE -> {
                    paint.style = Paint.Style.STROKE
                    paint.color = ink
                    paint.strokeWidth = maxOf(1.5f, size * .16f)
                    canvas.drawCircle(cx, cy, size * .32f, paint)
                }
                Style.NEG_COMPETING -> {
                    drawMagnifier(canvas, cx, cy, size, ink)
                    drawMagnifier(canvas, width * .76f, cy, size, ink)
                }
            }
            return bitmap
        }
    }

    @Test fun compareLegacyAndOpenCvPrioritizedOnIdenticalFrames() {
        assertTrue(OpenCVLoader.initLocal())
        val threads = Core.getNumThreads()
        Core.setNumThreads(1)
        val fixtures = listOf(
            Fixture("search_460_collapsed", width = 460, cxFrac = .432, cyFrac = .146, style = Style.COLLAPSED),
            Fixture("search_1220_collapsed", width = 1220, cxFrac = .432, cyFrac = .146, style = Style.COLLAPSED),
            Fixture("search_460_open_no_text", width = 460, cxFrac = .205, cyFrac = .146, style = Style.OPEN_NO_TEXT),
            Fixture("search_1220_open_no_text", width = 1220, cxFrac = .205, cyFrac = .146, style = Style.OPEN_NO_TEXT),
            Fixture("search_460_dimmed_open", width = 460, cxFrac = .205, cyFrac = .146, style = Style.DIMMED_OPEN),
            Fixture("search_1220_open_with_query_0_mons", width = 1220, cxFrac = .205, cyFrac = .146, style = Style.OPEN_WITH_QUERY_ZERO_MONS),
            Fixture("search_1220_collapsed_with_query_tight", width = 1220, cxFrac = .105, cyFrac = .146, style = Style.COLLAPSED_WITH_QUERY_TIGHT),
            Fixture("neg_back_arrow_only", width = 460, expected = false, style = Style.NEG_BACK_ARROW_ONLY),
            Fixture("neg_ring_no_handle", width = 460, expected = false, style = Style.NEG_RING_NO_HANDLE),
            Fixture("neg_competing", width = 1220, expected = false, style = Style.NEG_COMPETING),
        )
        val bitmaps = fixtures.map(Fixture::render)

        // Learned template from collapsed 460px icon only (cannot see open-bar text or changed scale/context if template misses)
        val base = bitmaps[0]
        val baseGray = GoButtonTemplateStore.gray(base)
        val ratio = baseGray.width.toFloat() / base.width
        val tw = (fixtures[0].width * fixtures[0].sizeFrac * 1.25f * ratio).roundToInt().coerceIn(12, 36)
        val tx = (fixtures[0].cx * ratio - tw / 2f).roundToInt().coerceIn(0, baseGray.width - tw)
        val ty = (fixtures[0].cy * ratio - tw / 2f).roundToInt().coerceIn(0, baseGray.height - tw)
        val tPixels = FloatArray(tw * tw) { i -> baseGray.pixels[(ty + i / tw) * baseGray.width + tx + i % tw] }
        val learnedTemplate = GoButtonMatcher.Template(GoButtonMatcher.Gray(tw, tw, tPixels), fixtures[0].cyFrac.toFloat())

        fun ocrWordBox(f: Fixture): GoButtonMatcher.Box? = if (f.hasOcrSearchWord) GoButtonMatcher.Box(
            (f.cx + f.width * .04f).roundToInt(),
            (f.cy - f.width * .018f).roundToInt(),
            (f.cx + f.width * .18f).roundToInt(),
            (f.cy + f.width * .018f).roundToInt(),
        ) else null

        fun runLegacy(f: Fixture, bmp: Bitmap, templates: List<GoButtonMatcher.Template>): GoButtonMatcher.Box? {
            if (templates.isNotEmpty()) {
                val gray = GoButtonTemplateStore.gray(bmp)
                val r = gray.width.toFloat() / bmp.width
                val reg = GoButtonMatcher.Box(0, 0, gray.width, (gray.height * .32f).toInt())
                val m = GoButtonMatcher.detect(gray, templates, region = reg, minScore = .88f)
                    ?: GoButtonMatcher.detect(gray, templates, dense = true, minScore = .82f)
                    ?: GoButtonMatcher.detect(gray, templates, contrastInvariant = true, dense = true, minScore = .82f)
                if (m != null) {
                    return GoButtonMatcher.Box((m.box.left / r).toInt(), (m.box.top / r).toInt(),
                        (m.box.right / r).toInt(), (m.box.bottom / r).toInt())
                }
            }
            return ocrWordBox(f)
        }

        fun runOpenCvPrioritized(f: Fixture, bmp: Bitmap, templates: List<GoButtonMatcher.Template>): GoButtonMatcher.Box? {
            val ocv = GoSearchShape.detect(bmp)
            if (ocv.box != null) return ocv.box
            if (ocv.reason == "competing_candidate") return null
            if (templates.isNotEmpty()) {
                val gray = GoButtonTemplateStore.gray(bmp)
                val r = gray.width.toFloat() / bmp.width
                val reg = GoButtonMatcher.Box(0, 0, gray.width, (gray.height * .32f).toInt())
                val ocvMissing = ocv.reason in setOf("opencv_unavailable", "opencv_error")
                val m = GoButtonMatcher.detect(gray, templates, region = reg, minScore = .88f)
                    ?: GoButtonMatcher.detect(gray, templates, dense = true, minScore = if (ocvMissing) .82f else .86f)
                    ?: if (ocvMissing) {
                        GoButtonMatcher.detect(gray, templates, contrastInvariant = true, dense = true, minScore = .82f)
                    } else null
                if (m != null) {
                    return GoButtonMatcher.Box((m.box.left / r).toInt(), (m.box.top / r).toInt(),
                        (m.box.right / r).toInt(), (m.box.bottom / r).toInt())
                }
            }
            return ocrWordBox(f)
        }

        fun benchmark(label: String, detect: (Fixture, Bitmap) -> GoButtonMatcher.Box?): Pair<Int, Int> {
            val samples = mutableListOf<Long>()
            val errs = mutableListOf<Double>()
            var hits = 0
            var falseHits = 0
            repeat(4) { round ->
                for ((i, f) in fixtures.withIndex()) {
                    val before = System.nanoTime()
                    val box = detect(f, bitmaps[i])
                    val elapsed = System.nanoTime() - before
                    if (round != 0) {
                        samples += elapsed
                    } else {
                        val loc = box != null && abs(box.cx - f.cx) <= .020 * f.width && abs(box.cy - f.cy) <= .020 * f.width
                        if (f.expected && loc) hits++
                        if (!f.expected && box != null) falseHits++
                        if (f.expected && box != null) errs += hypot((box.cx - f.cx).toDouble(), (box.cy - f.cy).toDouble())
                        Log.i("SearchBenchmark", "$label ${f.name} expected=${f.expected} loc=$loc box=$box")
                    }
                }
            }
            val ordered = samples.sorted()
            val pos = fixtures.count { it.expected }
            val neg = fixtures.size - pos
            val meanErr = if (errs.isNotEmpty()) errs.average() else -1.0
            val maxErr = errs.maxOrNull() ?: -1.0
            Log.i("SearchBenchmark", "$label matched=$hits/$pos false=$falseHits/$neg " +
                "median_ms=${ordered[ordered.size / 2] / 1_000_000.0} " +
                "p95_ms=${ordered[(.95 * ordered.size).roundToInt() - 1] / 1_000_000.0} " +
                "max_ms=${ordered.last() / 1_000_000.0} mean_err_px=$meanErr max_err_px=$maxErr")
            return hits to falseHits
        }

        try {
            val legacyOcrOnly = benchmark("legacy_no_templates_ocr_only") { f, b -> runLegacy(f, b, emptyList()) }
            val legacyLearned = benchmark("legacy_with_template") { f, b -> runLegacy(f, b, listOf(learnedTemplate)) }
            val ocvNoTemplates = benchmark("opencv_no_templates") { f, b -> runOpenCvPrioritized(f, b, emptyList()) }
            val ocvWithFallback = benchmark("opencv_prioritized") { f, b -> runOpenCvPrioritized(f, b, listOf(learnedTemplate)) }
            assertEquals(0, ocvNoTemplates.second)
            assertEquals(0, ocvWithFallback.second)
            assertTrue(ocvNoTemplates.first > legacyOcrOnly.first)
            assertEquals(fixtures.count { it.expected }, ocvWithFallback.first)
            assertTrue(ocvWithFallback.first >= legacyLearned.first)
        } finally {
            bitmaps.forEach(Bitmap::recycle)
            Core.setNumThreads(threads)
        }
    }
}
