package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * OpenCV original-resolution detector for the bottom-right detail menu button (≡)
 * inside [.70W..1.0W, .82H..1.0H], independent of bundled private PNG assets.
 */
internal object GoDetailMenuShape {
    private const val SAMPLE_SIDE = 24
    private const val SAMPLE_AREA = SAMPLE_SIDE * SAMPLE_SIDE
    private const val DICE_THRESHOLD = .56
    private const val RING_ANGLES = 40

    data class Result(val box: GoButtonMatcher.Box?, val score: Double?, val reason: String)

    private data class Circle(val cx: Double, val cy: Double, val radius: Double) {
        fun distance(other: Circle) = hypot(cx - other.cx, cy - other.cy)
    }

    private data class BarTemplate(
        val expected: BooleanArray,
        val expectedCount: Int,
        val barRows: IntArray,
        val gapRows: IntArray,
    )

    private val ready by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }

    private val templates: List<BarTemplate> = buildList {
        for (halfWidth in listOf(.28, .36)) {
            for (gap in listOf(.18, .22, .27)) {
                for (barHalf in listOf(.055, .085)) {
                    val expected = BooleanArray(SAMPLE_AREA) { i ->
                        val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
                        val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
                        if (abs(nx - .5) > halfWidth) false
                        else abs(ny - (.5 - gap)) <= barHalf ||
                            abs(ny - .5) <= barHalf ||
                            abs(ny - (.5 + gap)) <= barHalf
                    }
                    val barRows = IntArray(3)
                    for (rIdx in 0..2) {
                        val centerY = .5 + (rIdx - 1) * gap
                        barRows[rIdx] = (centerY * SAMPLE_SIDE).toInt().coerceIn(0, SAMPLE_SIDE - 1)
                    }
                    val gapY1 = ((.5 - gap * .5) * SAMPLE_SIDE).toInt().coerceIn(0, SAMPLE_SIDE - 1)
                    val gapY2 = ((.5 + gap * .5) * SAMPLE_SIDE).toInt().coerceIn(0, SAMPLE_SIDE - 1)
                    add(BarTemplate(expected, expected.count { it }, barRows, intArrayOf(gapY1, gapY2)))
                }
            }
        }
    }

    fun find(bitmap: Bitmap): Result {
        if (!ready) return Result(null, null, "opencv_unavailable")
        return runCatching { recognize(bitmap) }.getOrElse { Result(null, null, "opencv_error") }
    }

    private fun recognize(bitmap: Bitmap): Result = Mats().use { mats ->
        val width = bitmap.width
        val height = bitmap.height
        if (width < 120 || height < 240) return@use Result(null, null, "unsupported_frame")

        val left = (.70 * width).roundToInt().coerceIn(0, width - 1)
        val top = (.82 * height).roundToInt().coerceIn(0, height - 1)
        val rw = width - left
        val rh = height - top
        if (rw < 16 || rh < 16) return@use Result(null, null, "unsupported_roi")

        val source = IntArray(rw * rh)
        bitmap.getPixels(source, 0, rw, left, top, rw, rh)
        val grayBytes = ByteArray(source.size)
        val tealBytes = ByteArray(source.size)
        for (i in source.indices) {
            val px = source[i]
            val r = px ushr 16 and 255
            val g = px ushr 8 and 255
            val b = px and 255
            grayBytes[i] = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt().coerceIn(0, 255).toByte()
            if (g - r >= 15 && g - b >= 8) tealBytes[i] = 255.toByte()
        }

        val grayMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, grayBytes) }
        val smooth = mats.create()
        val blurHough = if (width >= 640) 5.0 else 3.0
        Imgproc.GaussianBlur(grayMat, smooth, Size(blurHough, blurHough), 1.0)

        val topHatSource = if (width >= 420) {
            mats.create().also { Imgproc.GaussianBlur(grayMat, it, Size(3.0, 3.0), 0.6) }
        } else {
            grayMat
        }
        val k = maxOf(5, (.018 * width).roundToInt() or 1).toDouble()
        val kernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(k, k)))
        val topHat = mats.create()
        Imgproc.morphologyEx(topHatSource, topHat, Imgproc.MORPH_TOPHAT, kernel)

        val bright = mats.create()
        val teal = mats.create()
        val tealMask = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, tealBytes) }
        Core.inRange(topHat, Scalar(15.0), Scalar(255.0), bright)
        Core.inRange(topHat, Scalar(11.0), Scalar(255.0), teal)
        Core.bitwise_and(teal, tealMask, teal)
        Core.bitwise_or(bright, teal, bright)

        val circleOut = mats.create()
        Imgproc.HoughCircles(
            smooth, circleOut, Imgproc.HOUGH_GRADIENT, 1.2, .055 * width, 65.0,
            maxOf(10, (24.0 * width / 1220).roundToInt()).toDouble(),
            maxOf(8, (.048 * width).roundToInt()), maxOf(14, (.098 * width).roundToInt()),
        )

        fun inMenuBand(cxRoi: Double, cyRoi: Double): Boolean =
            cxRoi + left in (.74 * width)..(.96 * width) &&
                cyRoi + top in (.865 * height)..(.985 * height)

        val rawCircles = FloatArray(circleOut.total().toInt() * 3).also {
            if (it.isNotEmpty()) circleOut.get(0, 0, it)
        }
        val candidates = mutableListOf<Circle>()
        for (i in rawCircles.indices step 3) {
            val c = Circle(rawCircles[i].toDouble(), rawCircles[i + 1].toDouble(), rawCircles[i + 2].toDouble())
            if (inMenuBand(c.cx, c.cy) && candidates.none { it.distance(c) < .012 * width }) {
                candidates += c
            }
        }

        // Contour fallback center proposal if circle rim was dimmed/partially occluded, verified by bar + Canny ring.
        if (candidates.isEmpty()) {
            val edgeMat = mats.create()
            Imgproc.Canny(smooth, edgeMat, 30.0, 65.0)
            val edgeBytes = ByteArray(source.size).also { edgeMat.get(0, 0, it) }

            val mergeW = maxOf(5, (.032 * width).roundToInt() or 1).toDouble()
            val mergeH = maxOf(5, (.042 * width).roundToInt() or 1).toDouble()
            val mergeKernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(mergeW, mergeH)))
            val barCluster = mats.create()
            Imgproc.morphologyEx(bright, barCluster, Imgproc.MORPH_CLOSE, mergeKernel)

            val contours = ArrayList<MatOfPoint>()
            val hierarchy = mats.create()
            Imgproc.findContours(barCluster, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            for (c in contours) {
                val r = Imgproc.boundingRect(c)
                c.release()
                if (r.width !in maxOf(8, (.030 * width).roundToInt())..(.14 * width).roundToInt()) continue
                val cx = r.x + r.width / 2.0
                val cy = r.y + r.height / 2.0
                if (!inMenuBand(cx, cy)) continue
                val radius = ringRadius(edgeBytes, rw, rh, cx, cy, width) ?: continue
                if (candidates.none { hypot(it.cx - cx, it.cy - cy) < .012 * width }) {
                    candidates += Circle(cx, cy, radius)
                }
            }
            hierarchy.release()
            contours.clear()
        }

        if (candidates.isEmpty()) return@use Result(null, null, "no_circle")

        val pattern = ByteArray(source.size).also { bright.get(0, 0, it) }
        val scored = mutableListOf<Pair<Circle, Double>>()
        for (circle in candidates) {
            val half = maxOf(10, (circle.radius * .60).roundToInt())
            val px0 = (circle.cx - half).roundToInt()
            val py0 = (circle.cy - half).roundToInt()
            val side = 2 * half
            if (px0 < 0 || py0 < 0 || px0 + side > rw || py0 + side > rh) continue
            val grid = sampleGrid(rw, px0, py0, side, side, pattern)
            val score = scoreHamburger(grid) ?: continue
            if (score >= DICE_THRESHOLD) scored += circle to score
        }

        if (scored.isEmpty()) return@use Result(null, null, "no_menu_bars")
        val ranked = scored.sortedByDescending { it.second }
        val best = ranked.first()
        val competitor = ranked.asSequence().drop(1).firstOrNull { (c, _) ->
            c.distance(best.first) > best.first.radius * 1.1
        }
        if (competitor != null && best.second - competitor.second < .12) {
            return@use Result(null, best.second, "ambiguous")
        }

        val c = best.first
        val bx = c.cx + left
        val by = c.cy + top
        val box = GoButtonMatcher.Box(
            (bx - c.radius).roundToInt().coerceAtLeast(0),
            (by - c.radius).roundToInt().coerceAtLeast(0),
            (bx + c.radius).roundToInt().coerceAtMost(width),
            (by + c.radius).roundToInt().coerceAtMost(height),
        )
        Result(box, best.second, "matched")
    }

    private fun ringRadius(
        edges: ByteArray,
        roiW: Int,
        roiH: Int,
        cx: Double,
        cy: Double,
        width: Int,
    ): Double? {
        val tolerance = maxOf(1.5, .004 * width)
        var bestHits = 0
        var bestRadius: Double? = null
        var r = .052 * width
        while (r <= .094 * width) {
            var hits = 0
            for (a in 0 until RING_ANGLES) {
                val rad = a * 2 * PI / RING_ANGLES
                val ca = cos(rad)
                val sa = sin(rad)
                for (o in -1..1) {
                    val px = (cx + (r + o * tolerance) * ca).roundToInt()
                    val py = (cy + (r + o * tolerance) * sa).roundToInt()
                    if (px in 0 until roiW && py in 0 until roiH && edges[py * roiW + px] != 0.toByte()) {
                        hits++
                        break
                    }
                }
            }
            if (hits > bestHits) {
                bestHits = hits
                bestRadius = r
            }
            r += maxOf(1.0, tolerance)
        }
        return bestRadius.takeIf { bestHits >= RING_ANGLES * .48 }
    }

    private fun sampleGrid(
        stride: Int,
        rx: Int,
        ry: Int,
        w: Int,
        h: Int,
        pattern: ByteArray,
    ): BooleanArray {
        val grid = BooleanArray(SAMPLE_AREA)
        for (by in 0 until SAMPLE_SIDE) {
            val y = (((by + .5) * h) / SAMPLE_SIDE).toInt().coerceIn(0, h - 1)
            val rowBase = (ry + y) * stride + rx
            for (bx in 0 until SAMPLE_SIDE) {
                val x = (((bx + .5) * w) / SAMPLE_SIDE).toInt().coerceIn(0, w - 1)
                grid[by * SAMPLE_SIDE + bx] = pattern[rowBase + x] != 0.toByte()
            }
        }
        return grid
    }

    private fun scoreHamburger(actual: BooleanArray): Double? {
        val total = actual.count { it }
        if (total == 0) return null
        val xStart = (SAMPLE_SIDE * .25).roundToInt()
        val xEnd = (SAMPLE_SIDE * .75).roundToInt()
        val span = (xEnd - xStart).coerceAtLeast(1)

        var bestDice = 0.0
        for (tpl in templates) {
            // Require all 3 horizontal bar rows to have strong presence AND both inter-bar gaps to be hollow.
            var barsOk = true
            for (row in tpl.barRows) {
                var hits = 0
                for (y in maxOf(0, row - 1)..minOf(SAMPLE_SIDE - 1, row + 1)) {
                    for (x in xStart until xEnd) if (actual[y * SAMPLE_SIDE + x]) { hits++; break }
                }
                var widthHits = 0
                for (x in xStart until xEnd) {
                    val anyInBand = (maxOf(0, row - 1)..minOf(SAMPLE_SIDE - 1, row + 1))
                        .any { y -> actual[y * SAMPLE_SIDE + x] }
                    if (anyInBand) widthHits++
                }
                if (widthHits < span * .44) {
                    barsOk = false
                    break
                }
            }
            if (!barsOk) continue

            var gapsClear = true
            for (gRow in tpl.gapRows) {
                var gapHits = 0
                for (x in xStart until xEnd) if (actual[gRow * SAMPLE_SIDE + x]) gapHits++
                if (gapHits > span * .34) {
                    gapsClear = false
                    break
                }
            }
            if (!gapsClear) continue

            var overlap = 0
            for (i in 0 until SAMPLE_AREA) if (actual[i] && tpl.expected[i]) overlap++
            val dice = 2.0 * overlap / (total + tpl.expectedCount)
            if (dice > bestDice) bestDice = dice
        }
        return bestDice.takeIf { it > 0.0 }
    }

    private class Mats : AutoCloseable {
        private val owned = mutableListOf<Mat>()
        fun create(): Mat = own(Mat())
        fun create(rows: Int, cols: Int, type: Int): Mat = own(Mat(rows, cols, type))
        fun own(mat: Mat): Mat = mat.also(owned::add)
        override fun close() = owned.asReversed().forEach(Mat::release)
    }
}
