package com.example.pokemonivreader

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.roundToInt

/** Recognizes the lavender flame badge in the BOX card, below the CP label. */
internal object BoxShadowBadge {
    fun detect(
        slotLeft: Int,
        slotRight: Int,
        cpCenterY: Int,
        visibleGrid: Rect,
        obscured: List<Rect>,
        pixel: (Int, Int) -> Int,
    ): Set<BoxSlotStatus> {
        val width = slotRight - slotLeft
        if (width < 60) return emptySet()
        val area = Rect(
            slotLeft + (.14f * width).roundToInt(), cpCenterY + (.36f * width).roundToInt(),
            slotLeft + (.43f * width).roundToInt(), cpCenterY + (.68f * width).roundToInt(),
        )
        if (!visibleGrid.contains(area) || obscured.any { Rect.intersects(it, area) }) return emptySet()

        val counts = IntArray(area.height())
        var left = area.right
        var right = area.left - 1
        for (y in area.top until area.bottom) {
            for (x in area.left until area.right) {
                if (!isLavender(pixel(x, y))) continue
                counts[y - area.top]++
                left = minOf(left, x)
                right = maxOf(right, x)
            }
        }
        val first = counts.indexOfFirst { it > 0 }
        if (first < 0) return emptySet()
        val last = counts.indexOfLast { it > 0 }
        val badgeWidth = right - left + 1
        val badgeHeight = last - first + 1
        if (badgeWidth.toFloat() / width !in .10f..19f ||
            badgeHeight.toFloat() / width !in .12f..22f ||
            ((left + right) / 2f - slotLeft) / width !in .22f..35f ||
            ((first + last) / 2f + area.top - cpCenterY) / width !in .45f..58f
        ) return emptySet()

        val density = counts.sum().toFloat() / (badgeWidth * badgeHeight)
        val quarter = badgeHeight / 4
        val tip = (first until first + quarter).maxOf { counts[it] }
        val body = (first + quarter..last - quarter).maxOf { counts[it] }
        val base = (last - quarter + 1..last).maxOf { counts[it] }
        val solidCenter = (first..last).all { counts[it] > 0 }
        if (!solidCenter || density !in .32f..77f ||
            tip > body * .75f || base > body * .90f || body < badgeWidth * .55f
        ) return emptySet()
        return setOf(BoxSlotStatus.SHADOW)
    }

    // Measured fill RGB (201, 153, 235). Keep all three channels close so a
    // bluish aura or a darker purple sprite patch is insufficient.
    private fun isLavender(argb: Int): Boolean =
        abs((argb ushr 16 and 255) - 201) <= 12 &&
            abs((argb ushr 8 and 255) - 153) <= 12 &&
            abs((argb and 255) - 235) <= 12
}
