package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import kotlin.math.abs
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
 * OpenCV original-resolution detector for the nickname edit pencil icon (✎)
 * immediately right of the species/nickname row on Pokémon detail screens.
 */
internal object GoPencilShape {
    private const val SAMPLE_SIDE = 24
    private const val SAMPLE_AREA = SAMPLE_SIDE * SAMPLE_SIDE
    private const val DICE_THRESHOLD = .62

    data class Result(
        val box: GoButtonMatcher.Box?,
        val score: Double?,
        val candidateCount: Int,
        val bestScore: Double?,
        val nextScore: Double?,
        val reason: String,
    )

    private data class Candidate(val box: GoButtonMatcher.Box, val score: Double, val inHint: Boolean)

    private val ready by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }

    private val templates: List<Pair<BooleanArray, Int>> = buildList {
        for (halfWidth in listOf(.11, .15, .19)) {
            for (endReach in listOf(.34, .42)) {
                val mask = BooleanArray(SAMPLE_AREA) { i ->
                    val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    // Main axis along anti-diagonal u = (nx - .5) - (ny - .5) (tip at bottom-left, cap at top-right)
                    val dx = nx - .5
                    val dy = ny - .5
                    val u = (dx - dy) / 1.41421356
                    val v = (dx + dy) / 1.41421356
                    if (abs(u) > endReach) false
                    else if (u < -.18) abs(v) <= halfWidth * ((u + endReach) / (endReach - .18)).coerceIn(.15, 1.0)
                    else abs(v) <= halfWidth
                }
                add(mask to mask.count { it })
            }
        }
    }

    fun detect(
        bitmap: Bitmap,
        nameHintNative: GoButtonMatcher.Box? = null,
        expired: () -> Boolean = { false },
    ): Result {
        if (!ready) return Result(null, null, 0, null, null, "opencv_unavailable")
        if (expired()) return Result(null, null, 0, null, null, "scan_interrupted")
        return runCatching { recognize(bitmap, nameHintNative, expired) }
            .getOrElse { Result(null, null, 0, null, null, "opencv_error") }
    }

    private fun recognize(
        bitmap: Bitmap,
        nameHintNative: GoButtonMatcher.Box?,
        expired: () -> Boolean,
    ): Result = Mats().use { mats ->
        val width = bitmap.width
        val height = bitmap.height
        if (width < 120 || height < 240) {
            return@use Result(null, null, 0, null, null, "unsupported_frame")
        }
        val left = (.20 * width).roundToInt().coerceIn(0, width - 1)
        val right = (.90 * width).roundToInt().coerceIn(left + 1, width)
        val top = if (nameHintNative != null) {
            minOf((.25 * height).roundToInt(), (nameHintNative.cy - .18f * width).roundToInt())
                .coerceIn(0, height - 1)
        } else (.26 * height).roundToInt().coerceIn(0, height - 1)
        val bottom = if (nameHintNative != null) {
            maxOf((.56 * height).roundToInt(), (nameHintNative.cy + .20f * width).roundToInt())
                .coerceIn(top + 1, height)
        } else (.56 * height).roundToInt().coerceIn(top + 1, height)

        val rw = right - left
        val rh = bottom - top
        if (rw < 16 || rh < 16) return@use Result(null, null, 0, null, null, "unsupported_roi")

        val source = IntArray(rw * rh)
        bitmap.getPixels(source, 0, rw, left, top, rw, rh)
        if (expired()) return@use Result(null, null, 0, null, null, "scan_interrupted")

        val grayBytes = ByteArray(source.size)
        val neutralBytes = ByteArray(source.size)
        for (i in source.indices) {
            val px = source[i]
            val r = px ushr 16 and 255
            val g = px ushr 8 and 255
            val b = px and 255
            grayBytes[i] = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt().coerceIn(0, 255).toByte()
            if (maxOf(r, g, b) - minOf(r, g, b) <= 36) neutralBytes[i] = 255.toByte()
        }

        val grayMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, grayBytes) }
        val smooth = mats.create()
        val blur = if (width >= 900) 5.0 else 3.0
        Imgproc.GaussianBlur(grayMat, smooth, Size(blur, blur), 0.7)

        val blackHatSize = maxOf(5, (.026 * width).roundToInt() or 1).toDouble()
        val blackHatKernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(blackHatSize, blackHatSize)))
        val blackHat = mats.create()
        Imgproc.morphologyEx(smooth, blackHat, Imgproc.MORPH_BLACKHAT, blackHatKernel)

        val neutralMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, neutralBytes) }
        val darkMask = mats.create()
        Core.inRange(blackHat, Scalar(16.0), Scalar(255.0), darkMask)
        Core.bitwise_and(darkMask, neutralMat, darkMask)

        // Bridge narrow eraser-gap slits inside high-resolution pencil icons.
        val bridgeSize = maxOf(3, (.008 * width).roundToInt() or 1).toDouble()
        val bridgeKernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(bridgeSize, bridgeSize)))
        val closed = mats.create()
        Imgproc.morphologyEx(darkMask, closed, Imgproc.MORPH_CLOSE, bridgeKernel)

        val rawBytes = ByteArray(source.size).also { darkMask.get(0, 0, it) }
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = mats.create()
        Imgproc.findContours(closed, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

        val minSide = maxOf(10, (.026 * width).roundToInt())
        val maxSide = maxOf(minSide + 8, (.098 * width).roundToInt())
        val candidates = mutableListOf<Candidate>()

        for (c in contours) {
            val rect = Imgproc.boundingRect(c)
            c.release()
            if (expired()) {
                hierarchy.release()
                return@use Result(null, null, 0, null, null, "scan_interrupted")
            }
            val w = rect.width
            val h = rect.height
            if (w !in minSide..maxSide || h !in minSide..maxSide) continue
            if (w.toFloat() / h !in .72f..1.38f) continue

            val gx = left + rect.x
            val gy = top + rect.y
            // Do not match glyphs inside the OCR species/nickname text itself.
            if (nameHintNative != null &&
                gx + w / 2f in (nameHintNative.left - .01f * width)..(nameHintNative.right - .015f * width) &&
                abs(gy + h / 2f - nameHintNative.cy) < maxOf(.04f * width, (nameHintNative.bottom - nameHintNative.top) * .8f)
            ) {
                continue
            }

            val actual = sampleGrid(rw, rect.x, rect.y, w, h, rawBytes)
            val score = scorePencil(actual) ?: continue
            if (score >= DICE_THRESHOLD) {
                val box = GoButtonMatcher.Box(gx, gy, gx + w, gy + h)
                val inHint = nameHintNative != null &&
                    box.cx - nameHintNative.right in (-.02f * width)..(.20f * width) &&
                    abs(box.cy - nameHintNative.cy) <= maxOf(.05f * width, (nameHintNative.bottom - nameHintNative.top) * .8f)
                candidates += Candidate(box, score, inHint)
            }
        }
        hierarchy.release()
        contours.clear()

        if (candidates.isEmpty()) {
            return@use Result(null, null, 0, null, null, "no_pencil")
        }

        val ranked = candidates.sortedByDescending { it.score + if (it.inHint) .05 else 0.0 }
        val best = ranked.first()
        val competitor = ranked.asSequence().drop(1).firstOrNull {
            abs(it.box.cx - best.box.cx) > (best.box.right - best.box.left) ||
                abs(it.box.cy - best.box.cy) > (best.box.bottom - best.box.top)
        }
        if (competitor != null && best.score - competitor.score < .08) {
            return@use Result(
                box = null,
                score = null,
                candidateCount = candidates.size,
                bestScore = best.score,
                nextScore = competitor.score,
                reason = "competing_candidate",
            )
        }
        Result(
            box = best.box,
            score = best.score,
            candidateCount = candidates.size,
            bestScore = best.score,
            nextScore = competitor?.score,
            reason = if (best.inHint) "matched_opencv_hint" else "matched_opencv",
        )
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

    private fun scorePencil(actual: BooleanArray): Double? {
        var total = 0
        var centerTotal = 0
        var centerHit = 0
        var antiDiagHit = 0
        var cornerNoiseHit = 0
        for (by in 0 until SAMPLE_SIDE) {
            val ny = (by + .5) / SAMPLE_SIDE
            for (bx in 0 until SAMPLE_SIDE) {
                val nx = (bx + .5) / SAMPLE_SIDE
                val hit = actual[by * SAMPLE_SIDE + bx]
                if (abs(nx - .5) <= .16 && abs(ny - .5) <= .16) {
                    centerTotal++
                    if (hit) centerHit++
                }
                if (!hit) continue
                total++
                if (abs(nx + ny - 1.0) <= .28) antiDiagHit++
                if (abs(nx - ny) <= .22 && abs(nx - .5) > .20 && abs(ny - .5) > .20) cornerNoiseHit++
            }
        }
        if (total == 0 || centerTotal == 0 || centerHit < centerTotal * .30) return null
        if (antiDiagHit < total * .60 || cornerNoiseHit > total * .14) return null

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
