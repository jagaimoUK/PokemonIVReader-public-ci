package com.example.pokemonivreader

import android.graphics.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Reads positive status-badge evidence in the BOX card below its CP label. */
internal object BoxStatusBadge {
    fun detect(
        slotLeft: Int,
        slotRight: Int,
        cpCenterY: Int,
        visibleGrid: Rect,
        obscured: List<Rect>,
        pixel: (Int, Int) -> Int,
    ): Set<BoxSlotStatus> =
        detectWithReason(slotLeft, slotRight, cpCenterY, visibleGrid, obscured, pixel).evidence

    enum class Reason { TOO_NARROW, CLIPPED, OBSCURED, NO_COLOR, SHAPE_REJECTED, DETECTED }
    data class Detection(
        val evidence: Set<BoxSlotStatus>,
        val reason: Reason,
        val shadowScore: Double? = null,
        val purifiedScore: Double? = null,
        val engine: String = "geometry",
    )

    // Prefer the real-shape matcher; preserve the former conservative path if the
    // native library cannot load. No additional frame or individual action.
    fun detectWithReason(
        slotLeft: Int,
        slotRight: Int,
        cpCenterY: Int,
        visibleGrid: Rect,
        obscured: List<Rect>,
        pixel: (Int, Int) -> Int,
    ): Detection {
        val width = slotRight - slotLeft
        if (width < 60) return Detection(emptySet(), Reason.TOO_NARROW)
        // Preserve the old visibility/occlusion guard; the additional search
        // margin is clipped to the visible grid, never to an adjacent slot.
        val guarded = Rect(
            slotLeft + (.14f * width).roundToInt(), cpCenterY + (.36f * width).roundToInt(),
            slotLeft + (.43f * width).roundToInt(), cpCenterY + (.68f * width).roundToInt(),
        )
        if (!visibleGrid.contains(guarded)) return Detection(emptySet(), Reason.CLIPPED)
        if (obscured.any { Rect.intersects(it, guarded) }) return Detection(emptySet(), Reason.OBSCURED)
        val area = Rect(
            slotLeft, cpCenterY + (.34f * width).roundToInt(),
            slotLeft + (.53f * width).roundToInt(), cpCenterY + (.80f * width).roundToInt(),
        )
        if (!area.intersect(visibleGrid)) return Detection(emptySet(), Reason.CLIPPED)
        val shadow = ByteArray(area.width() * area.height())
        val purified = ByteArray(shadow.size)
        for (i in shadow.indices) {
            val color = pixel(area.left + i % area.width(), area.top + i / area.width())
            if (isLavender(color)) shadow[i] = -1
            if (isLightCyan(color)) purified[i] = -1
        }
        if (shadow.none { it != 0.toByte() } && purified.none { it != 0.toByte() })
            return Detection(emptySet(), Reason.NO_COLOR)
        val blocked = obscured.mapNotNull { overlay ->
            val overlap = Rect(overlay)
            if (!overlap.intersect(area)) null else overlap.apply { offset(-area.left, -area.top) }
        }
        val scores = BoxBadgeTemplateMatcher.score(shadow, purified, area.width(), area.height(), width, blocked)
        if (scores == null) {
            val legacy = detectLegacy(slotLeft, slotRight, cpCenterY, visibleGrid, obscured, pixel)
            return legacy.copy(engine = "legacy_native_unavailable")
        }
        val evidence = buildSet {
            if (scores.shadow >= BoxBadgeTemplateMatcher.MIN_SCORE) add(BoxSlotStatus.SHADOW)
            if (scores.purified >= BoxBadgeTemplateMatcher.MIN_SCORE) add(BoxSlotStatus.PURIFIED)
        }
        return Detection(evidence, if (evidence.isEmpty()) Reason.SHAPE_REJECTED else Reason.DETECTED,
            scores.shadow, scores.purified, "opencv")
    }

    internal fun detectLegacy(
        slotLeft: Int,
        slotRight: Int,
        cpCenterY: Int,
        visibleGrid: Rect,
        obscured: List<Rect>,
        pixel: (Int, Int) -> Int,
    ): Detection {
        val width = slotRight - slotLeft
        if (width < 60) return Detection(emptySet(), Reason.TOO_NARROW)
        val area = Rect(
            slotLeft + (.14f * width).roundToInt(), cpCenterY + (.36f * width).roundToInt(),
            slotLeft + (.43f * width).roundToInt(), cpCenterY + (.68f * width).roundToInt(),
        )
        if (!visibleGrid.contains(area)) return Detection(emptySet(), Reason.CLIPPED)
        if (obscured.any { Rect.intersects(it, area) }) return Detection(emptySet(), Reason.OBSCURED)

        val areaWidth = area.width()
        val pixels = IntArray(areaWidth * area.height()) { index ->
            pixel(area.left + index % areaWidth, area.top + index / areaWidth)
        }
        val lavender = colorMask(pixels, areaWidth, ::isLavender)
        val cyan = colorMask(pixels, areaWidth, ::isLightCyan)
        val localSlotLeft = slotLeft - area.left
        val localCpCenterY = cpCenterY - area.top
        val evidence = buildSet {
            if (lavender != null && isFlame(lavender, width, localSlotLeft, localCpCenterY)) {
                add(BoxSlotStatus.SHADOW)
            }
            if (cyan != null && isPurifiedStar(cyan, pixels, areaWidth, width, localSlotLeft, localCpCenterY)) {
                add(BoxSlotStatus.PURIFIED)
            }
        }
        val reason = when {
            evidence.isNotEmpty() -> Reason.DETECTED
            lavender == null && cyan == null -> Reason.NO_COLOR
            else -> Reason.SHAPE_REJECTED
        }
        return Detection(evidence, reason)
    }

