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
 * OpenCV original-resolution detector for the detail/inventory favorite star
 * control (both filled yellow ON and white outline OFF) inside [.78W..1.0W, .01H.. .22H].
 */
internal object GoFavoriteStarShape {
    enum class State { ON, OFF }

    data class Result(
        val box: GoWorkflowPolicy.Box?,
        val state: State?,
        val score: Double?,
        val reason: String,
    )

    private val ready by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }

    private val masks = listOf(.43, .52, .60).map { innerRadius ->
        val points = List(10) { i ->
            val angle = i * PI / 5 - PI / 2
            val radius = if (i % 2 == 0) 1.0 else innerRadius
            cos(angle) * radius to sin(angle) * radius
        }
        val minX = points.minOf { it.first }
        val minY = points.minOf { it.second }
        val w = points.maxOf { it.first } - minX
        val h = points.maxOf { it.second } - minY
        points.map { (x, y) -> (x - minX) / w to (y - minY) / h }
    }

    fun detect(bitmap: Bitmap, expectedBox: GoWorkflowPolicy.Box? = null): Result {
        if (!ready) return Result(null, null, null, "opencv_unavailable")
        return runCatching { recognize(bitmap, expectedBox) }
            .getOrElse { Result(null, null, null, "opencv_error") }
    }

    private fun yellow(argb: Int): Boolean {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        return r >= 155 && g >= 118 && g >= r * .65f && r >= g * .88f && b <= minOf(r, g) * .58f
    }

    private fun chromaDiff(argb: Int): Int {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        return maxOf(r, g, b) - minOf(r, g, b)
    }

    private fun luminance(argb: Int): Double {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun inside(x: Double, y: Double, points: List<Pair<Double, Double>>): Boolean {
        var contains = false
        var last = points.last()
        for (point in points) {
            if ((last.second > y) != (point.second > y) &&
                x < (point.first - last.first) * (y - last.second) / (point.second - last.second) + last.first)
                contains = !contains
            last = point
        }
        return contains
    }

    private fun nearEdge(x: Double, y: Double, points: List<Pair<Double, Double>>, band: Double): Boolean {
        var last = points.last()
        for (point in points) {
            val dx = point.first - last.first
            val dy = point.second - last.second
            val denom = dx * dx + dy * dy
            if (denom > 0.0) {
                val u = (((x - last.first) * dx + (y - last.second) * dy) / denom).coerceIn(0.0, 1.0)
                if (hypot(x - last.first - u * dx, y - last.second - u * dy) < band) return true
            }
            last = point
        }
        return false
    }

    private const val SAMPLE_SIDE = 32
    private const val SAMPLE_AREA = SAMPLE_SIDE * SAMPLE_SIDE

    private class OutlineTemplate(
        val expected: BooleanArray,
        val expectedCount: Int,
        val tips: List<IntArray>,
    )

    private val filledTemplates: List<BooleanArray> = masks.map { points ->
        BooleanArray(SAMPLE_AREA) { i ->
            val x = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
            val y = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
            inside(x, y, points)
        }
    }

    private val bayCells: IntArray = (0 until SAMPLE_AREA).filter { i ->
        val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
        val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
        nx in .36.. .64 && ny >= .88
    }.toIntArray()

    private val outlineTemplates: List<OutlineTemplate> = buildList {
        for (points in masks) {
            val outerTips = listOf(0, 2, 4, 6, 8).map { points[it] }
            val tips = outerTips.map { (tx, ty) ->
                (0 until SAMPLE_AREA).filter { i ->
                    val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    hypot(nx - tx, ny - ty) <= .18
                }.toIntArray()
            }
            for (band in listOf(.055, .075, .095)) {
                val expected = BooleanArray(SAMPLE_AREA) { i ->
                    val nx = (i % SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    val ny = (i / SAMPLE_SIDE + .5) / SAMPLE_SIDE
                    nearEdge(nx, ny, points, band)
                }
                add(OutlineTemplate(expected, expected.count { it }, tips))
            }
        }
    }

    private fun sampleGrid(w: Int, h: Int, actualAt: (x: Int, y: Int) -> Boolean): BooleanArray {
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
                    var x = x0
                    while (x < x1) {
                        if (actualAt(x, y)) {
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

    private fun filledIoU(
        source: IntArray,
        stride: Int,
        l: Int,
        t: Int,
        w: Int,
        h: Int,
    ): Double {
        val actual = sampleGrid(w, h) { lx, ly -> yellow(source[(t + ly) * stride + l + lx]) }
        var best = 0.0
        for (expected in filledTemplates) {
            var intersection = 0
            var union = 0
            for (i in 0 until SAMPLE_AREA) {
                val a = actual[i]
                val e = expected[i]
                if (a && e) intersection++
                if (a || e) union++
            }
            if (union > 0) best = maxOf(best, intersection.toDouble() / union)
        }
        return best
    }

    private fun outlineScore(
        w: Int,
        h: Int,
        minTips: Int = 4,
        maxBayRatio: Double = .14,
        minPrecision: Double = .78,
        actualAt: (x: Int, y: Int) -> Boolean,
    ): Double {
        val actual = sampleGrid(w, h, actualAt)
        val actualCount = actual.count { it }
        if (actualCount == 0) return 0.0
        val bayEdge = bayCells.count { actual[it] }
        if (bayEdge > actualCount * maxBayRatio) return 0.0

        var best = 0.0
        for (tpl in outlineTemplates) {
            if (tpl.tips.count { cells -> cells.any { actual[it] } } < minTips) continue
            var intersection = 0
            var union = 0
            val expected = tpl.expected
            for (i in 0 until SAMPLE_AREA) {
                val a = actual[i]
                val e = expected[i]
                if (a && e) intersection++
                if (a || e) union++
            }
            val iou = if (union > 0) intersection.toDouble() / union else 0.0
            val recall = if (tpl.expectedCount > 0) intersection.toDouble() / tpl.expectedCount else 0.0
            val precision = intersection.toDouble() / actualCount
            val recallBased = if (tpl.expectedCount > 0 && precision >= minPrecision && recall >= .34) maxOf(iou, precision * recall) else 0.0
            best = maxOf(best, iou, recallBased)
        }
        return best
    }

    private fun recognize(bitmap: Bitmap, expectedBox: GoWorkflowPolicy.Box?): Result = Mats().use { mats ->
        val width = bitmap.width
        val height = bitmap.height
        if (width < 120 || height < 240) return@use Result(null, null, null, "unsupported_frame")

        val left = (width * GoFavoriteStar.LEFT).roundToInt().coerceIn(0, width - 1)
        val top = (height * GoFavoriteStar.TOP).roundToInt().coerceIn(0, height - 1)
        val right = (width * GoFavoriteStar.RIGHT).roundToInt().coerceIn(left + 1, width)
        val bottom = (height * GoFavoriteStar.BOTTOM).roundToInt().coerceIn(top + 1, height)
        val rw = right - left
        val rh = bottom - top
        if (rw < 12 || rh < 12) return@use Result(null, null, null, "unsupported_roi")

        val source = IntArray(rw * rh)
        bitmap.getPixels(source, 0, rw, left, top, rw, rh)

        val minOnSide = maxOf(8, (.034 * width).roundToInt())
        val maxOnSide = maxOf(minOnSide + 8, (.125 * width).roundToInt())
        val minOffSide = maxOf(10, (.040 * width).roundToInt())
        val maxOffSide = maxOf(minOffSide + 8, (.125 * width).roundToInt())

        val yellowBytes = ByteArray(source.size)
        val grayBytes = ByteArray(source.size)
        val neutralBytes = ByteArray(source.size)
        val whiteStrictBytes = ByteArray(source.size)
        val whiteSoftBytes = ByteArray(source.size)

        for (i in source.indices) {
            val px = source[i]
            val r = px ushr 16 and 255
            val g = px ushr 8 and 255
            val b = px and 255
            val luma = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt().coerceIn(0, 255)
            grayBytes[i] = luma.toByte()
            val minC = minOf(r, g, b)
            val maxC = maxOf(r, g, b)
            val diff = maxC - minC
            val isY = yellow(px)
            if (isY) yellowBytes[i] = 255.toByte()
            if (!isY && diff <= 72) neutralBytes[i] = 255.toByte()
            if (!isY && minC >= 216 && diff <= 40) whiteStrictBytes[i] = 255.toByte()
            if (!isY && minC >= 176 && diff <= 64) whiteSoftBytes[i] = 255.toByte()
        }

        // 1. Filled yellow star (ON)
        val yellowMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, yellowBytes) }
        val closeKernelSmall = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0)))
        val yellowClosed = mats.create()
        Imgproc.morphologyEx(yellowMat, yellowClosed, Imgproc.MORPH_CLOSE, closeKernelSmall)
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = mats.create()
        Imgproc.findContours(yellowClosed, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        var matchedOn: Pair<GoWorkflowPolicy.Box, Double>? = null
        var ambiguousOn = false
        for (contour in contours) {
            val rect = Imgproc.boundingRect(contour)
            contour.release()
            val w = rect.width
            val h = rect.height
            if (w !in minOnSide..maxOnSide || h !in minOnSide..maxOnSide) continue
            if (w.toFloat() / h !in .72f..1.38f) continue
            var yellowCount = 0
            for (y in rect.y until rect.y + h) {
                val base = y * rw + rect.x
                for (x in 0 until w) if (yellowBytes[base + x] != 0.toByte()) yellowCount++
            }
            val fill = yellowCount.toFloat() / (w * h)
            if (fill !in .28f.. .68f) continue
            val iou = filledIoU(source, rw, rect.x, rect.y, w, h)
            if (iou >= .65) {
                val candidate = GoWorkflowPolicy.Box(left + rect.x, top + rect.y, left + rect.x + w, top + rect.y + h)
                if (matchedOn != null) {
                    ambiguousOn = true
                    break
                }
                matchedOn = candidate to iou
            }
        }
        hierarchy.release()
        contours.clear()
        if (ambiguousOn) return@use Result(null, null, null, "ambiguous_on")
        if (matchedOn != null) {
            return@use Result(matchedOn.first, State.ON, matchedOn.second, "matched_on")
        }

        // 2. White outline star (OFF) via Morphological TopHat + neutral edge filtering
        val grayMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, grayBytes) }
        val smooth = mats.create()
        val blur = if (width >= 900) 5.0 else 3.0
        Imgproc.GaussianBlur(grayMat, smooth, Size(blur, blur), 0.9)
        val topHatKernelSize = maxOf(5, (.018 * width).roundToInt() or 1).toDouble()
        val topHatKernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(topHatKernelSize, topHatKernelSize)))
        val topHat = mats.create()
        Imgproc.morphologyEx(smooth, topHat, Imgproc.MORPH_TOPHAT, topHatKernel)

        val neutralMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, neutralBytes) }
        val strictWhiteMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, whiteStrictBytes) }
        val softWhiteMat = mats.create(rh, rw, CvType.CV_8U).apply { put(0, 0, whiteSoftBytes) }

        val topHatStrict = mats.create()
        Core.inRange(topHat, Scalar(18.0), Scalar(255.0), topHatStrict)
        Core.bitwise_and(topHatStrict, neutralMat, topHatStrict)

        val topHatSoft = mats.create()
        Core.inRange(topHat, Scalar(11.0), Scalar(255.0), topHatSoft)
        Core.bitwise_and(topHatSoft, neutralMat, topHatSoft)

        val bridgeSide = maxOf(3, (.005 * width).roundToInt() or 1).toDouble()
        val bridgeKernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(bridgeSide, bridgeSide)))

        fun searchOutline(rawMask: Mat, minScore: Double): Pair<GoWorkflowPolicy.Box, Double>? {
            val closed = mats.create()
            Imgproc.morphologyEx(rawMask, closed, Imgproc.MORPH_CLOSE, bridgeKernel)
            val rawBytes = ByteArray(source.size).also { rawMask.get(0, 0, it) }
            val outlineContours = ArrayList<MatOfPoint>()
            val hier = mats.create()
            Imgproc.findContours(closed, outlineContours, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            var found: Pair<GoWorkflowPolicy.Box, Double>? = null
            var ambiguous = false
            for (c in outlineContours) {
                val rect = Imgproc.boundingRect(c)
                c.release()
                val w = rect.width
                val h = rect.height
                if (w !in minOffSide..maxOffSide || h !in minOffSide..maxOffSide) continue
                if (w.toFloat() / h !in .72f..1.38f) continue
                // Require hollow interior center and reject saturated yellow pixels inside candidate box.
                var coreTotal = 0
                var coreBright = 0
                var yellowInside = 0
                var edgeCount = 0
                for (y in rect.y until rect.y + h) {
                    val ny = (y - rect.y + .5) / h
                    for (x in rect.x until rect.x + w) {
                        val idx = y * rw + x
                        if (yellowBytes[idx] != 0.toByte()) yellowInside++
                        val isEdge = rawBytes[idx] != 0.toByte()
                        if (isEdge) edgeCount++
                        val nx = (x - rect.x + .5) / w
                        if (abs(nx - .5) <= .16 && abs(ny - .5) <= .16) {
                            coreTotal++
                            if (isEdge) coreBright++
                        }
                    }
                }
                val area = w * h
                val fill = edgeCount.toFloat() / area
                if (yellowInside > area * .05f || coreTotal == 0 || coreBright > coreTotal / 4) continue
                if (fill !in .08f.. .55f) continue
                val score = outlineScore(w, h) { lx, ly -> rawBytes[(rect.y + ly) * rw + rect.x + lx] != 0.toByte() }
                if (score >= minScore) {
                    val box = GoWorkflowPolicy.Box(left + rect.x, top + rect.y, left + rect.x + w, top + rect.y + h)
                    if (found != null) {
                        ambiguous = true
                        break
                    }
                    found = box to score
                }
            }
            hier.release()
            outlineContours.clear()
            return if (ambiguous) GoWorkflowPolicy.Box(-1, -1, -1, -1) to -1.0 else found
        }

        val strictTopHatHit = searchOutline(topHatStrict, .40)
        if (strictTopHatHit != null && strictTopHatHit.second >= 0) {
            return@use Result(strictTopHatHit.first, State.OFF, strictTopHatHit.second, "matched_off_tophat")
        }
        val strictWhiteHit = searchOutline(strictWhiteMat, .40)
        if (strictWhiteHit != null && strictWhiteHit.second >= 0) {
            return@use Result(strictWhiteHit.first, State.OFF, strictWhiteHit.second, "matched_off_white")
        }
        val softTopHatHit = searchOutline(topHatSoft, .43)
        if (softTopHatHit != null && softTopHatHit.second >= 0) {
            return@use Result(softTopHatHit.first, State.OFF, softTopHatHit.second, "matched_off_soft_tophat")
        }
        val softWhiteHit = searchOutline(softWhiteMat, .43)
        if (softWhiteHit != null && softWhiteHit.second >= 0) {
            return@use Result(softWhiteHit.first, State.OFF, softWhiteHit.second, "matched_off_soft_white")
        }

        // 3. Targeted confirmation inside previously tapped expected box (handles low contrast or
        // particle effects such as water bubbles / sparkles drifting over the outline).
        if (expectedBox != null) {
            val verified = verifyOutlineInside(bitmap, grayBytes, source, left, top, rw, rh, width, expectedBox)
            if (verified != null) return@use verified
        }
        val ambiguousOff = listOf(strictTopHatHit, strictWhiteHit, softTopHatHit, softWhiteHit).any { it != null && it.second < 0 }
        Result(null, null, null, if (ambiguousOff) "ambiguous_off" else "no_star")
    }

    private fun verifyOutlineInside(
        bitmap: Bitmap,
        roiGray: ByteArray,
        roiSource: IntArray,
        roiLeft: Int,
        roiTop: Int,
        rw: Int,
        rh: Int,
        frameWidth: Int,
        expectedBox: GoWorkflowPolicy.Box,
    ): Result? {
        val pad = maxOf(2, (.006 * frameWidth).roundToInt())
        val l = (expectedBox.left - pad).coerceIn(0, bitmap.width - 1)
        val t = (expectedBox.top - pad).coerceIn(0, bitmap.height - 1)
        val r = (expectedBox.right + pad).coerceIn(l + 1, bitmap.width)
        val b = (expectedBox.bottom + pad).coerceIn(t + 1, bitmap.height)
        val w = r - l
        val h = b - t
        val minW = maxOf(10, (.032 * frameWidth).roundToInt())
        val maxW = maxOf(minW + 8, (.135 * frameWidth).roundToInt())
        if (w !in minW..maxW || h !in minW..maxW) return null

        val pixels = IntArray(w * h)
        if (l >= roiLeft && t >= roiTop && r <= roiLeft + rw && b <= roiTop + rh) {
            for (y in 0 until h) {
                val srcPos = (t - roiTop + y) * rw + (l - roiLeft)
                roiSource.copyInto(pixels, y * w, srcPos, srcPos + w)
            }
        } else {
            bitmap.getPixels(pixels, 0, w, l, t, w, h)
        }

        var yellows = 0
        var coreLum = 0.0
        var coreCount = 0
        for (y in 0 until h) for (x in 0 until w) {
            val argb = pixels[y * w + x]
            if (yellow(argb)) yellows++
            val nx = (x + .5) / w
            val ny = (y + .5) / h
            if (abs(nx - .5) <= .16 && abs(ny - .5) <= .16) {
                coreLum += luminance(argb)
                coreCount++
            }
        }
        val area = w * h
        if (area == 0 || coreCount == 0 || yellows >= area * .05f) return null
        val threshold = coreLum / coreCount + 34.0
        var coreBright = 0
        var brightCount = 0
        var bl = w; var br = -1; var bt = h; var bb = -1
        val bright = BooleanArray(area) { idx ->
            val lx = idx % w
            val ly = idx / w
            val argb = pixels[idx]
            val pr = argb ushr 16 and 255
            val pg = argb ushr 8 and 255
            val pb = argb and 255
            val minC = minOf(pr, pg, pb)
            val diff = maxOf(pr, pg, pb) - minC
            val lum = luminance(argb)
            val hit = (minC >= 176 && diff <= 64) || (lum >= threshold && lum >= 122.0 && diff <= 70)
            if (hit) {
                brightCount++
                bl = minOf(bl, lx); br = maxOf(br, lx)
                bt = minOf(bt, ly); bb = maxOf(bb, ly)
                val nx = (lx + .5) / w
                val ny = (ly + .5) / h
                if (abs(nx - .5) <= .16 && abs(ny - .5) <= .16) coreBright++
            }
            hit
        }
        if (brightCount > area * .65f || coreBright > coreCount * .55f) return null
        val bw = br - bl + 1
        val bh = bb - bt + 1
        val tightScore = if (br >= bl && bb >= bt && bw in minW..maxW && bh in minW..maxW &&
            coreBright <= coreCount / 4) {
            outlineScore(bw, bh) { x, y -> bright[(bt + y) * w + bl + x] }
        } else 0.0
        if (tightScore >= .36) return Result(expectedBox, State.OFF, tightScore, "matched_off_expected")

        // When a particle/bubble touches one edge or center of the star, evaluate exact expectedBox directly.
        val exL = (expectedBox.left - l).coerceIn(0, w - 1)
        val exT = (expectedBox.top - t).coerceIn(0, h - 1)
        val exW = (expectedBox.right - expectedBox.left).coerceIn(1, w - exL)
        val exH = (expectedBox.bottom - expectedBox.top).coerceIn(1, h - exT)
        val exactScore = if (exW in minW..maxW && exH in minW..maxW) {
            outlineScore(exW, exH, minTips = 3, maxBayRatio = .26, minPrecision = .42) { x, y ->
                bright[(exT + y) * w + exL + x]
            }
        } else 0.0
        return if (exactScore >= .24) Result(expectedBox, State.OFF, exactScore, "matched_off_expected_occluded") else null
    }

    private class Mats : AutoCloseable {
        private val owned = mutableListOf<Mat>()
        fun create(): Mat = own(Mat())
        fun create(rows: Int, cols: Int, type: Int): Mat = own(Mat(rows, cols, type))
        fun own(mat: Mat): Mat = mat.also(owned::add)
        override fun close() = owned.asReversed().forEach(Mat::release)
    }
}
