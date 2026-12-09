package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * OpenCV original-resolution detector for the box search magnifying glass icon (🔍),
 * covering both collapsed "🔍 Search" pills and opened empty search bars without text.
 */
internal object GoSearchShape {
    private const val SAMPLE_SIDE = 24
    private const val SAMPLE_AREA = SAMPLE_SIDE * SAMPLE_SIDE
    private const val DICE_THRESHOLD = .61
    private const val STRONG_COMPETITOR_MIN = .68

    data class Result(
        val box: GoButtonMatcher.Box?,
        val score: Double?,
        val reason: String,
    )

    private val ready by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }

    private val templates: List<Pair<BooleanArray, Int>> = buildList {
        for (ringThick in listOf(.08, .12)) {
            for (handleHalf in listOf(.07, .11)) {
                val mask = BooleanArray(SAMPLE_AREA) { i ->
                    val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    val dist = hypot(nx - .38, ny - .38)
                    val onRing = abs(dist - .29) <= ringThick
                    val u = (nx - .58 + ny - .58) / 1.41421356
                    val v = abs((nx - .58) - (ny - .58)) / 1.41421356
                    val onHandle = nx >= .56 && ny >= .56 && u <= .52 && v <= handleHalf
                    onRing || onHandle
                }
                add(mask to mask.count { it })
            }
        }
    }

    private val ringCells = (0 until SAMPLE_AREA).filter { i ->
        val dist = hypot((i % SAMPLE_SIDE + .5) / SAMPLE_SIDE - .38, (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE - .38)
        dist in .20.. .39
    }.toIntArray()

    private val coreCells = (0 until SAMPLE_AREA).filter { i ->
        val dist = hypot((i % SAMPLE_SIDE + .5) / SAMPLE_SIDE - .38, (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE - .38)
        dist <= .13
    }.toIntArray()

    private val handleCells = (0 until SAMPLE_AREA).filter { i ->
        val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
        val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
        nx in .60.. .94 && ny in .60.. .94 && abs(nx - ny) <= .16
    }.toIntArray()

    fun detect(bitmap: Bitmap): Result {
        if (!ready) return Result(null, null, "opencv_unavailable")
        return runCatching { recognize(bitmap) }.getOrElse { Result(null, null, "opencv_error") }
    }

    private fun recognize(bitmap: Bitmap): Result = Mats().use { mats ->
        val width = bitmap.width
        val height = bitmap.height
        if (width < 120 || height < 240) return@use Result(null, null, "unsupported_frame")

        val left = (.05 * width).roundToInt().coerceIn(0, width - 1)
        val top = (.075 * height).roundToInt().coerceIn(0, height - 1)
        val right = (.95 * width).roundToInt().coerceIn(left + 1, width)
        val bottom = (.235 * height).roundToInt().coerceIn(top + 1, height)
        val rw = right - left
        val rh = bottom - top
        if (rw < 16 || rh < 16) return@use Result(null, null, "unsupported_roi")

        val source = IntArray(rw * rh)
        bitmap.getPixels(source, 0, rw, left, top, rw, rh)

        val grayBytes = ByteArray(source.size)
        val neutralBytes = ByteArray(source.size)
        for (i in source.indices) {
            val px = source[i]
            val r = px ushr 16 and 255
            val g = px ushr 8 and 255
            val b = px and 255
            grayBytes[i] = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt().coerceIn(0, 255).toByte()
            if (maxOf(r, g, b) - minOf(r, g, b) <= 72) neutralBytes[i] = 255.toByte()
        }

        val grayMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, grayBytes) }
        val smooth = mats.create()
        Imgproc.GaussianBlur(grayMat, smooth, Size(3.0, 3.0), 0.7)

        val blackHatSize = maxOf(5, (.024 * width).roundToInt() or 1).toDouble()
        val kernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(blackHatSize, blackHatSize)))
        val blackHat = mats.create()
        Imgproc.morphologyEx(smooth, blackHat, Imgproc.MORPH_BLACKHAT, kernel)

        val neutralMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, neutralBytes) }
        val darkMask = mats.create()
        Core.inRange(blackHat, Scalar(18.0), Scalar(255.0), darkMask)
        Core.bitwise_and(darkMask, neutralMat, darkMask)

        val rawBytes = ByteArray(source.size).also { darkMask.get(0, 0, it) }
        val minSide = maxOf(10, (.028 * width).roundToInt())
        val maxSide = maxOf(minSide + 8, (.095 * width).roundToInt())

        fun scanContours(sourceMask: Mat): List<Pair<GoButtonMatcher.Box, Double>> {
            val found = mutableListOf<Pair<GoButtonMatcher.Box, Double>>()
            val contours = ArrayList<MatOfPoint>()
            val hierarchy = mats.create()
            val work = sourceMask.clone()
            try {
                Imgproc.findContours(work, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                for (c in contours) {
                    val rect = Imgproc.boundingRect(c)
                    c.release()
                    val w = rect.width
                    val h = rect.height
                    if (w !in minSide..maxSide || h !in minSide..maxSide) continue
                    if (w.toFloat() / h !in .74f..1.35f) continue
                    val actual = sampleGrid(rw, rect.x, rect.y, w, h, rawBytes)
                    val score = scoreMagnifier(actual) ?: continue
                    if (score >= DICE_THRESHOLD) {
                        found += GoButtonMatcher.Box(left + rect.x, top + rect.y, left + rect.x + w, top + rect.y + h) to score
                    }
                }
            } finally {
                work.release()
                hierarchy.release()
                contours.clear()
            }
            return found
        }

        // First scan crisp darkMask without closing adjacent query characters into the magnifier.
        var matches = scanContours(darkMask)
        if (matches.isEmpty()) {
            val bridgeKernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))
            val closed = mats.create()
            Imgproc.morphologyEx(darkMask, closed, Imgproc.MORPH_CLOSE, bridgeKernel)
            matches = scanContours(closed)
        }

        if (matches.isEmpty()) return@use Result(null, null, "no_search")
        val sorted = matches.sortedByDescending { it.second }
        val best = sorted.first()
        val competitor = sorted.asSequence().drop(1).firstOrNull { (b, _) ->
            abs(b.cx - best.first.cx) > (best.first.right - best.first.left) ||
                abs(b.cy - best.first.cy) > (best.first.bottom - best.first.top)
        }
        if (competitor != null && competitor.second >= STRONG_COMPETITOR_MIN &&
            best.second - competitor.second < .06
        ) {
            return@use Result(null, best.second, "competing_candidate")
        }
        Result(best.first, best.second, "matched_opencv")
    }

    private fun sampleGrid(
        stride: Int,
        rx: Int,
        ry: Int,
        w: Int,
        h: Int,
        rawBytes: ByteArray,
    ): BooleanArray {
        val grid = BooleanArray(SAMPLE_AREA)
        for (by in 0 until SAMPLE_SIDE) {
            val y0 = (by * h) / SAMPLE_SIDE
            val y1 = maxOf(y0 + 1, ((by + 1) * h) / SAMPLE_SIDE)
            for (bx in 0 until SAMPLE_SIDE) {
                val x0 = (bx * w) / SAMPLE_SIDE
                val x1 = maxOf(x0 + 1, ((bx + 1) * w) / SAMPLE_SIDE)
                var hit = false
                var y = y0
                while (y < y1 && !hit) {
                    val rowBase = (ry + y) * stride + rx
                    var x = x0
                    while (x < x1) {
                        if (rawBytes[rowBase + x] != 0.toByte()) {
                            hit = true
                            break
                        }
                        x++
                    }
                    y++
                }
                grid[by * SAMPLE_SIDE + bx] = hit
            }
        }
        return grid
    }

    private fun scoreMagnifier(actual: BooleanArray): Double? {
        val total = actual.count { it }
        if (total == 0) return null
        val coreHit = coreCells.count { actual[it] }
        if (coreCells.isEmpty() || coreHit > coreCells.size * .16) return null
        val ringHit = ringCells.count { actual[it] }
        if (ringCells.isEmpty() || ringHit < ringCells.size * .50) return null
        val handleHit = handleCells.count { actual[it] }
        if (handleCells.isEmpty() || handleHit < handleCells.size * .44) return null

        var offCorner = 0
        for (by in 0 until SAMPLE_SIDE) for (bx in 0 until SAMPLE_SIDE) {
            if (!actual[by * SAMPLE_SIDE + bx]) continue
            val nx = (bx + .5) / SAMPLE_SIDE
            val ny = (by + .5) / SAMPLE_SIDE
            if ((nx < .20 && ny > .80) || (nx > .80 && ny < .20)) offCorner++
        }
        if (offCorner > total * .08) return null

        var bestDice = 0.0
        for ((expected, expectedCount) in templates) {
            var overlap = 0
            for (i in 0 until SAMPLE_AREA) if (actual[i] && expected[i]) overlap++
            val dice = 2.0 * overlap / (total + expectedCount)
            if (dice > bestDice) bestDice = dice
        }
        return bestDice
    }

    private class Mats : AutoCloseable {
        private val owned = mutableListOf<Mat>()
        fun create(): Mat = own(Mat())
        fun create(rows: Int, cols: Int, type: Int): Mat = own(Mat(rows, cols, type))
        fun own(mat: Mat): Mat = mat.also(owned::add)
        override fun close() = owned.asReversed().forEach(Mat::release)
    }
}
