package com.example.pokemonivreader.overlayqueue

import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Matches a synthetic circular X in the lower centre of a confirmed detail frame. */
internal object GoDetailCloseShape {
    private val ready by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }
    private val sizes = intArrayOf(18, 22, 26, 30, 34, 38, 42)

    data class Result(val box: GoButtonMatcher.Box?, val score: Double?, val reason: String)
    private data class Candidate(val box: GoButtonMatcher.Box, val score: Double)

    fun find(image: GoButtonMatcher.Gray): Result {
        if (image.width != GoButtonMatcher.WORK_WIDTH || image.height !in 400..900)
            return Result(null, null, "unsupported_frame")
        if (!ready) return Result(null, null, "opencv_unavailable")
        return runCatching { match(image) }.getOrElse { Result(null, null, "opencv_error") }
    }

    private fun match(image: GoButtonMatcher.Gray): Result {
        val left = (image.width * .35).roundToInt()
        val top = (image.height * .80).roundToInt()
        val width = (image.width * .30).roundToInt()
        val height = image.height - top
        val roi = Mat(height, width, CvType.CV_32F)
        val scores = Mat()
        try {
            val pixels = FloatArray(width * height)
            for (y in 0 until height) {
                val index = (top + y) * image.width + left
                image.pixels.copyInto(pixels, y * width, index, index + width)
            }
            roi.put(0, 0, pixels)
            val candidates = mutableListOf<Candidate>()
            for (size in sizes) {
                val pattern = template(size)
                try {
                    Imgproc.matchTemplate(roi, pattern, scores, Imgproc.TM_CCOEFF_NORMED)
                    val row = FloatArray(scores.cols())
                    for (y in 0 until scores.rows()) {
                        scores.get(y, 0, row)
                        val cy = top + y + size / 2.0
                        if (cy !in image.height * .84..image.height * .98) continue
                        for (x in row.indices) {
                            val cx = left + x + size / 2.0
                            // Check nearby competitors even just outside the accepted centre band.
                            if (cx !in image.width * .40..image.width * .60) continue
                            val score = row[x].toDouble()
                            if (!score.isFinite() || score < .68) continue
                            val box = GoButtonMatcher.Box(left + x, top + y, left + x + size, top + y + size)
                            if (showsCross(image, box)) candidates += Candidate(box, score)
                        }
                    }
                } finally {
                    pattern.release()
                }
            }
            val best = candidates.filter { it.box.cx in image.width * .43..image.width * .57 }
                .maxByOrNull { it.score } ?: return Result(null, null, "no_cross")
            val competing = candidates.filter { candidate ->
                hypot((candidate.box.cx - best.box.cx).toDouble(), (candidate.box.cy - best.box.cy).toDouble()) >
                    (best.box.right - best.box.left) * .55
            }.maxOfOrNull { it.score }
            if (competing != null && best.score - competing < .06) return Result(null, best.score, "ambiguous")
            return Result(best.box, best.score, "matched")
        } finally {
            roi.release()
            scores.release()
        }
    }

    private fun template(size: Int): Mat {
        val stamp = Mat(size, size, CvType.CV_32F, Scalar(164.0))
        val center = (size - 1) / 2.0
        val radius = (size * .44).roundToInt()
        Imgproc.circle(stamp, Point(center, center), radius, Scalar(74.0), -1)
        val arm = size * .19
        val lineWidth = (size * .085).roundToInt().coerceAtLeast(2)
        Imgproc.line(stamp, Point(center - arm, center - arm), Point(center + arm, center + arm),
            Scalar(245.0), lineWidth)
        Imgproc.line(stamp, Point(center - arm, center + arm), Point(center + arm, center - arm),
            Scalar(245.0), lineWidth)
        return stamp
    }

    private fun showsCross(image: GoButtonMatcher.Gray, box: GoButtonMatcher.Box): Boolean {
        val size = box.right - box.left
        val cx = box.cx.roundToInt()
        val cy = box.cy.roundToInt()
        val arm = (size * .145).roundToInt()
        val axis = (size * .24).roundToInt()
        fun brightness(x: Int, y: Int) = image.pixels[y * image.width + x]
        val diagonal = intArrayOf(-arm, arm).flatMap { x ->
            intArrayOf(-arm, arm).map { y -> brightness(cx + x, cy + y) }
        }
        val gaps = listOf(brightness(cx - axis, cy), brightness(cx + axis, cy),
            brightness(cx, cy - axis), brightness(cx, cy + axis))
        if (minOf(diagonal.min(), brightness(cx, cy)) - gaps.max() < 20) return false
        val corner = (size * .37).roundToInt()
        val surround = intArrayOf(-corner, corner).flatMap { x ->
            intArrayOf(-corner, corner).map { y -> brightness(cx + x, cy + y) }
        }
        return surround.min() - gaps.max() >= 14
    }
}
