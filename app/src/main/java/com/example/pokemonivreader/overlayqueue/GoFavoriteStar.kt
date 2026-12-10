package com.example.pokemonivreader.overlayqueue

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Identify a filled yellow star in the favorite control area of a verified detail screen. */
internal object GoFavoriteStar {
    const val LEFT = .78f
    const val TOP = .01f
    const val RIGHT = 1f
    const val BOTTOM = .22f

    private fun yellow(argb: Int): Boolean {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        // Brown/gold encounter effects can occupy most of the screen. Require
        // the saturated fill of the control, not merely a warm-colored background.
        return r >= 155 && g >= 118 && g >= r * .65f && r >= g * .90f && b <= minOf(r, g) * .55f
    }

    fun hasYellow(pixels: IntArray, width: Int, height: Int, box: GoWorkflowPolicy.Box): Boolean {
        val l = box.left.coerceIn(0, width)
        val r = box.right.coerceIn(l, width)
        val t = box.top.coerceIn(0, height)
        val b = box.bottom.coerceIn(t, height)
        val area = (r - l) * (b - t)
        if (area == 0) return false
        var fill = 0
        for (y in t until b) for (x in l until r) if (yellow(pixels[y * width + x])) fill++
        return fill >= area * .23f
    }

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

    fun find(pixels: IntArray, width: Int, height: Int): GoWorkflowPolicy.Box? =
        findShape(pixels, width, height, false)

    /** A visible white outline proves off. A missing yellow match alone is inconclusive. */
    fun findOutline(pixels: IntArray, width: Int, height: Int): GoWorkflowPolicy.Box? =
        findOutlineShape(pixels, width, height, ::white)
            ?: findOutlineShape(pixels, width, height, ::outlineWhite)

    private fun white(argb: Int): Boolean {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        return minOf(r, g, b) >= 219 && maxOf(r, g, b) - minOf(r, g, b) <= 36
    }

    private fun outlineWhite(argb: Int): Boolean {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        return minOf(r, g, b) >= 180 && maxOf(r, g, b) - minOf(r, g, b) <= 55
    }

