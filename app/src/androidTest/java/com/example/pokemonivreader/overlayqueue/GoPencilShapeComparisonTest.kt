package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
class GoPencilShapeComparisonTest {
    private enum class Variant { STANDARD, UNLEARNED, DIMMED, NO_HINT, SPLIT_ERASER, COMPETING, NO_PENCIL_GENDER_ONLY, WRONG_X_ICON }

    private data class Fixture(
        val name: String,
        val width: Int = 460,
        val cxFrac: Double = .658,
        val cyFrac: Double = .414,
        val pencilFrac: Double = .044,
        val expected: Boolean = true,
        val variant: Variant = Variant.STANDARD,
        val nameRightFrac: Double = .60,
    ) {
        val height = (width * 2.226).roundToInt()
        val cx = (width * cxFrac).toFloat()
        val cy = (height * cyFrac).toFloat()
        val nameHint: GoButtonMatcher.Box?
            get() = if (variant == Variant.NO_HINT) null else GoButtonMatcher.Box(
                (width * .35).roundToInt(),
                (cy - width * .028).roundToInt(),
                (width * nameRightFrac).roundToInt(),
                (cy + width * .028).roundToInt(),
            )

        private fun drawPencil(canvas: Canvas, x: Float, y: Float, size: Float, grayTone: Int, splitEraser: Boolean) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(grayTone, grayTone, grayTone)
                style = Paint.Style.FILL
            }
            val half = size * .48f
            val thick = size * .14f
            // Draw -45 degree shaft + tapered tip at bottom-left
            val dx = 0.7071f
            val dy = -0.7071f
            val px = -dy
            val py = dx
            val capX = x + dx * (if (splitEraser) half * .58f else half)
            val capY = y + dy * (if (splitEraser) half * .58f else half)
            val neckX = x - dx * (half * .42f)
            val neckY = y - dy * (half * .42f)
            val tipX = x - dx * half
            val tipY = y - dy * half
            val shaft = Path().apply {
                moveTo(capX + px * thick, capY + py * thick)
                lineTo(capX - px * thick, capY - py * thick)
                lineTo(neckX - px * thick, neckY - py * thick)
                lineTo(tipX, tipY)
                lineTo(neckX + px * thick, neckY + py * thick)
                close()
            }
            canvas.drawPath(shaft, paint)
            if (splitEraser) {
                val eStartX = x + dx * (half * .72f)
                val eStartY = y + dy * (half * .72f)
                val eEndX = x + dx * half
                val eEndY = y + dy * half
                val eraser = Path().apply {
                    moveTo(eEndX + px * thick, eEndY + py * thick)
                    lineTo(eEndX - px * thick, eEndY - py * thick)
                    lineTo(eStartX - px * thick, eStartY - py * thick)
                    lineTo(eStartX + px * thick, eStartY + py * thick)
                    close()
                }
                canvas.drawPath(eraser, paint)
            }
        }

        fun render(): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val dim = variant == Variant.DIMMED
            val bg = if (dim) Color.rgb(112, 112, 112) else Color.rgb(252, 252, 252)
            canvas.drawColor(bg)
            val ink = if (dim) 78 else 192
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            // Green HP bar below name row (non-neutral distractor)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(88, 224, 148)
            canvas.drawRoundRect(width * .25f, cy + width * .07f, width * .75f, cy + width * .085f, 4f, 4f, paint)

            // Faux name text left of pencil
            paint.color = if (dim) Color.rgb(42, 48, 48) else Color.rgb(74, 92, 92)
            paint.textSize = width * .058f
            canvas.drawText("Name", width * .36f, cy + width * .018f, paint)

            // Gender symbol (♂ hollow circle + arrow) at right edge (should NEVER trigger pencil)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(1.5f, width * .005f)
            paint.color = Color.rgb(ink, ink, ink)
            val gx = width * .87f
            val gy = cy + width * .01f
            val gr = width * .016f
            canvas.drawCircle(gx, gy, gr, paint)
            canvas.drawLine(gx + gr * .7f, gy - gr * .7f, gx + gr * 1.9f, gy - gr * 1.9f, paint)

            val size = (width * pencilFrac).toFloat()
            when (variant) {
                Variant.NO_PENCIL_GENDER_ONLY -> Unit
                Variant.WRONG_X_ICON -> {
                    paint.color = Color.rgb(160, 160, 160)
                    paint.strokeWidth = size * .22f
                    val h = size * .36f
                    canvas.drawLine(cx - h, cy - h, cx + h, cy + h, paint)
                    canvas.drawLine(cx - h, cy + h, cx + h, cy - h, paint)
                }
                Variant.COMPETING -> {
                    drawPencil(canvas, cx, cy, size, ink, false)
                    drawPencil(canvas, width * .26f, cy + width * .04f, size, ink, false)
                }
                else -> drawPencil(canvas, cx, cy, size, ink, variant == Variant.SPLIT_ERASER)
            }
            return bitmap
        }
    }

    @Test fun compareLegacyAndOpenCvPrioritizedOnIdenticalFrames() {
        assertTrue(OpenCVLoader.initLocal())
        val threads = Core.getNumThreads()
        Core.setNumThreads(1)
        val fixtures = listOf(
            Fixture("pencil_460_standard", width = 460),
            Fixture("pencil_1220_standard", width = 1220),
            Fixture("pencil_1220_split_eraser", width = 1220, variant = Variant.SPLIT_ERASER),
            Fixture("pencil_460_dimmed", width = 460, variant = Variant.DIMMED),
            Fixture("pencil_460_no_hint", width = 460, variant = Variant.NO_HINT),
            Fixture("pencil_360_unlearned", width = 360, variant = Variant.UNLEARNED),
            Fixture("pencil_1220_long_name", width = 1220, cxFrac = .76, nameRightFrac = .70),
            Fixture("neg_gender_only", width = 460, expected = false, variant = Variant.NO_PENCIL_GENDER_ONLY),
            Fixture("neg_wrong_x", width = 460, expected = false, variant = Variant.WRONG_X_ICON),
            Fixture("neg_competing", width = 1220, expected = false, variant = Variant.COMPETING),
        )
        val bitmaps = fixtures.map(Fixture::render)

        // Build 1 learned 320px template from standard 460px fixture (simulating user-trained exemplar)
        val baseBitmap = bitmaps[0]
        val baseGray = GoButtonTemplateStore.gray(baseBitmap)
        val r = baseGray.width.toFloat() / baseBitmap.width
        val tw = (fixtures[0].width * fixtures[0].pencilFrac * 1.15f * r).roundToInt().coerceIn(12, 40)
        val tx = (fixtures[0].cx * r - tw / 2f).roundToInt().coerceIn(0, baseGray.width - tw)
        val ty = (fixtures[0].cy * r - tw / 2f).roundToInt().coerceIn(0, baseGray.height - tw)
        val tPixels = FloatArray(tw * tw) { i -> baseGray.pixels[(ty + i / tw) * baseGray.width + tx + i % tw] }
        val learnedTemplate = GoButtonMatcher.Template(GoButtonMatcher.Gray(tw, tw, tPixels), fixtures[0].cyFrac.toFloat())

        fun hint320(f: Fixture, bmp: Bitmap, grayW: Int, grayH: Int): GoButtonMatcher.Box? {
            val n = f.nameHint ?: return null
            val sx = grayW.toFloat() / bmp.width
            val sy = grayH.toFloat() / bmp.height
            return GoButtonMatcher.Box((n.left * sx).roundToInt(), (n.top * sy).roundToInt(),
                (n.right * sx).roundToInt(), (n.bottom * sy).roundToInt())
        }

        fun runLegacy(f: Fixture, bmp: Bitmap, templates: List<GoButtonMatcher.Template>): GoButtonMatcher.Box? {
            if (templates.isEmpty()) return null
            val gray = GoButtonTemplateStore.gray(bmp)
            val m = GoButtonMatcher.detectPencil(gray, templates, hint320(f, bmp, gray.width, gray.height)) { false }?.box ?: return null
            val sx = bmp.width.toFloat() / gray.width
            val sy = bmp.height.toFloat() / gray.height
            return GoButtonMatcher.Box((m.left * sx).roundToInt(), (m.top * sy).roundToInt(),
                (m.right * sx).roundToInt(), (m.bottom * sy).roundToInt())
        }

        fun runOpenCvFirst(f: Fixture, bmp: Bitmap, templates: List<GoButtonMatcher.Template>): GoButtonMatcher.Box? {
            val ocv = GoPencilShape.detect(bmp, f.nameHint) { false }
            if (ocv.box != null) return ocv.box
            if (ocv.reason == "scan_interrupted" || ocv.reason == "competing_candidate") return null
            return runLegacy(f, bmp, templates)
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
                        val loc = box != null && abs(box.cx - f.cx) <= .016 * f.width && abs(box.cy - f.cy) <= .016 * f.width
                        if (f.expected && loc) hits++
                        if (!f.expected && box != null) falseHits++
                        if (f.expected && box != null) errs += hypot((box.cx - f.cx).toDouble(), (box.cy - f.cy).toDouble())
                        Log.i("PencilBenchmark", "$label ${f.name} expected=${f.expected} loc=$loc box=$box")
                    }
                }
            }
            val ordered = samples.sorted()
            val pos = fixtures.count { it.expected }
            val neg = fixtures.size - pos
            val meanErr = if (errs.isNotEmpty()) errs.average() else -1.0
            val maxErr = errs.maxOrNull() ?: -1.0
            Log.i("PencilBenchmark", "$label matched=$hits/$pos false=$falseHits/$neg " +
                "median_ms=${ordered[ordered.size / 2] / 1_000_000.0} " +
                "p95_ms=${ordered[(.95 * ordered.size).roundToInt() - 1] / 1_000_000.0} " +
                "max_ms=${ordered.last() / 1_000_000.0} mean_err_px=$meanErr max_err_px=$maxErr")
            return hits to falseHits
        }

        try {
            val legacyUnlearned = benchmark("legacy_no_templates") { f, b -> runLegacy(f, b, emptyList()) }
            val legacyLearned = benchmark("legacy_with_template") { f, b ->
                runLegacy(f, b, if (f.variant == Variant.UNLEARNED) emptyList() else listOf(learnedTemplate))
            }
            val ocvUnlearned = benchmark("opencv_no_templates") { f, b -> runOpenCvFirst(f, b, emptyList()) }
            val ocvWithFallback = benchmark("opencv_prioritized") { f, b ->
                runOpenCvFirst(f, b, if (f.variant == Variant.UNLEARNED) emptyList() else listOf(learnedTemplate))
            }
            assertEquals(0 to 0, legacyUnlearned)
            assertEquals(0, ocvUnlearned.second)
            assertEquals(0, ocvWithFallback.second)
            assertTrue(ocvWithFallback.first > legacyLearned.first)
            assertEquals(fixtures.count { it.expected }, ocvWithFallback.first)
        } finally {
            bitmaps.forEach(Bitmap::recycle)
            Core.setNumThreads(threads)
        }
    }
}
