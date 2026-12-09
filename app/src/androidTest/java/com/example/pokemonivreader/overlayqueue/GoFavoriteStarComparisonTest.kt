package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core

@RunWith(AndroidJUnit4::class)
class GoFavoriteStarComparisonTest {
    private enum class Expected { ON, OFF, NONE }
    private enum class SceneStyle { NORMAL, AURORA_SPARKLES, NIGHT_MOON, SEPIA, NO_STAR_CAMERA, GRAY_STAR, YELLOW_ORB, DOUBLE_STAR }

    private data class Fixture(
        val name: String,
        val width: Int = 460,
        val expected: Expected,
        val style: SceneStyle = SceneStyle.NORMAL,
        val starRadiusFrac: Double = .035,
        val cxFrac: Double = .902,
        val cyFrac: Double = .075,
        val strokeWidthPx: Float? = null,
        val outlineColor: Int = Color.rgb(245, 245, 245),
        val includeCameraBelow: Boolean = true,
        val useExpectedHint: Boolean = false,
    ) {
        val height = (width * 2.226).roundToInt()
        val cx = (width * cxFrac).toFloat()
        val cy = (height * cyFrac).toFloat()
        val expectedBox: GoWorkflowPolicy.Box
            get() {
                val r = (width * starRadiusFrac).roundToInt()
                return GoWorkflowPolicy.Box(cx.roundToInt() - r, cy.roundToInt() - r, cx.roundToInt() + r, cy.roundToInt() + r)
            }

        private fun starPath(cx: Float, cy: Float, outerR: Float, innerFrac: Float = .48f): Path {
            val path = Path()
            for (i in 0 until 10) {
                val angle = (i * PI / 5 - PI / 2).toFloat()
                val rad = if (i % 2 == 0) outerR else outerR * innerFrac
                val x = cx + cos(angle) * rad
                val y = cy + sin(angle) * rad
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            return path
        }

        fun render(): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            when (style) {
                SceneStyle.NIGHT_MOON -> {
                    canvas.drawColor(Color.rgb(26, 40, 88))
                    paint.color = Color.rgb(232, 200, 96)
                    canvas.drawCircle(width * .20f, height * .09f, width * .08f, paint)
                }
                SceneStyle.AURORA_SPARKLES -> {
                    canvas.drawColor(Color.rgb(122, 86, 178))
                    // Bright gradient aurora circles near the star without being sharp outlines.
                    paint.color = Color.rgb(218, 184, 242)
                    canvas.drawCircle(width * .84f, height * .09f, width * .09f, paint)
                    canvas.drawCircle(width * .95f, height * .05f, width * .07f, paint)
                }
                SceneStyle.SEPIA -> canvas.drawColor(Color.rgb(228, 188, 136))
                else -> canvas.drawColor(Color.rgb(66, 98, 148))
            }

            if (includeCameraBelow) {
                val camCx = cx
                val camCy = height * .135f
                val camW = width * .074f
                val camH = width * .056f
                paint.style = Paint.Style.STROKE
                paint.color = Color.rgb(238, 240, 245)
                paint.strokeWidth = maxOf(1.5f, width * .004f)
                canvas.drawRoundRect(camCx - camW / 2, camCy - camH / 2, camCx + camW / 2, camCy + camH / 2, 6f, 6f, paint)
                canvas.drawCircle(camCx, camCy + 1f, width * .014f, paint)
            }

            val outerR = (width * starRadiusFrac).toFloat()
            when (style) {
                SceneStyle.NO_STAR_CAMERA -> Unit
                SceneStyle.GRAY_STAR -> {
                    paint.style = Paint.Style.FILL
                    paint.color = Color.rgb(189, 189, 189)
                    canvas.drawPath(starPath(cx, cy, outerR), paint)
                }
                SceneStyle.YELLOW_ORB -> {
                    paint.style = Paint.Style.FILL
                    paint.color = Color.rgb(249, 211, 69)
                    canvas.drawCircle(cx, cy, outerR * .9f, paint)
                }
                SceneStyle.DOUBLE_STAR -> {
                    paint.style = Paint.Style.FILL
                    paint.color = Color.rgb(249, 211, 69)
                    canvas.drawPath(starPath(cx, cy, outerR), paint)
                    canvas.drawPath(starPath(cx - width * .09f, cy + height * .06f, outerR), paint)
                }
                else -> {
                    if (expected == Expected.ON) {
                        paint.style = Paint.Style.FILL
                        paint.color = Color.rgb(249, 211, 69)
                        canvas.drawPath(starPath(cx, cy, outerR), paint)
                    } else if (expected == Expected.OFF) {
                        paint.style = Paint.Style.STROKE
                        paint.color = outlineColor
                        paint.strokeWidth = strokeWidthPx ?: maxOf(1.5f, width * .0042f)
                        paint.strokeJoin = Paint.Join.MITER
                        canvas.drawPath(starPath(cx, cy, outerR), paint)
                    }
                }
            }
            return bitmap
        }
    }