    private fun luminance(argb: Int): Double {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun nearEdge(x: Double, y: Double, points: List<Pair<Double, Double>>, band: Double = .075): Boolean {
        var last = points.last()
        for (point in points) {
            val dx = point.first - last.first
            val dy = point.second - last.second
            val u = (((x - last.first) * dx + (y - last.second) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            if (hypot(x - last.first - u * dx, y - last.second - u * dy) < band) return true
            last = point
        }
        return false
    }

    private fun matchesOutlineEdge(
        w: Int,
        h: Int,
        actualAt: (x: Int, y: Int) -> Boolean,
        minIoU: Float = .44f,
        minPrecision: Float = .82f,
        minRecall: Float = .34f,
    ): Boolean = masks.any { points ->
        listOf(.055, .075).any { band ->
            var intersection = 0
            var union = 0
            var actualCount = 0
            var expectedCount = 0
            for (y in 0 until h) for (x in 0 until w) {
                val actual = actualAt(x, y)
                val nx = (x + .5) / w
                val ny = (y + .5) / h
                val expected = nearEdge(nx, ny, points, band)
                if (actual) actualCount++
                if (expected) expectedCount++
                if (actual && expected) intersection++
                if (actual || expected) union++
            }
            (union > 0 && intersection >= union * minIoU) ||
                (actualCount > 0 && expectedCount > 0 &&
                    intersection >= actualCount * minPrecision && intersection >= expectedCount * minRecall)
        }
    }

    /** Confirms an unfavorited outline inside the exact box where the yellow star was just tapped. */
    fun verifyOutlineAt(pixels: IntArray, width: Int, height: Int, expectedBox: GoWorkflowPolicy.Box): GoWorkflowPolicy.Box? {
        if (width != GoButtonMatcher.WORK_WIDTH || height !in 400..900 || pixels.size != width * height) return null
        val l = (expectedBox.left - 2).coerceIn(0, width - 1)
        val r = (expectedBox.right + 2).coerceIn(l + 1, width)
        val t = (expectedBox.top - 2).coerceIn(0, height - 1)
        val b = (expectedBox.bottom + 2).coerceIn(t + 1, height)
        val w = r - l
        val h = b - t
        if (w !in 12..44 || h !in 12..44) return null
        var yellows = 0
        var coreLum = 0.0
        var coreCount = 0
        for (y in t until b) for (x in l until r) {
            val argb = pixels[y * width + x]
            if (yellow(argb)) yellows++
            val nx = (x - l + .5) / w
            val ny = (y - t + .5) / h
            if (kotlin.math.abs(nx - .5) <= .16 && kotlin.math.abs(ny - .5) <= .16) {
                coreLum += luminance(argb)
                coreCount++
            }
        }
        val area = w * h
        if (area == 0 || coreCount == 0 || yellows >= area * .05f) return null
        val centerThreshold = coreLum / coreCount + 45.0
        var coreBright = 0
        var brightCount = 0
        var bl = w; var br = -1; var bt = h; var bb = -1
        val grid = BooleanArray(area) { i ->
            val lx = i % w
            val ly = i / w
            val argb = pixels[(t + ly) * width + l + lx]
            val pr = argb shr 16 and 255
            val pg = argb shr 8 and 255
            val pb = argb and 255
            val bright = outlineWhite(argb) ||
                (luminance(argb) >= centerThreshold && luminance(argb) >= 130.0 && maxOf(pr, pg, pb) - minOf(pr, pg, pb) <= 65)
            val nx = (lx + .5) / w
            val ny = (ly + .5) / h
            if (bright) {
                brightCount++
                bl = minOf(bl, lx); br = maxOf(br, lx)
                bt = minOf(bt, ly); bb = maxOf(bb, ly)
                if (kotlin.math.abs(nx - .5) <= .16 && kotlin.math.abs(ny - .5) <= .16) coreBright++
            }
            bright
        }
        if (brightCount > area * .65f || coreBright > coreCount / 2) return null
        val bw = br - bl + 1
        val bh = bb - bt + 1
        if (br >= bl && bb >= bt && bw in 12..36 && bh in 12..36 && coreBright <= coreCount / 4 &&
            matchesOutlineEdge(bw, bh, { x, y -> grid[(bt + y) * w + bl + x] }, minIoU = .36f)) {
            return expectedBox
        }
        // Fallback to exact expectedBox coords if a bright bubble/effect inflated (bl..br, bt..bb).
        val exL = (expectedBox.left - l).coerceIn(0, w - 1)
        val exT = (expectedBox.top - t).coerceIn(0, h - 1)
        val exW = (expectedBox.right - expectedBox.left).coerceIn(1, w - exL)
        val exH = (expectedBox.bottom - expectedBox.top).coerceIn(1, h - exT)
        if (exW in 12..36 && exH in 12..36 &&
            matchesOutlineEdge(
                exW, exH,
                { x, y -> grid[(exT + y) * w + exL + x] },
                minIoU = .34f, minPrecision = .42f, minRecall = .34f,
            )) {
            return expectedBox
        }
        return null
    }

    private fun findOutlineShape(pixels: IntArray, width: Int, height: Int, color: (Int) -> Boolean): GoWorkflowPolicy.Box? =
        findShape(pixels, width, height, outline = true, colorOverride = color)

    private fun findShape(
        pixels: IntArray,
        width: Int,
        height: Int,
        outline: Boolean,
        colorOverride: ((Int) -> Boolean)? = null,
    ): GoWorkflowPolicy.Box? {
        if (width != GoButtonMatcher.WORK_WIDTH || height !in 400..900 || pixels.size != width * height) return null
        val x0 = (width * LEFT).roundToInt()
        val y0 = (height * TOP).roundToInt()
        val rw = width - x0
        val rh = (height * BOTTOM).roundToInt() - y0
        val color = colorOverride ?: if (outline) ::white else ::yellow
        val mask = BooleanArray(rw * rh) { i -> color(pixels[(y0 + i / rw) * width + x0 + i % rw]) }
        val queue = IntArray(mask.size)
        var match: GoWorkflowPolicy.Box? = null
        for (start in mask.indices) {
            if (!mask[start]) continue
            mask[start] = false
            queue[0] = start
            var read = 0
            var count = 1
            var l = rw; var r = 0; var t = rh; var b = 0
            fun visit(index: Int) {
                if (mask[index]) { mask[index] = false; queue[count++] = index }
            }
            while (read < count) {
                val i = queue[read++]
                val x = i % rw; val y = i / rw
                l = minOf(l, x); r = maxOf(r, x); t = minOf(t, y); b = maxOf(b, y)
                if (x > 0) visit(i - 1)
                if (x + 1 < rw) visit(i + 1)
                if (y > 0) visit(i - rw)
                if (y + 1 < rh) visit(i + rw)
                if (outline) {
                    if (x > 0 && y > 0) visit(i - rw - 1)
                    if (x + 1 < rw && y > 0) visit(i - rw + 1)
                    if (x > 0 && y + 1 < rh) visit(i + rw - 1)
                    if (x + 1 < rw && y + 1 < rh) visit(i + rw + 1)
                }
            }
            val w = r - l + 1
            val h = b - t + 1
            val fill = count.toFloat() / (w * h)
            val minSide = if (outline) 12 else 8
            if (w !in minSide..36 || h !in minSide..36 || w.toFloat() / h !in .75f..1.35f ||
                fill !in (if (outline) .10f.. .55f else .30f.. .67f)) continue
            if (outline && color(pixels[(y0 + (t + b) / 2) * width + x0 + (l + r) / 2])) continue
            val starShape = if (outline) {
                matchesOutlineEdge(w, h, { x, y -> color(pixels[(y0 + t + y) * width + x0 + l + x]) })
            } else {
                masks.any { points ->
                    var intersection = 0
                    var union = 0
                    for (y in t..b) for (x in l..r) {
                        val actual = color(pixels[(y0 + y) * width + x0 + x])
                        val nx = (x - l + .5) / w
                        val ny = (y - t + .5) / h
                        val expected = inside(nx, ny, points)
                        if (actual && expected) intersection++
                        if (actual || expected) union++
                    }
                    intersection >= union * .68f
                }
            }
            if (starShape) {
                if (match != null) return null
                match = GoWorkflowPolicy.Box(x0 + l, y0 + t, x0 + r + 1, y0 + b + 1)
            }
        }
        return match
    }
}
