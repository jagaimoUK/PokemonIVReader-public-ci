package com.example.pokemonivreader

import android.graphics.Rect
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Find the solid pale-green background on both sides of a selected BOX card.
 * Skip the middle of the card, where green Pokémon sprites and icons can appear. */
internal object BoxGridSelection {
    private val bulkTagWithCount = Regex("(?:^|\\s)(?:tag|タグ)\\s*\\(\\s*[0-9]+\\s*\\)$", RegexOption.IGNORE_CASE)
    private val bulkTagWord = Regex("^(?:tag|タグ)$", RegexOption.IGNORE_CASE)
    private val bulkCountOnly = Regex("^\\(\\s*[0-9]+\\s*\\)$")
    data class Slot(
        val tap: Pair<Float, Float>,
        val left: List<Pair<Int, Int>>,
        val right: List<Pair<Int, Int>>,
        val label: Rect,
    )
    data class Grid(val width: Int, val height: Int, val slots: List<Slot>)
    data class Marked(val grid: Grid, val points: List<Pair<Float, Float>>, val labelInk: Set<Pair<Int, Int>>)

    fun grid(width: Int, height: Int, bounds: Rect, rows: List<BoxGridCpReader.BoxRow>): Grid {
        val columnWidth = bounds.width() / 3f
        val slots = rows.flatMapIndexed { index, row ->
            val top = bounds.top + row.centerY
            val rowGap = rows.getOrNull(index + 1)?.let { it.centerY - row.centerY }?.toFloat()
                ?: columnWidth
            val depth = minOf(rowGap * .55f, columnWidth * .56f)
            row.cps.mapIndexedNotNull { column, cp ->
                if (cp == null || depth < 16 || top < bounds.top || top + depth >= bounds.bottom)
                    return@mapIndexedNotNull null
                val x = bounds.left + columnWidth * column
                fun edge(fractions: List<Float>) = fractions.flatMap { fx ->
                    listOf(.34f, .57f, .81f).map { fy ->
                        (x + columnWidth * fx).roundToInt() to (top + depth * fy).roundToInt()
                    }
                }
                val labelRadius = (columnWidth * .09f).roundToInt()
                val label = Rect((x + columnWidth * .13f).toInt(), (top - labelRadius).coerceAtLeast(bounds.top),
                    (x + columnWidth * .87f).toInt(), (top + labelRadius).coerceAtMost(bounds.bottom))
                Slot(x + columnWidth * .5f to top + depth * .58f,
                    edge(listOf(.16f, .24f)), edge(listOf(.76f, .84f)), label)
            }
        }
        return Grid(width, height, slots)
    }

    fun hasSelectionBar(
        lines: List<BoxGridCpReader.RecognizedLine>,
        width: Int,
        height: Int,
    ): Boolean {
        if (width <= 0 || height <= 0 || lines.isEmpty()) return false
        val minTop = (height * 0.70f).roundToInt()
        val maxLineHeight = (height * 0.12f).roundToInt().coerceAtLeast(24)
        val bottomLines = lines.filter { line ->
            line.top >= minTop && line.bottom <= height &&
                line.left >= 0 && line.right <= width &&
                line.height <= maxLineHeight
        }
        if (bottomLines.isEmpty()) return false
        val normalized = bottomLines.map { line ->
            line to Normalizer.normalize(line.text, Normalizer.Form.NFKC).trim()
        }
        if (normalized.any { (_, text) -> bulkTagWithCount.containsMatchIn(text) }) return true
        val tagWords = normalized.filter { (_, text) -> bulkTagWord.matches(text) }
        val counts = normalized.filter { (_, text) -> bulkCountOnly.matches(text) }
        return tagWords.any { (tag, _) ->
            counts.any { (count, _) ->
                val rowHeight = maxOf(tag.height, count.height)
                val maxGap = maxOf(rowHeight * 2, (width * 0.15f).roundToInt())
                abs(count.centerY - tag.centerY) <= rowHeight &&
                    count.left - tag.right in -rowHeight / 3..maxGap
            }
        }
    }

    fun detectMarked(
        grid: Grid,
        lines: List<BoxGridCpReader.RecognizedLine>,
        pixel: (Int, Int) -> Int,
    ): Marked? {
        if (!hasSelectionBar(lines, grid.width, grid.height)) return null
        val points = marked(grid, pixel).takeIf { it.isNotEmpty() } ?: return null
        return Marked(grid, points, labelInk(grid, pixel))
    }

    fun marked(grid: Grid, pixel: (Int, Int) -> Int): List<Pair<Float, Float>> =
        grid.slots.mapNotNull { slot ->
            fun greenSamples(side: List<Pair<Int, Int>>) =
                side.map { (x, y) -> pixel(x, y) }.filter(::paleGreen)
            val left = greenSamples(slot.left)
            val right = greenSamples(slot.right)
            if (left.size < 5 || right.size < 5) return@mapNotNull null
            val colors = left + right
            val flat = listOf(16, 8, 0).all { shift ->
                val values = colors.map { it ushr shift and 255 }
                values.max() - values.min() <= 18
            }
            slot.tap.takeIf { flat }
        }

    /** A pale highlight changes the background, while the CP text stays at the same grid position. */
    fun labelInk(grid: Grid, pixel: (Int, Int) -> Int): Set<Pair<Int, Int>> = buildSet {
        val step = (grid.width / 360).coerceAtLeast(1)
        for (slot in grid.slots) {
            val box = slot.label
            for (y in box.top until box.bottom step step) for (x in box.left until box.right step step) {
                val value = pixel(x, y)
                if (maxOf(value ushr 16 and 255, value ushr 8 and 255, value and 255) < 150) add(x to y)
            }
        }
    }

    fun stillSameGrid(expected: Set<Pair<Int, Int>>, current: Set<Pair<Int, Int>>): Boolean {
        val shared = expected.count { it in current }
        return shared >= 12 && shared * 4 >= maxOf(expected.size, current.size) * 3
    }

    private fun paleGreen(pixel: Int): Boolean {
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        return r >= 110 && g >= 155 && b >= 100 && g - r in 12..85 && g - b in 5..78
    }
}
