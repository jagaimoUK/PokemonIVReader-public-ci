package com.example.pokemonivreader.overlayqueue

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Recognizes the circular close control in the lower centre of a detail frame. */
internal object GoDetailCloseShape {
    private const val DICE_THRESHOLD = .72
    private const val RING_THRESHOLD = .50
    private const val RING_ANGLES = 48
    private const val CACHE_LIMIT = 4

    private val ready by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }
    private val geometryCache = LinkedHashMap<Pair<Int, Int>, Geometry>(CACHE_LIMIT, .75f, true)

    data class Result(val box: GoButtonMatcher.Box?, val score: Double?, val reason: String)
    private data class Center(val x: Double, val y: Double) {
        fun distanceFrom(other: Center) = hypot(x - other.x, y - other.y)
    }
    private data class Circle(val center: Center, val radius: Double) {
        fun box(left: Int, top: Int, frame: Bitmap): GoButtonMatcher.Box {
            val x = center.x + left
            val y = center.y + top
            return GoButtonMatcher.Box(
                (x - radius).roundToInt().coerceAtLeast(0),
                (y - radius).roundToInt().coerceAtLeast(0),
                (x + radius).roundToInt().coerceAtMost(frame.width),
                (y + radius).roundToInt().coerceAtMost(frame.height),
            )
        }
    }

    private data class Line(val x: Double, val y: Double, val dx: Double, val dy: Double) {
        val length = hypot(dx, dy)
        val angle = (atan2(dy, dx) * 180 / PI + 180) % 180
        val midpoint = Center(x + dx / 2, y + dy / 2)

        fun intersection(other: Line): Center? {
            val cross = dx * other.dy - dy * other.dx
            if (cross == 0.0) return null
            val xOffset = other.x - x
            val yOffset = other.y - y
            val t = (xOffset * other.dy - yOffset * other.dx) / cross
            val u = (xOffset * dy - yOffset * dx) / cross
            if (t !in 0.18..0.82 || u !in 0.18..0.82) return null
            return Center(x + t * dx, y + t * dy)
        }
    }

    private data class Patch(val centerIndex: Int, val area: Int)
    private data class Scored(val circle: Circle, val patch: Patch, val score: Double)
    private data class Ring(val radius: Double, val xOffsets: IntArray, val yOffsets: IntArray)

    fun find(bitmap: Bitmap): Result = find(bitmap, null)

    fun find(bitmap: Bitmap, searchRegion: GoWorkflowPolicy.Box?): Result {
        if (!ready) return Result(null, null, "opencv_unavailable")
        return runCatching { recognize(bitmap, searchRegion) }.getOrElse { Result(null, null, "opencv_error") }
    }

    private fun recognize(bitmap: Bitmap, searchRegion: GoWorkflowPolicy.Box?): Result = Mats().use { mats ->
        val width = bitmap.width
        // The extra pixels support the circle and the edge filter, not additional tap centers.
        val margin = (.09 * width).roundToInt()
        val left = searchRegion?.let { (it.left - margin).coerceAtLeast(0) } ?: (.35 * width).roundToInt()
        val top = searchRegion?.let { (it.top - margin).coerceAtLeast(0) } ?: (.80 * bitmap.height).roundToInt()
        val right = searchRegion?.let { (it.right + margin).coerceAtMost(width) } ?: (.65 * width).roundToInt()
        val roiWidth = right - left
        val bottom = searchRegion?.let { (it.bottom + margin).coerceAtMost(bitmap.height) } ?: bitmap.height
        val roiHeight = bottom - top
        if (roiWidth < 3 || roiHeight < 3) return@use Result(null, null, "unsupported_frame")

        val source = IntArray(roiWidth * roiHeight)
        bitmap.getPixels(source, 0, roiWidth, left, top, roiWidth, roiHeight)
        val rgb = ByteArray(source.size * 3)
        val greenPixels = ByteArray(source.size)
        for (i in source.indices) {
            val pixel = source[i]
            val r = pixel ushr 16 and 255
            val g = pixel ushr 8 and 255
            val b = pixel and 255
            rgb[3 * i] = r.toByte()
            rgb[3 * i + 1] = g.toByte()
            rgb[3 * i + 2] = b.toByte()
            // Subtract signed Ints before narrowing to an 8-bit mask.
            if (g - r >= 15 && g - b >= 8) greenPixels[i] = 255.toByte()
        }

        val color = mats.create(roiHeight, roiWidth, CvType.CV_8UC3)
        color.put(0, 0, rgb)
        val smooth = mats.create()
        Imgproc.cvtColor(color, smooth, Imgproc.COLOR_RGB2GRAY)
        val blurSize = if (width >= 640) 5.0 else 3.0
        Imgproc.GaussianBlur(smooth, smooth, Size(blurSize, blurSize), 1.0)

        val topHat = mats.create()
        val kernelSize = maxOf(3, (.014 * width).roundToInt() or 1).toDouble()
        val kernel = mats.own(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kernelSize, kernelSize)))
        Imgproc.morphologyEx(smooth, topHat, Imgproc.MORPH_TOPHAT, kernel)
        val bright = mats.create()
        val green = mats.create()
        val colorMask = mats.create(roiHeight, roiWidth, CvType.CV_8U)
        colorMask.put(0, 0, greenPixels)
        Core.inRange(topHat, Scalar(16.0), Scalar(255.0), bright)
        Core.inRange(topHat, Scalar(12.0), Scalar(255.0), green)
        Core.bitwise_and(green, colorMask, green)

        val circleOutput = mats.create()
        Imgproc.HoughCircles(
            smooth, circleOutput, Imgproc.HOUGH_GRADIENT, 1.2, .055 * width, 65.0,
            maxOf(10, (26.0 * width / 1220).roundToInt()).toDouble(),
            maxOf(1, (.028 * width).roundToInt()), maxOf(2, (.082 * width).roundToInt()),
        )
        fun inCenterBand(center: Center): Boolean {
            val x = center.x + left
            val y = center.y + top
            return if (searchRegion != null) {
                x >= searchRegion.left && x < searchRegion.right && y >= searchRegion.top && y < searchRegion.bottom
            } else x in (.43 * width)..(.57 * width) && y in (.84 * bitmap.height)..(.98 * bitmap.height)
        }

        val circles = FloatArray(circleOutput.total().toInt() * 3).also {
            if (it.isNotEmpty()) circleOutput.get(0, 0, it)
        }
        val grid = .004 * width
        fun cell(center: Center) = (center.x / grid).roundToInt() to (center.y / grid).roundToInt()
        val candidates = LinkedHashMap<Pair<Int, Int>, Circle>()
        for (i in circles.indices step 3) {
            val center = Center(circles[i].toDouble(), circles[i + 1].toDouble())
            if (inCenterBand(center)) candidates.putIfAbsent(cell(center), Circle(center, circles[i + 2].toDouble()))
        }
        val houghCircles = candidates.values.toList()
        val lineOutput = mats.create()
        val crossings = LinkedHashMap<Pair<Int, Int>, Center>()
        for (mask in listOf(bright, green)) {
            for (center in intersections(mask, lineOutput, width)) {
                if (inCenterBand(center)) crossings.putIfAbsent(cell(center), center)
            }
        }
        val geometry by lazy { geometry(width, roiWidth) }
        val edges by lazy {
            val canny = mats.create()
            Imgproc.Canny(smooth, canny, 30.0, 65.0)
            ByteArray(source.size).also { canny.get(0, 0, it) }
        }
        for ((key, center) in crossings) {
            if (key in candidates) continue
            val circle = houghCircles.firstOrNull { center.distanceFrom(it.center) <= .22 * it.radius }
            val radius = circle?.radius ?: ringRadius(edges, roiWidth, roiHeight, center, geometry.rings)
            if (radius != null) candidates[key] = Circle(center, radius)
        }
        if (candidates.isEmpty()) return@use Result(null, null, "no_circle_or_supported_cross")

        Core.bitwise_or(bright, green, bright)
        val pattern = ByteArray(source.size).also { bright.get(0, 0, it) }
        val accepted = candidates.values.mapNotNull { circle ->
            val patch = geometry.patch(pattern, roiHeight, circle.center) ?: return@mapNotNull null
            val score = geometry.dice(pattern, patch, stopAtThreshold = true)
            Scored(circle, patch, score).takeIf { score >= DICE_THRESHOLD }
        }
        val first = accepted.maxByOrNull { it.score } ?: return@use Result(null, null, "no_cross")
        fun competes(a: Circle, b: Circle) = a.center.distanceFrom(b.center) > a.radius * 2 * .55
        // A threshold hit suffices for a single control. Independent contenders need
        // their exact maximum scores to apply the existing ambiguity margin.
        val hasIndependentContenders = accepted.indices.any { i ->
            (i + 1 until accepted.size).any { j ->
                val a = accepted[i].circle
                val b = accepted[j].circle
                competes(a, b) || competes(b, a)
            }
        }
        val comparable = if (hasIndependentContenders) {
            accepted.map { it.copy(score = geometry.dice(pattern, it.patch, stopAtThreshold = false)) }
        } else accepted
        val best = comparable.maxByOrNull { it.score } ?: first
        if (comparable.any { competes(best.circle, it.circle) && best.score - it.score < .06 }) {
            return@use Result(null, best.score, "ambiguous")
        }
        Result(best.circle.box(left, top, bitmap), best.score, "matched")
    }

    private fun intersections(mask: Mat, output: Mat, width: Int): List<Center> {
        Imgproc.HoughLinesP(
            mask, output, 1.0, PI / 180, maxOf(5, (.007 * width).roundToInt()),
            maxOf(4, (.011 * width).roundToInt()).toDouble(), maxOf(1, (.003 * width).roundToInt()).toDouble(),
        )
        if (output.empty()) return emptyList()
        val values = IntArray(output.total().toInt() * 4)
        output.get(0, 0, values)
        val down = mutableListOf<Line>()
        val up = mutableListOf<Line>()
        for (i in values.indices step 4) {
            val line = Line(
                values[i].toDouble(), values[i + 1].toDouble(),
                (values[i + 2] - values[i]).toDouble(), (values[i + 3] - values[i + 1]).toDouble(),
            )
            if (line.length !in (.011 * width)..(.070 * width)) continue
            if (line.angle in 30.0..60.0) down += line
            if (line.angle in 120.0..150.0) up += line
        }
        return buildList {
            for (a in down) for (b in up) {
                if (minOf(a.length, b.length) < .55 * maxOf(a.length, b.length)) continue
                if (a.midpoint.distanceFrom(b.midpoint) > .015 * width) continue
                a.intersection(b)?.let(::add)
            }
        }
    }

    private fun ringRadius(edges: ByteArray, width: Int, height: Int, center: Center, rings: List<Ring>): Double? {
        val x = center.x.roundToInt()
        val y = center.y.roundToInt()
        var best = 0
        var radius: Double? = null
        for (ring in rings) {
            var hits = 0
            for (angle in 0 until RING_ANGLES) {
                val start = angle * 3
                for (i in start until start + 3) {
                    val px = x + ring.xOffsets[i]
                    val py = y + ring.yOffsets[i]
                    if (px in 0 until width && py in 0 until height && edges[py * width + px] != 0.toByte()) {
                        hits++
                        break
                    }
                }
            }
            if (hits > best) {
                best = hits
                radius = ring.radius
            }
        }
        return radius.takeIf { best >= RING_THRESHOLD * RING_ANGLES }
    }

    @Synchronized
    private fun geometry(width: Int, roiWidth: Int): Geometry {
        val key = width to roiWidth
        geometryCache[key]?.let { return it }
        return Geometry(width, roiWidth).also {
            geometryCache[key] = it
            if (geometryCache.size > CACHE_LIMIT) geometryCache.remove(geometryCache.keys.first())
        }
    }

    private class Geometry(width: Int, private val stride: Int) {
        private val patchHalf = (.029 * width).roundToInt()
        private val shift = (.004 * width).roundToInt()
        private val shifts = buildList {
            for (y in -shift..shift) for (x in -shift..shift) add(x to y)
        }.sortedBy { (x, y) -> x * x + y * y }.map { (x, y) -> y * stride + x }.toIntArray()
        private val templates = buildList {
            for (halfArm in listOf(.008, .010, .012, .014, .018, .022)) {
                for (lineWidth in listOf(.002, .003, .004, .005, .007)) {
                    add(template((halfArm * width).roundToInt(), maxOf(1, (lineWidth * width).roundToInt())))
                }
            }
        }
        val rings = buildList {
            val tolerance = .003 * width
            val step = maxOf(1.0, tolerance)
            var radius = .028 * width
            while (radius <= .080 * width) {
                val xOffsets = IntArray(RING_ANGLES * 3)
                val yOffsets = IntArray(RING_ANGLES * 3)
                for (angle in 0 until RING_ANGLES) {
                    val radians = angle * 2 * PI / RING_ANGLES
                    for (offset in -1..1) {
                        val sample = radius + offset * tolerance
                        val i = angle * 3 + offset + 1
                        xOffsets[i] = (sample * cos(radians)).roundToInt()
                        yOffsets[i] = (sample * sin(radians)).roundToInt()
                    }
                }
                add(Ring(radius, xOffsets, yOffsets))
                radius += step
            }
        }

        private fun template(arm: Int, thickness: Int): IntArray {
            // Reserve translation space so all shifted lines stay inside the same patch.
            val half = (patchHalf - shift).coerceAtLeast(0)
            val side = 2 * half + 1
            return Mats().use { mats ->
                val stamp = mats.create(side, side, CvType.CV_8U)
                stamp.setTo(Scalar(0.0))
                val low = (half - arm).toDouble()
                val high = (half + arm).toDouble()
                Imgproc.line(stamp, Point(low, low), Point(high, high), Scalar(255.0), thickness)
                Imgproc.line(stamp, Point(low, high), Point(high, low), Scalar(255.0), thickness)
                val pixels = ByteArray(side * side).also { stamp.get(0, 0, it) }
                pixels.indices.filter { pixels[it] != 0.toByte() }.map { i ->
                    (i / side - half) * stride + i % side - half
                }.toIntArray()
            }
        }

        fun patch(mask: ByteArray, height: Int, center: Center): Patch? {
            val x = center.x.roundToInt()
            val y = center.y.roundToInt()
            if (x - patchHalf < 0 || x + patchHalf >= stride || y - patchHalf < 0 || y + patchHalf >= height) {
                return null
            }
            var area = 0
            for (row in y - patchHalf..y + patchHalf) {
                val start = row * stride + x - patchHalf
                for (i in start..start + 2 * patchHalf) if (mask[i] != 0.toByte()) area++
            }
            return Patch(y * stride + x, area).takeIf { area > 0 }
        }

        fun dice(mask: ByteArray, patch: Patch, stopAtThreshold: Boolean): Double {
            var best = 0.0
            for (template in templates) {
                val area = patch.area + template.size
                if (2.0 * minOf(patch.area, template.size) / area <= best) continue
                for (shift in shifts) {
                    var overlap = 0
                    val center = patch.centerIndex + shift
                    for (offset in template) if (mask[center + offset] != 0.toByte()) overlap++
                    best = maxOf(best, 2.0 * overlap / area)
                    if (stopAtThreshold && best >= DICE_THRESHOLD) return best
                }
            }
            return best
        }
    }

    private class Mats : AutoCloseable {
        private val owned = mutableListOf<Mat>()
        fun create(): Mat = own(Mat())
        fun create(rows: Int, cols: Int, type: Int): Mat = own(Mat(rows, cols, type))
        fun own(mat: Mat): Mat = mat.also(owned::add)
        override fun close() = owned.asReversed().forEach(Mat::release)
    }
}