    private data class ColorMask(
        val bounds: Rect,
        val rowCounts: IntArray,
    )

    private inline fun colorMask(pixels: IntArray, stride: Int, matches: (Int) -> Boolean): ColorMask? {
        val height = pixels.size / stride
        val counts = IntArray(height)
        var left = stride
        var right = -1
        for (index in pixels.indices) {
            if (!matches(pixels[index])) continue
            val x = index % stride
            counts[index / stride]++
            left = minOf(left, x)
            right = maxOf(right, x)
        }
        if (right < left) return null
        val top = counts.indexOfFirst { it > 0 }
        val bottom = counts.indexOfLast { it > 0 } + 1
        return ColorMask(Rect(left, top, right + 1, bottom), counts)
    }

    private fun isFlame(mask: ColorMask, width: Int, slotLeft: Int, cpCenterY: Int): Boolean {
        val counts = mask.rowCounts
        val bounds = mask.bounds
        val left = bounds.left
        val right = bounds.right - 1
        val first = bounds.top
        val last = bounds.bottom - 1
        val badgeWidth = right - left + 1
        val badgeHeight = last - first + 1
        if (badgeWidth.toFloat() / width !in .10f..19f ||
            badgeHeight.toFloat() / width !in .12f..22f ||
            ((left + right) / 2f - slotLeft) / width !in .22f..35f ||
            ((first + last) / 2f - cpCenterY) / width !in .45f..58f
        ) return false

        val density = counts.sum().toFloat() / (badgeWidth * badgeHeight)
        val quarter = badgeHeight / 4
        val tip = (first until first + quarter).maxOf { counts[it] }
        val body = (first + quarter..last - quarter).maxOf { counts[it] }
        val base = (last - quarter + 1..last).maxOf { counts[it] }
        val solidCenter = (first..last).all { counts[it] > 0 }
        return solidCenter && density in .32f..77f &&
            tip <= body * .75f && base <= body * .90f && body >= badgeWidth * .55f
    }

    private fun isPurifiedStar(
        mask: ColorMask,
        pixels: IntArray,
        stride: Int,
        slotWidth: Int,
        slotLeft: Int,
        cpCenterY: Int,
    ): Boolean {
        val bounds = mask.bounds
        val width = bounds.width()
        val height = bounds.height()
        val centerX = (bounds.left + bounds.right - 1) / 2f
        val centerY = (bounds.top + bounds.bottom - 1) / 2f
        if (width.toFloat() / slotWidth !in .14f..23f ||
            height.toFloat() / slotWidth !in .14f..24f ||
            width.toFloat() / height !in .79f..1.26f ||
            (centerX - slotLeft) / slotWidth !in .22f..35f ||
            (centerY - cpCenterY) / slotWidth !in .45f..58f ||
            mask.rowCounts.sum().toFloat() / (width * height) !in .12f..55f
        ) return false

        // The center is light and almost neutral, surrounded by long
        // horizontal/vertical rays and four shorter diagonal rays.
        fun at(angle: Double, radius: Double): Int {
            val x = (centerX + cos(angle) * radius * (width - 1) / 2).roundToInt()
            val y = (centerY + sin(angle) * radius * (height - 1) / 2).roundToInt()
            return pixels[y * stride + x]
        }

        if (!isNearWhite(at(0.0, 0.0))) return false
        // A fraction of a pixel of rounding can put a probe on the border.
        if ((0 until 8).count { isNearWhite(at(it * PI / 4, .10)) } < 6) return false
        for (ray in 0 until 8) {
            val angle = ray * PI / 4
            if (!isLightCyan(at(angle, .44))) return false
            if (ray % 2 == 0) {
                if (!isLightCyan(at(angle, .82))) return false
            } else {
                if (!isLightCyan(at(angle, .57)) || isLightCyan(at(angle, .92))) return false
            }
        }
        // Broad glows and filled discs also hit all eight rays.
        return (0 until 8).count { gap -> !isLightCyan(at((gap + .5) * PI / 4, .72)) } >= 6
    }

    private fun isLightCyan(argb: Int): Boolean {
        val r = argb ushr 16 and 255
        val g = argb ushr 8 and 255
        val b = argb and 255
        return r in 75..216 && g >= 170 && b >= 205 &&
            g - r in 16..125 && b - g in -12..62
    }

    private fun isNearWhite(argb: Int): Boolean {
        val r = argb ushr 16 and 255
        val g = argb ushr 8 and 255
        val b = argb and 255
        return minOf(r, g, b) >= 220 && maxOf(r, g, b) - minOf(r, g, b) <= 28
    }

    // Measured fill RGB (201, 153, 235). Keep all three channels close so a
    // bluish aura or a darker purple sprite patch is insufficient.
    private fun isLavender(argb: Int): Boolean =
        abs((argb ushr 16 and 255) - 201) <= 12 &&
            abs((argb ushr 8 and 255) - 153) <= 12 &&
            abs((argb and 255) - 235) <= 12
}