    @Test fun compareLegacy320AndOpenCvPrioritizedOnIdenticalFrames() {
        assertTrue(OpenCVLoader.initLocal())
        val threads = Core.getNumThreads()
        Core.setNumThreads(1)
        val fixtures = listOf(
            Fixture("on_460_normal", width = 460, expected = Expected.ON),
            Fixture("on_1220_normal", width = 1220, expected = Expected.ON),
            Fixture("on_1220_aurora", width = 1220, expected = Expected.ON, style = SceneStyle.AURORA_SPARKLES),
            Fixture("on_460_sepia", width = 460, expected = Expected.ON, style = SceneStyle.SEPIA),
            Fixture("on_360_night_moon", width = 360, expected = Expected.ON, style = SceneStyle.NIGHT_MOON),
            Fixture("off_460_night", width = 460, expected = Expected.OFF, style = SceneStyle.NIGHT_MOON),
            Fixture("off_1220_night_thin", width = 1220, expected = Expected.OFF, style = SceneStyle.NIGHT_MOON, strokeWidthPx = 2.6f),
            Fixture("off_460_aurora_sparkles", width = 460, expected = Expected.OFF, style = SceneStyle.AURORA_SPARKLES,
                outlineColor = Color.rgb(248, 246, 252)),
            Fixture("off_1220_aurora_thin", width = 1220, expected = Expected.OFF, style = SceneStyle.AURORA_SPARKLES,
                strokeWidthPx = 3.0f, outlineColor = Color.rgb(242, 238, 248)),
            Fixture("off_460_dim_expected", width = 460, expected = Expected.OFF,
                outlineColor = Color.rgb(162, 160, 174), strokeWidthPx = 1.8f, useExpectedHint = true),
            Fixture("neg_camera_only", width = 460, expected = Expected.NONE, style = SceneStyle.NO_STAR_CAMERA),
            Fixture("neg_gray_star", width = 460, expected = Expected.NONE, style = SceneStyle.GRAY_STAR),
            Fixture("neg_yellow_orb", width = 460, expected = Expected.NONE, style = SceneStyle.YELLOW_ORB),
            Fixture("neg_double_star", width = 460, expected = Expected.NONE, style = SceneStyle.DOUBLE_STAR),
        )
        val bitmaps = fixtures.map(Fixture::render)

        fun runLegacy(fixture: Fixture, bitmap: Bitmap): Pair<Expected, GoWorkflowPolicy.Box?> {
            val smallWidth = GoButtonMatcher.WORK_WIDTH
            val smallRatio = smallWidth.toFloat() / bitmap.width
            val smallHeight = (bitmap.height * smallRatio).roundToInt()
            val small = Bitmap.createScaledBitmap(bitmap, smallWidth, smallHeight, true)
            val smallPixels = IntArray(smallWidth * smallHeight)
            try { small.getPixels(smallPixels, 0, smallWidth, 0, 0, smallWidth, smallHeight) } finally { if (small !== bitmap) small.recycle() }
            fun fromSmall(box: GoWorkflowPolicy.Box) = GoWorkflowPolicy.Box(
                (box.left / smallRatio).roundToInt(), (box.top / smallRatio).roundToInt(),
                (box.right / smallRatio).roundToInt(), (box.bottom / smallRatio).roundToInt(),
            )
            fun toSmall(box: GoWorkflowPolicy.Box) = GoWorkflowPolicy.Box(
                (box.left * smallRatio).roundToInt(), (box.top * smallRatio).roundToInt(),
                (box.right * smallRatio).roundToInt(), (box.bottom * smallRatio).roundToInt(),
            )
            val on = GoFavoriteStar.find(smallPixels, smallWidth, smallHeight)?.let(::fromSmall)
            if (on != null) return Expected.ON to on
            val off = GoFavoriteStar.findOutline(smallPixels, smallWidth, smallHeight)?.let(::fromSmall)
                ?: if (fixture.useExpectedHint) {
                    GoFavoriteStar.verifyOutlineAt(smallPixels, smallWidth, smallHeight, toSmall(fixture.expectedBox))
                        ?.let { fixture.expectedBox }
                } else null
            return if (off != null) Expected.OFF to off else Expected.NONE to null
        }

        fun runOpenCvPrioritized(fixture: Fixture, bitmap: Bitmap): Pair<Expected, GoWorkflowPolicy.Box?> {
            val hint = if (fixture.useExpectedHint) fixture.expectedBox else null
            val ocv = GoFavoriteStarShape.detect(bitmap, hint)
            if (ocv.state == GoFavoriteStarShape.State.ON) return Expected.ON to ocv.box
            if (ocv.state == GoFavoriteStarShape.State.OFF) return Expected.OFF to ocv.box
            if (ocv.reason == "ambiguous_on" || ocv.reason == "ambiguous_off") return Expected.NONE to null
            return runLegacy(fixture, bitmap)
        }

        fun benchmark(label: String, detect: (Fixture, Bitmap) -> Pair<Expected, GoWorkflowPolicy.Box?>): Pair<Int, Int> {
            val samples = mutableListOf<Long>()
            val errs = mutableListOf<Double>()
            var hits = 0
            var falseHits = 0
            repeat(4) { round ->
                for ((i, f) in fixtures.withIndex()) {
                    val before = System.nanoTime()
                    val (state, box) = detect(f, bitmaps[i])
                    val elapsed = System.nanoTime() - before
                    if (round != 0) {
                        samples += elapsed
                    } else {
                        val okLoc = box != null && abs(box.cx - f.cx) <= .015 * f.width && abs(box.cy - f.cy) <= .015 * f.width
                        if (f.expected != Expected.NONE) {
                            if (state == f.expected && okLoc) hits++
                            if (box != null) errs += hypot((box.cx - f.cx).toDouble(), (box.cy - f.cy).toDouble())
                        } else if (state != Expected.NONE) {
                            falseHits++
                        }
                        Log.i("FavoriteStarBenchmark", "$label ${f.name} expected=${f.expected} got=$state loc=$okLoc box=$box")
                    }
                }
            }
            val ordered = samples.sorted()
            val pos = fixtures.count { it.expected != Expected.NONE }
            val neg = fixtures.size - pos
            val meanErr = if (errs.isNotEmpty()) errs.average() else -1.0
            val maxErr = errs.maxOrNull() ?: -1.0
            Log.i("FavoriteStarBenchmark", "$label matched=$hits/$pos false=$falseHits/$neg " +
                "median_ms=${ordered[ordered.size / 2] / 1_000_000.0} " +
                "p95_ms=${ordered[(.95 * ordered.size).roundToInt() - 1] / 1_000_000.0} " +
                "max_ms=${ordered.last() / 1_000_000.0} mean_err_px=$meanErr max_err_px=$maxErr")
            return hits to falseHits
        }

        try {
            val legacy = benchmark("legacy_320", ::runLegacy)
            val ocvOnly = benchmark("opencv_only") { f, bmp ->
                val res = GoFavoriteStarShape.detect(bmp, if (f.useExpectedHint) f.expectedBox else null)
                when (res.state) {
                    GoFavoriteStarShape.State.ON -> Expected.ON to res.box
                    GoFavoriteStarShape.State.OFF -> Expected.OFF to res.box
                    null -> Expected.NONE to null
                }
            }
            val ocvFirst = benchmark("opencv_prioritized", ::runOpenCvPrioritized)
            assertEquals(0, ocvOnly.second)
            assertEquals(0, ocvFirst.second)
            assertTrue(ocvFirst.first >= legacy.first)
            assertTrue(ocvOnly.first >= 9)
            assertEquals(fixtures.count { it.expected != Expected.NONE }, ocvFirst.first)
        } finally {
            bitmaps.forEach(Bitmap::recycle)
            Core.setNumThreads(threads)
        }
    }
}
