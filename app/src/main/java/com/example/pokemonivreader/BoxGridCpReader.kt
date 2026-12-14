package com.example.pokemonivreader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.example.pokemonivreader.overlayqueue.GoResultCardDetector
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Extracts 3-column CP grids from Pokémon GO's storage box screen and merges
 * overlapping rows across vertical scrolls without duplicating individuals.
 */
internal object BoxGridCpReader {
    data class CpElement(val cp: Int, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    data class RecognizedLine(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val parts: List<RecognizedLine> = emptyList(),
    ) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        val height: Int get() = (bottom - top).coerceAtLeast(1)
    }

    enum class Occupancy { OCCUPIED, EMPTY, UNKNOWN }

    data class BoxRow(
        val cps: List<Int?>,
        val centerY: Int,
        val occupiedCount: Int = cps.indexOfLast { it != null } + 1,
        val occupancy: List<Occupancy>? = null,
        // True only for a neighboring row inferred without a CP label.
        val inferredEdge: Boolean = false,
    ) {
        fun knownOccupied(column: Int): Boolean =
            cps.getOrNull(column) != null || occupancy?.getOrNull(column) == Occupancy.OCCUPIED

        fun hasEmptySuffix(): Boolean = occupiedCount in 1..2 &&
            (occupiedCount..2).all { occupancy?.getOrNull(it) == Occupancy.EMPTY }

        fun setCp(column: Int, cp: Int?): BoxRow {
            if (column !in 0..2) return this
            return copy(
                cps = List(3) { if (it == column) cp else cps.getOrNull(it) },
                occupiedCount = if (cp != null) maxOf(occupiedCount, column + 1) else occupiedCount,
                occupancy = occupancy?.mapIndexed { i, value ->
                    if (i == column && cp != null) Occupancy.OCCUPIED else value
                },
            )
        }

        fun fill(column: Int, cp: Int): BoxRow {
            if (cps.getOrNull(column) != null) return this
            return setCp(column, cp)
        }
    }

    data class Slot(val row: Int, val column: Int)

    fun missingSlots(rows: List<BoxRow>): Set<Slot> = buildSet {
        rows.forEachIndexed { row, value ->
            // Earlier rows are packed. On the trailing row an uncertain slot is
            // recoverable only if a card is visible there or further right.
            val count = if (row < rows.lastIndex) 3 else if (value.occupancy == null) value.occupiedCount
                else (0..2).lastOrNull(value::knownOccupied)?.plus(1) ?: 0
            for (column in 0 until count) {
                if (value.cps.getOrNull(column) == null) add(Slot(row, column))
            }
        }
    }

    data class PageSnapshot(
        val pageIndex: Int,
        val rawRows: List<List<Int?>>,
        val overlapRows: Int,
        val skippedHeadRows: Int,
        val addedRows: Int,
        val note: String = "",
    )

    private val cpPattern = Regex("(?:CP|ＣＰ)\\s*[:：]?\\s*([0-9０-９]{1,5})(?![0-9０-９])", RegexOption.IGNORE_CASE)
    private val cpSpanPattern = Regex("CP\\s*:?\\s*(?:[0-9]{1,5}(?![0-9]))?", RegexOption.IGNORE_CASE)
    private val cpLabelOnlyPattern = Regex("^(?:CP|ＣＰ)\\s*[:：]?$", RegexOption.IGNORE_CASE)
    private val digitsOnlyPattern = Regex("^([0-9０-９]{1,5})$")

    private val recognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }

    fun parseCpText(raw: String): Int? {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val match = cpPattern.find(normalized) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 10..99999 }
    }

    private fun parseDigitsOnly(raw: String): Int? {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()
        val match = digitsOnlyPattern.matchEntire(normalized) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 10..99999 }
    }

    private fun normalized(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)

    private fun RecognizedLine.leaves(): List<RecognizedLine> =
        if (parts.isEmpty()) listOf(this) else parts.flatMap { it.leaves() }

    fun cpSpanCount(line: RecognizedLine): Int = cpSpanPattern.findAll(normalized(line.text)).count()

    /** Resolve each CP span to its own OCR boxes before applying the learned grid bounds. */
    fun positionCpLines(lines: List<RecognizedLine>): List<RecognizedLine> = lines.flatMap(::positionCpLine)

    fun linesInGrid(positioned: List<RecognizedLine>, bounds: Rect): List<RecognizedLine> =
        positioned.mapNotNull { line ->
            if (!bounds.contains(line.centerX, line.centerY)) null
            else line.copy(left = line.left - bounds.left, right = line.right - bounds.left,
                top = line.top - bounds.top, bottom = line.bottom - bounds.top, parts = emptyList())
        }

    private fun positionCpLine(line: RecognizedLine): List<RecognizedLine> {
        val content = normalized(line.text).trim()
        if (digitsOnlyPattern.matches(content)) return listOf(line)
        val spans = cpSpanPattern.findAll(content).toList()
        if (spans.isEmpty()) return emptyList()
        val atoms = line.leaves()
        val glyphs = atoms.flatMap { part ->
            normalized(part.text).filterNot(Char::isWhitespace).map { it to part }
        }
        if (glyphs.map { it.first }.joinToString("") != content.filterNot(Char::isWhitespace)) {
            // A line box is sufficient only when its entire text belongs to one CP.
            return if (cpPattern.matches(content) || cpLabelOnlyPattern.matches(content)) listOf(line) else emptyList()
        }
        val offsets = IntArray(content.length + 1)
        content.forEachIndexed { index, char -> offsets[index + 1] = offsets[index] + if (char.isWhitespace()) 0 else 1 }
        return spans.mapNotNull { span ->
            val text = span.value.trimEnd()
            if (cpLabelOnlyPattern.matches(text) && spans.size == 1 && !cpLabelOnlyPattern.matches(content)) {
                return@mapNotNull null
            }
            val start = offsets[span.range.first]
            val end = offsets[span.range.first + text.length]
            val boxes = glyphs.subList(start, end).map { it.second }
            // Without symbol boxes, two CPs can share a single element box. Its location is ambiguous.
            val leftShared = boxes.first() === glyphs.getOrNull(start - 1)?.second &&
                (spans.size > 1 || glyphs.getOrNull(start - 1)?.first?.isLetterOrDigit() == true)
            val rightShared = boxes.last() === glyphs.getOrNull(end)?.second &&
                (spans.size > 1 || glyphs.getOrNull(end)?.first?.isLetterOrDigit() == true)
            if (leftShared || rightShared) {
                return@mapNotNull null
            }
            if (boxes.zipWithNext().any { (left, right) ->
                    right.left - left.right > 2 * maxOf(left.height, right.height)
                }) return@mapNotNull null
            RecognizedLine(text, boxes.minOf { it.left }, boxes.minOf { it.top },
                boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
        }
    }

    // Half-open columns share their pixel boundaries with the crops used for partial OCR.
    internal fun columnEdge(column: Int, width: Int): Int = (width * column + 2) / 3

    internal fun columnAt(x: Int, width: Int): Int? = when {
        x !in 0 until width -> null
        x < columnEdge(1, width) -> 0
        x < columnEdge(2, width) -> 1
        else -> 2
    }

    /**
     * Converts ML Kit lines into CP elements, also pairing standalone "CP" labels with
     * an immediately adjacent numeric line when the font size splits them into two lines.
     */
    fun extractElementsFromLines(
        rawLines: List<RecognizedLine>,
        gridWidth: Int,
        gridHeight: Int,
        singleSlotCrop: Boolean = false,
    ): List<CpElement> {
        val lines = positionCpLines(rawLines)
        if (lines.isEmpty() || gridWidth <= 0 || gridHeight <= 0) return emptyList()
        val consumed = BooleanArray(lines.size)
        val elements = mutableListOf<CpElement>()
        for (i in lines.indices) {
            val cp = parseCpText(lines[i].text) ?: continue
            consumed[i] = true
            val l = lines[i]
            elements.add(CpElement(cp, l.left, l.top, l.right, l.bottom))
        }
        val maxColGap = (gridWidth / 3f) * 0.65f
        for (i in lines.indices) {
            if (consumed[i]) continue
            val normalizedLabel = Normalizer.normalize(lines[i].text, Normalizer.Form.NFKC).trim()
            if (!cpLabelOnlyPattern.matches(normalizedLabel)) continue
            val label = lines[i]
            val maxYDiff = (label.height * 1.4f).roundToInt().coerceAtLeast(24)
            var bestIdx = -1
            var bestScore = Int.MAX_VALUE
            var bestCp = 0
            var matchingDigits = 0
            for (j in lines.indices) {
                if (consumed[j] || i == j) continue
                val num = lines[j]
                val cp = parseDigitsOnly(num.text) ?: continue
                // Recovery already crops to one verified grid slot. Do not subdivide it into
                // three imaginary slots when ML Kit reports the label and digits separately.
                if (!singleSlotCrop &&
                    columnAt(label.centerX, gridWidth) != columnAt(num.centerX, gridWidth)) continue
                val yDiff = abs(num.centerY - label.centerY)
                if (yDiff > maxYDiff) continue
                val xGap = num.left - label.right
                if (xGap < -label.height || xGap > maxColGap) continue
                matchingDigits++
                val score = yDiff * 2 + abs(maxOf(0, xGap))
                if (score < bestScore) {
                    bestScore = score
                    bestIdx = j
                    bestCp = cp
                }
            }
            if (bestIdx >= 0 && (!singleSlotCrop || matchingDigits == 1)) {
                consumed[i] = true
                consumed[bestIdx] = true
                val num = lines[bestIdx]
                elements.add(
                    CpElement(
                        bestCp,
                        minOf(label.left, num.left),
                        minOf(label.top, num.top),
                        maxOf(label.right, num.right),
                        maxOf(label.bottom, num.bottom),
                    )
                )
            }
        }
        return elements
    }

    fun extractRowsFromElements(
        elements: List<CpElement>,
        gridWidth: Int,
        gridHeight: Int,
    ): List<BoxRow> {
        if (elements.isEmpty() || gridWidth <= 0 || gridHeight <= 0) return emptyList()
        val rowThreshold = (gridHeight * 0.085f).roundToInt().coerceAtLeast(24)
        val sorted = elements.sortedBy { it.centerY }
        val groups = mutableListOf<MutableList<CpElement>>()
        for (el in sorted) {
            val currentGroup = groups.lastOrNull()
            if (currentGroup != null && abs(el.centerY - currentGroup.first().centerY) <= rowThreshold) {
                currentGroup.add(el)
            } else {
                groups.add(mutableListOf(el))
            }
        }
        return groups.mapNotNull { group ->
            val byColumn = group.mapNotNull { element ->
                columnAt(element.centerX, gridWidth)?.let { it to element }
            }.groupBy({ it.first }, { it.second })
            if (byColumn.isEmpty()) return@mapNotNull null
            val cps = List(3) { column -> byColumn[column]?.map { it.cp }?.distinct()?.singleOrNull() }
            BoxRow(cps, byColumn.values.flatten().map { it.centerY }.average().roundToInt(),
                occupiedCount = byColumn.keys.max() + 1,
                occupancy = List(3) { if (it in byColumn) Occupancy.OCCUPIED else Occupancy.UNKNOWN })
        }
    }

    /**
     * A visible CP label or sprite can establish an occupied slot even when no digits were read.
     * Use the same grid image and sample the sprite area away from the CP text.
     */
    fun withOccupiedSlots(
        rows: List<BoxRow>,
        lines: List<RecognizedLine>,
        width: Int,
        height: Int,
        obscured: List<Rect> = emptyList(),
        bottomButtonZoneY: Int = Int.MAX_VALUE,
        pixel: (Int, Int) -> Int,
    ): List<BoxRow> {
        if (width < 30 || height < 30) return rows
        val columnWidth = width / 3f
        val labelRadius = (columnWidth * .12f).roundToInt().coerceAtLeast(3)
        val anchors = rows.toMutableList()
        for (line in lines) {
            val label = Normalizer.normalize(line.text, Normalizer.Form.NFKC).trim()
            if (!cpLabelOnlyPattern.matches(label)) continue
            val column = columnAt(line.centerX, width) ?: continue
            val index = anchors.indexOfFirst { abs(it.centerY - line.centerY) <= labelRadius }
            val row = anchors.getOrNull(index) ?: BoxRow(List(3) { null }, line.centerY)
            val updated = row.copy(
                occupiedCount = maxOf(row.occupiedCount, column + 1),
                occupancy = List(3) { if (it == column || row.knownOccupied(it)) Occupancy.OCCUPIED else Occupancy.UNKNOWN },
            )
            if (index < 0) anchors.add(updated) else anchors[index] = updated
        }
        // The learned grid can be narrower than the actual BOX. A lone CP label on
        // the sort button must not turn every real row interval into two slots.
        val numeric = rows.filter { it.cps.count { cp -> cp != null } >= 2 }.sortedBy { it.centerY }
        val intervals = numeric.zipWithNext { a, b -> b.centerY - a.centerY }
            .filter { it in (columnWidth * .45f).toInt()..(columnWidth * 1.5f).toInt() }
        val clusters = intervals.map { seed -> intervals.filter { abs(it - seed) <= labelRadius } }
        val best = clusters.maxByOrNull { it.size }
        val consensus = best?.takeIf { group ->
            group.size >= 2 && clusters.none { other ->
                other.size == group.size && abs(other.average() - group.average()) > labelRadius
            }
        }?.average()?.roundToInt()
        val sorted = anchors.sortedBy { it.centerY }.filterNot { row ->
            // Exclude only a lone label wedged too close to a corroborated CP row
            // in the control band. Never discard a numeric or original OCR row.
            consensus != null && row.centerY >= bottomButtonZoneY &&
                row.cps.all { it == null } && row.occupancy?.count { it == Occupancy.OCCUPIED } == 1 &&
                row.knownOccupied(2) && rows.none { it.centerY == row.centerY } &&
                numeric.any { abs(it.centerY - row.centerY) < consensus - labelRadius }
        }
        val gaps = sorted.zipWithNext { a, b -> b.centerY - a.centerY }
        // Keep the existing single-interval fallback for sparse pages (including
        // genuine covered rows). Only widen the range with independent support.
        val pitch = consensus ?: gaps.filter {
            it in (columnWidth * .45f).toInt()..(columnWidth * 1.15f).toInt()
        }.minOrNull()
        val candidates = sorted.toMutableList()
        if (pitch != null) {
            for ((index, gap) in gaps.withIndex()) {
                val steps = (gap.toFloat() / pitch).roundToInt()
                if (steps !in 2..5 || abs(gap - steps * pitch) > labelRadius) continue
                for (step in 1 until steps) {
                    candidates.add(BoxRow(List(3) { null }, sorted[index].centerY + step * pitch, 3))
                }
            }
        }
        fun imageOccupancy(y: Int, column: Int): Occupancy {
            val slotWidth = columnWidth
            val left = columnEdge(column, width)
            val right = columnEdge(column + 1, width)
            val labelTop = y - labelRadius
            val spriteTop = y + (slotWidth * .19f).roundToInt()
            val spriteBottom = y + (slotWidth * .49f).roundToInt()
            val hpBottom = y + minOf((slotWidth * .78f).roundToInt(), (pitch ?: Int.MAX_VALUE) - labelRadius)
            val bandBottom = maxOf(spriteBottom, hpBottom)
            if (labelTop < 0 || bandBottom >= height ||
                obscured.any { it.left < right && it.right > left && it.top < bandBottom && it.bottom > labelTop }) {
                return Occupancy.UNKNOWN
            }

            val startX = left + (slotWidth * .12f).toInt()
            val endX = right - (slotWidth * .12f).toInt() - 1
            val step = (slotWidth / 30).toInt().coerceAtLeast(1)
            val hpTop = y + (slotWidth * .43f).roundToInt()
            if (hasHpBar(startX, endX, hpTop, hpBottom, slotWidth, step, pixel)) return Occupancy.OCCUPIED

            // Measure structure against both sides of the slot. A lateral gradient
            // can differ from a single edge across the whole row without a sprite.
            var spriteHits = 0
            var spriteSamples = 0
            var backgroundOnly = true
            for (sy in labelTop..bandBottom step step) {
                val a = pixel(startX, sy)
                val b = pixel(endX, sy)
                // A clipped overlay spanning the slot can look flat internally.
                // Its edge must also agree with the surrounding BOX background.
                if (column > 0 &&
                    backgroundContrast(pixel(left - 1, sy), a, b, left - 1 - startX, endX - startX) > 32) {
                    backgroundOnly = false
                }
                if (column < 2 &&
                    backgroundContrast(pixel(right, sy), a, b, right - startX, endX - startX) > 32) {
                    backgroundOnly = false
                }
                for (sx in (startX + 1) until endX step step) {
                    val contrast = backgroundContrast(pixel(sx, sy), a, b, sx - startX, endX - startX)
                    if (contrast > 10) backgroundOnly = false
                    if (sy in spriteTop until spriteBottom &&
                        sx in (left + (slotWidth * .31f).toInt())..(left + (slotWidth * .69f).toInt())) {
                        if (contrast >= 46) spriteHits++
                        spriteSamples++
                    }
                }
            }
            return when {
                spriteHits >= 8 && spriteHits * 8 >= spriteSamples -> Occupancy.OCCUPIED
                backgroundOnly -> Occupancy.EMPTY
                else -> Occupancy.UNKNOWN
            }
        }

        fun evaluate(row: BoxRow): BoxRow {
            val evidence = List(3) { column ->
                if (row.knownOccupied(column)) Occupancy.OCCUPIED else imageOccupancy(row.centerY, column)
            }
            val occupied = evidence.indexOfLast { it != Occupancy.EMPTY } + 1
            return row.copy(occupiedCount = occupied, occupancy = evidence)
        }

        if (pitch != null && sorted.isNotEmpty()) {
            for (y in listOf(sorted.first().centerY - pitch, sorted.last().centerY + pitch)) {
                val neighbor = evaluate(BoxRow(List(3) { null }, y, inferredEdge = true))
                if (neighbor.occupancy?.contains(Occupancy.OCCUPIED) == true) candidates.add(neighbor)
            }
        }
        val anchoredCenters = sorted.mapTo(hashSetOf()) { it.centerY }
        return candidates.sortedBy { it.centerY }.mapNotNull { row ->
            val measured = evaluate(row)
            // Empty interpolated rows are not slots. Keep any observed label and
            // any unknown/obscured slot instead of risking a shift past a real card.
            measured.takeUnless {
                row.centerY !in anchoredCenters && measured.occupancy == List(3) { Occupancy.EMPTY }
            }
        }
    }

    private fun backgroundContrast(sample: Int, left: Int, right: Int, offset: Int, span: Int): Int {
        fun residual(shift: Int): Int {
            val a = left ushr shift and 255
            val b = right ushr shift and 255
            val expected = a + (b - a) * offset / span
            return abs((sample ushr shift and 255) - expected)
        }
        return maxOf(residual(16), residual(8), residual(0))
    }

    private fun hasHpBar(
        left: Int, right: Int, top: Int, bottom: Int, slotWidth: Float, step: Int,
        pixel: (Int, Int) -> Int,
    ): Boolean {
        var barHeight = 0
        val maxThickness = (slotWidth * .035f).roundToInt().coerceAtLeast(2)
        val minLength = (slotWidth * .18f).roundToInt()
        for (y in top until bottom) {
            var start = left
            var boundedRun = false
            for (x in left..right step step) {
                if (!GoResultCardDetector.isMintHpPixel(pixel(x, y))) {
                    if (start > left && x - start >= minLength) boundedRun = true
                    start = x + step
                }
            }
            if (boundedRun) barHeight++
            else {
                if (barHeight in 1..maxThickness) return true
                barHeight = 0
            }
        }
        return false
    }

    fun lastCardTapPoint(lastPageRows: List<BoxRow>, gridBounds: Rect): Pair<Float, Float>? {
        val lastRow = lastPageRows.lastOrNull() ?: return null
        return cardTapPoint(lastRow, lastRow.occupiedCount - 1, gridBounds)
    }

    fun cardTapPoint(row: BoxRow, column: Int, gridBounds: Rect): Pair<Float, Float>? {
        if (column !in 0 until row.occupiedCount || gridBounds.width() <= 0 || gridBounds.height() <= 20) return null
        val tapX = gridBounds.left + gridBounds.width() * ((column + 0.5f) / 3f)
        val cardOffset = (gridBounds.height() * 0.07f).coerceAtLeast(24f)
        val tapY = (gridBounds.top + row.centerY + cardOffset)
            .coerceIn(gridBounds.top + 10f, gridBounds.bottom - 10f)
        return tapX to tapY
    }

    fun recoverSlots(
        bitmap: Bitmap,
        gridLeft: Int,
        gridWidth: Int,
        gridHeight: Int,
        rows: List<BoxRow>,
        slots: Set<Slot>,
        report: (String) -> Unit = {},
        read: (Bitmap, (List<RecognizedLine>) -> Unit) -> Unit = ::readLines,
        done: (List<BoxRow>) -> Unit,
    ) {
        val updated = rows.toMutableList()
        val columnWidth = gridWidth / 3f
        val radius = (columnWidth * .115f).roundToInt().coerceAtLeast(12)
        val pending = slots.iterator()

        fun recoverNext() {
            if (!pending.hasNext()) {
                done(updated)
                return
            }
            val (rowIndex, column) = pending.next()
            val row = updated[rowIndex]
            val left = gridLeft + columnEdge(column, gridWidth)
            val right = gridLeft + columnEdge(column + 1, gridWidth)
            val top = (row.centerY - radius).coerceAtLeast(0)
            val bottom = (row.centerY + radius + 1).coerceAtMost(gridHeight)
            if (right <= left || bottom <= top) {
                recoverNext()
                return
            }
            val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
            fun readLabel(image: Bitmap, result: (Int?) -> Unit) {
                read(image) { lines ->
                    val values = extractElementsFromLines(lines, image.width, image.height, singleSlotCrop = true)
                        .filter { abs(it.centerY - image.height / 2) <= image.height * .35f }
                    result(values.singleOrNull()?.cp)
                }
            }
            fun finish(cp: Int?) {
                if (crop !== bitmap) crop.recycle()
                if (cp != null) {
                    updated[rowIndex] = row.fill(column, cp)
                }
                recoverNext()
            }
            val area = "row=$rowIndex col=${column + 1} crop=[$left,$top,$right,$bottom)"
            readLabel(crop) { cp ->
                report("$area partial=${cp != null}")
                if (cp != null) {
                    finish(cp)
                } else {
                    val adjusted = Bitmap.createBitmap(crop.width * 2, crop.height * 2, Bitmap.Config.ARGB_8888)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                            1.6f, 0f, 0f, 0f, -76.8f,
                            0f, 1.6f, 0f, 0f, -76.8f,
                            0f, 0f, 1.6f, 0f, -76.8f,
                            0f, 0f, 0f, 1f, 0f,
                        )))
                    }
                    Canvas(adjusted).drawBitmap(crop, null, Rect(0, 0, adjusted.width, adjusted.height), paint)
                    readLabel(adjusted) { enhanced ->
                        report("$area enhanced=${enhanced != null}")
                        adjusted.recycle()
                        finish(enhanced)
                    }
                }
            }
        }
        recoverNext()
    }

    fun readLines(bitmap: Bitmap, done: (List<RecognizedLine>) -> Unit) {
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val lines = mutableListOf<RecognizedLine>()
                for (block in visionText.textBlocks) {
                    for (line in block.lines) {
                        val box = line.boundingBox ?: continue
                        val parts = line.elements.mapNotNull { element ->
                            val bounds = element.boundingBox ?: return@mapNotNull null
                            val symbols = element.symbols.mapNotNull symbolBox@{ symbol ->
                                val glyph = symbol.boundingBox ?: return@symbolBox null
                                RecognizedLine(symbol.text, glyph.left, glyph.top, glyph.right, glyph.bottom)
                            }
                            val complete = normalized(symbols.joinToString("") { it.text }).filterNot(Char::isWhitespace) ==
                                normalized(element.text).filterNot(Char::isWhitespace)
                            RecognizedLine(element.text, bounds.left, bounds.top, bounds.right, bounds.bottom,
                                if (complete) symbols else emptyList())
                        }
                        lines.add(RecognizedLine(line.text, box.left, box.top, box.right, box.bottom, parts))
                    }
                }
                done(lines)
            }
            .addOnFailureListener {
                done(emptyList())
            }
    }

    fun readRows(gridBitmap: Bitmap, done: (List<BoxRow>) -> Unit) {
        val width = gridBitmap.width
        val height = gridBitmap.height
        readLines(gridBitmap) { lines ->
            val elements = extractElementsFromLines(lines, width, height)
            done(extractRowsFromElements(elements, width, height))
        }
    }

    internal class Collector {
        data class ConflictCorrection(val index: Int, val oldCp: Int, val newCp: Int)

        private val allRows = mutableListOf<BoxRow>()
        private var lastPage: List<BoxRow> = emptyList()
        var lastPageOffset: Int = 0
            private set
        private var readSlots: Set<Int> = emptySet()

        fun restore(cps: List<Int?>, protectedSlots: Set<Int> = emptySet()) {
            readSlots = protectedSlots.toSet()
            allRows.clear()
            allRows.addAll(cps.chunked(3).map { BoxRow(it, 0, it.size) })
            lastPage = emptyList()
            lastPageOffset = 0
        }

        fun fill(index: Int, cp: Int): Boolean {
            if (index < 0) return false
            val rowIndex = index / 3
            val column = index % 3
            val row = allRows.getOrNull(rowIndex) ?: return false
            if (row.cps.getOrNull(column) != null ||
                (rowIndex == allRows.lastIndex && column >= row.occupiedCount)) return false
            allRows[rowIndex] = row.fill(column, cp)
            return true
        }

        fun editCp(index: Int, cp: Int?): Boolean {
            if (index < 0 || index in readSlots) return false
            if (cp != null && cp !in 10..99999) return false
            val rowIndex = index / 3
            val column = index % 3
            val row = allRows.getOrNull(rowIndex) ?: return false
            if (rowIndex == allRows.lastIndex && column >= row.occupiedCount) return false
            allRows[rowIndex] = row.setCp(column, cp)
            return true
        }
        private val snapshots = mutableListOf<PageSnapshot>()

        private fun conflicts(a: BoxRow, b: BoxRow): Boolean =
            (0..2).any { c -> a.cps.getOrNull(c) != null && b.cps.getOrNull(c) != null && a.cps.getOrNull(c) != b.cps.getOrNull(c) }

        private fun matchedCount(a: BoxRow, b: BoxRow): Int =
            (0..2).count { c -> a.cps.getOrNull(c) != null && a.cps.getOrNull(c) == b.cps.getOrNull(c) }

        private fun nonNullCount(row: BoxRow): Int = row.cps.count { it != null }

        private fun rowsCompatible(a: BoxRow, b: BoxRow, multiRow: Boolean): Boolean {
            if (conflicts(a, b)) return false
            val matches = matchedCount(a, b)
            if (matches >= 2) return true
            if (matches == 1) {
                if (a.cps == b.cps && nonNullCount(a) == 1) return true
                if (multiRow) return true
            }
            return false
        }

        private fun canTrimTail(
            rowIndex: Int,
            incoming: BoxRow,
            hasRowOrPageAnchor: Boolean = false,
            allowOverrideOccupied: Boolean = false,
        ): Boolean {
            val old = allRows.getOrNull(rowIndex) ?: return false
            return rowIndex == allRows.lastIndex && incoming.hasEmptySuffix() &&
                (matchedCount(old, incoming) > 0 || hasRowOrPageAnchor) && !conflicts(old, incoming) &&
                incoming.occupiedCount < old.occupiedCount &&
                (incoming.occupiedCount until old.occupiedCount).none { column ->
                    old.cps.getOrNull(column) != null ||
                        (!allowOverrideOccupied && old.knownOccupied(column)) ||
                        rowIndex * 3 + column in readSlots
                }
        }

        fun canRepairEmptyTail(
            page: List<BoxRow>,
            offset: Int,
            allowOverrideOccupied: Boolean = false,
        ): Boolean =
            page.isNotEmpty() && canTrimTail(
                offset + page.lastIndex,
                page.last(),
                hasRowOrPageAnchor = pageAnchorCount(page, offset) >= 2,
                allowOverrideOccupied = allowOverrideOccupied,
            )

        private fun pageAnchorCount(page: List<BoxRow>, offset: Int): Int {
            val overlap = minOf(page.size, allRows.size - offset)
            if (overlap <= 0) return 0
            return (0 until overlap).flatMap { i ->
                val old = allRows[offset + i]
                val incoming = page[i]
                old.cps.mapIndexedNotNull { col, cp -> cp?.takeIf { incoming.cps.getOrNull(col) == it } }
            }.distinct().size
        }

        private fun mergeRow(
            rowIndex: Int,
            incoming: BoxRow,
            alignedTail: Boolean,
            hasPageAnchor: Boolean = false,
            allowOverrideOccupied: Boolean = false,
            overwriteConflicts: Boolean = false,
            corrections: MutableList<ConflictCorrection>? = null,
        ) {
            val existing = allRows[rowIndex]
            val trim = alignedTail && canTrimTail(rowIndex, incoming, hasPageAnchor, allowOverrideOccupied)
            val merged = (0..2).map { c ->
                val oldCp = existing.cps.getOrNull(c)
                val newCp = incoming.cps.getOrNull(c)
                val slotIndex = rowIndex * 3 + c
                if (overwriteConflicts && oldCp != null && newCp != null && oldCp != newCp && slotIndex !in readSlots) {
                    corrections?.add(ConflictCorrection(slotIndex, oldCp, newCp))
                    newCp
                } else {
                    oldCp ?: newCp
                }
            }
            val evidence = List(3) { c ->
                when {
                    trim && c >= incoming.occupiedCount -> Occupancy.EMPTY
                    existing.knownOccupied(c) || incoming.knownOccupied(c) -> Occupancy.OCCUPIED
                    trim -> incoming.occupancy?.getOrNull(c) ?: Occupancy.UNKNOWN
                    else -> Occupancy.UNKNOWN
                }
            }
            allRows[rowIndex] = existing.copy(cps = merged, occupancy = evidence,
                occupiedCount = if (trim) incoming.occupiedCount else maxOf(existing.occupiedCount, incoming.occupiedCount))
        }

        fun appendPage(
            pageRows: List<BoxRow>,
            requireOverlap: Boolean = false,
            sameScreen: Boolean = false,
        ): Int {
            val pageIdx = snapshots.size + 1
            if (pageRows.isEmpty()) {
                snapshots.add(PageSnapshot(pageIdx, emptyList(), 0, 0, 0, "空ページ"))
                return 0
            }
            if (lastPage.isNotEmpty() && pageRows.map { Triple(it.cps, it.occupiedCount, it.occupancy) } ==
                lastPage.map { Triple(it.cps, it.occupiedCount, it.occupancy) }) {
                if (requireOverlap && !sameScreen) {
                    val nonNullCps = pageRows.flatMap { it.cps }.filterNotNull()
                    val multiRowTailMatch = pageRows.size >= 2 &&
                        nonNullCps.size >= 4 &&
                        nonNullCps.distinct().size >= 3 &&
                        locatePage(pageRows, allowExtend = false) == lastPageOffset
                    if (!multiRowTailMatch) {
                        lastPageOffset = -1
                        return 0
                    }
                }
                snapshots.add(PageSnapshot(pageIdx, pageRows.map { it.cps }, 0, 0, 0, "前ページと完全一致"))
                return 0
            }
            if (allRows.isEmpty()) {
                lastPage = pageRows
                lastPageOffset = 0
                allRows.addAll(pageRows)
                snapshots.add(PageSnapshot(pageIdx, pageRows.map { it.cps }, 0, 0, pageRows.size, "先頭ページ"))
                return pageRows.size
            }

            // Pass A: Match suffix of allRows with prefix of pageRows (tolerating edge null gaps).
            var overlap = 0
            var skippedHead = 0
            var candidates = 0
            val maxOverlap = minOf(allRows.size, pageRows.size, 6)
            for (k in maxOverlap downTo 1) {
                val multiRow = k >= 2
                val ok = (0 until k).all { i ->
                    rowsCompatible(allRows[allRows.size - k + i], pageRows[i], multiRow)
                }
                if (!ok) continue
                val exactAll = (0 until k).all { i -> allRows[allRows.size - k + i].cps == pageRows[i].cps }
                val totalMatches = (0 until k).sumOf { i -> matchedCount(allRows[allRows.size - k + i], pageRows[i]) }
                if (!exactAll && multiRow && totalMatches < 3) continue
                if (requireOverlap && (0 until k).flatMap { i ->
                    val old = allRows[allRows.size - k + i]
                    old.cps.mapIndexedNotNull { col, cp -> cp?.takeIf { pageRows[i].cps.getOrNull(col) == it } }
                }.distinct().size < 2) continue
                if (candidates++ == 0) overlap = k
                if (!requireOverlap) break
            }

            // Pass B: If top edge row was clipped/noisy, anchor on k >= 2 rows starting at pageRows[1].
            if (overlap == 0 && pageRows.size >= 3 && allRows.size >= 2) {
                val maxDropOverlap = minOf(allRows.size, pageRows.size - 1, 5)
                for (k in maxDropOverlap downTo 2) {
                    val ok = (0 until k).all { i ->
                        rowsCompatible(allRows[allRows.size - k + i], pageRows[1 + i], multiRow = true)
                    }
                    if (!ok) continue
                    val exactAll = (0 until k).all { i -> allRows[allRows.size - k + i].cps == pageRows[1 + i].cps }
                    val totalMatches = (0 until k).sumOf { i -> matchedCount(allRows[allRows.size - k + i], pageRows[1 + i]) }
                    if (!exactAll && totalMatches < 4) continue
                    if (candidates++ == 0) {
                        skippedHead = 1
                        overlap = k
                    }
                    if (!requireOverlap) break
                }
            }

            if (requireOverlap && (candidates != 1 || allRows.size - overlap - skippedHead < 0)) {
                lastPageOffset = -1
                return 0
            }
            lastPage = pageRows
            lastPageOffset = allRows.size - overlap - skippedHead
            for (i in 0 until overlap) {
                val targetIdx = allRows.size - overlap + i
                val incomingIndex = skippedHead + i
                mergeRow(targetIdx, pageRows[incomingIndex],
                    (requireOverlap || sameScreen) && incomingIndex == pageRows.lastIndex)
            }
            val toAdd = pageRows.drop(skippedHead + overlap)
            allRows.addAll(toAdd)
            val note = buildString {
                if (skippedHead > 0) append("上端見切れ${skippedHead}行スキップ / ")
                append("重複${overlap}行 / 追加${toAdd.size}行")
            }
            snapshots.add(PageSnapshot(pageIdx, pageRows.map { it.cps }, overlap, skippedHead, toAdd.size, note))
            return toAdd.size
        }

        private fun tailCompatibleAtEnd(
            page: List<BoxRow>,
            offset: Int,
            allowOverrideOccupied: Boolean = false,
        ): Boolean {
            val old = allRows.last()
            val incoming = page.last()
            if (old.occupiedCount == incoming.occupiedCount) return true
            if (canRepairEmptyTail(page, offset, allowOverrideOccupied)) return true
            if (incoming.occupiedCount > old.occupiedCount || incoming.hasEmptySuffix()) return false
            val rowOffset = allRows.lastIndex * 3
            return (incoming.occupiedCount until old.occupiedCount).none { col ->
                old.cps.getOrNull(col) != null || (rowOffset + col) in readSlots
            }
        }

        private fun locateCandidates(
            page: List<BoxRow>,
            allowExtend: Boolean,
            allowOverrideOccupied: Boolean = false,
        ): List<Int> {
            if (page.isEmpty() || allRows.isEmpty()) return emptyList()
            return allRows.indices.filter { offset ->
                val overlap = minOf(page.size, allRows.size - offset)
                if (!allowExtend && overlap != page.size) return@filter false
                val pairs = (0 until overlap).map { i -> allRows[offset + i] to page[i] }
                if (pairs.any { (old, new) -> conflicts(old, new) }) return@filter false
                if (offset + overlap == allRows.size && !allowExtend &&
                    !tailCompatibleAtEnd(page, offset, allowOverrideOccupied)) {
                    return@filter false
                }
                val matches = pairs.flatMap { (old, new) ->
                    old.cps.mapIndexedNotNull { column, cp -> cp?.takeIf { new.cps.getOrNull(column) == it } }
                }
                matches.distinct().size >= 2 ||
                    (allRows.size == 1 && page.size == 1 && matches.size == 1 &&
                        allRows.first().occupiedCount == 1 && page.first().occupiedCount == 1)
            }
        }

        /** Find an unambiguous alignment using surrounding CPs in the same columns. */
        fun locatePage(
            page: List<BoxRow>,
            allowExtend: Boolean = false,
            allowOverrideOccupied: Boolean = false,
        ): Int? =
            locateCandidates(page, allowExtend, allowOverrideOccupied).singleOrNull()

        /**
         * Manual recollect fallback when 1-2 unread CPs were misread earlier (e.g. 715 -> 713).
         * Requires a unique alignment with strong surrounding matches and never overrides read slots.
         */
        fun locatePageAllowingMinorConflicts(
            page: List<BoxRow>,
            allowExtend: Boolean = false,
            allowOverrideOccupied: Boolean = false,
        ): Int? {
            if (page.isEmpty() || allRows.isEmpty()) return null
            val candidates = allRows.indices.filter { offset ->
                val overlap = minOf(page.size, allRows.size - offset)
                if (!allowExtend && overlap != page.size) return@filter false
                val pairs = (0 until overlap).map { i -> allRows[offset + i] to page[i] }
                val conflictColumns = mutableListOf<Int>()
                val matchedCps = mutableListOf<Int>()
                for ((i, pair) in pairs.withIndex()) {
                    val (old, new) = pair
                    for (col in 0..2) {
                        val oldCp = old.cps.getOrNull(col) ?: continue
                        val newCp = new.cps.getOrNull(col) ?: continue
                        val slotIdx = (offset + i) * 3 + col
                        if (oldCp == newCp) matchedCps.add(oldCp)
                        else {
                            if (slotIdx in readSlots) return@filter false
                            conflictColumns.add(slotIdx)
                        }
                    }
                }
                if (conflictColumns.isEmpty()) return@filter false
                if (offset + overlap == allRows.size && !allowExtend &&
                    !tailCompatibleAtEnd(page, offset, allowOverrideOccupied)) {
                    return@filter false
                }
                matchedCps.size >= 4 && matchedCps.distinct().size >= 3 && matchedCps.size >= conflictColumns.size * 3
            }
            return candidates.singleOrNull()
        }

        fun diagnoseLocateFailure(page: List<BoxRow>, allowExtend: Boolean = false): String {
            if (page.isEmpty()) return "empty_page"
            if (allRows.isEmpty()) return "empty_plan"
            val candidates = locateCandidates(page, allowExtend)
            if (candidates.size == 1) return "matched"
            if (candidates.size > 1) return "ambiguous(${candidates.size})"
            var hadNonConflict = false
            var hadTailReject = false
            var hadAnchorReject = false
            for (offset in allRows.indices) {
                val overlap = minOf(page.size, allRows.size - offset)
                if (!allowExtend && overlap != page.size) continue
                val pairs = (0 until overlap).map { i -> allRows[offset + i] to page[i] }
                if (pairs.any { (old, new) -> conflicts(old, new) }) continue
                hadNonConflict = true
                if (offset + overlap == allRows.size && !allowExtend && !tailCompatibleAtEnd(page, offset)) {
                    hadTailReject = true
                    continue
                }
                val matches = pairs.flatMap { (old, new) ->
                    old.cps.mapIndexedNotNull { column, cp -> cp?.takeIf { new.cps.getOrNull(column) == it } }
                }
                if (matches.distinct().size < 2) hadAnchorReject = true
            }
            return when {
                hadAnchorReject -> "insufficient_anchors"
                hadTailReject -> "tail_mismatch"
                !hadNonConflict -> "conflict"
                else -> "no_overlap"
            }
        }

        fun matchesAt(page: List<BoxRow>, offset: Int): Boolean {
            if (offset < 0 || page.isEmpty() || offset + page.size > allRows.size) return false
            return page.indices.none { i -> conflicts(allRows[offset + i], page[i]) }
        }

        /** A stable viewport and matching known CPs identify the rows. Occupancy may be
         * estimated differently by OCR in the one-shot recovery, which only fills requested slots. */
        fun recaptureMismatch(
            original: List<BoxRow>,
            incoming: List<BoxRow>,
            offset: Int,
            maxDrift: Int,
            fillingOnly: Boolean = false,
            allowMinorConflicts: Boolean = false,
        ): String? {
            if (original.size != incoming.size) return "row_count"
            var totalMatches = 0
            var conflictCount = 0
            for (i in incoming.indices) {
                val planRow = allRows.getOrNull(offset + i) ?: return "plan_conflict"
                val newRow = incoming[i]
                for (col in 0..2) {
                    val oldCp = planRow.cps.getOrNull(col) ?: continue
                    val newCp = newRow.cps.getOrNull(col) ?: continue
                    if (oldCp == newCp) totalMatches++
                    else {
                        if (!allowMinorConflicts || (offset + i) * 3 + col in readSlots) return "plan_conflict"
                        conflictCount++
                    }
                }
            }
            if (conflictCount > 0 && !(totalMatches >= 2 && totalMatches >= conflictCount * 2)) return "plan_conflict"
            val tailRepair = canRepairEmptyTail(incoming, offset)
            var hasAnchor = false
            for ((i, pair) in original.zip(incoming).withIndex()) {
                val (old, new) = pair
                if (abs(old.centerY - new.centerY) > maxDrift) return "row_position"
                if (!fillingOnly && old.occupiedCount != new.occupiedCount &&
                    !(i == incoming.lastIndex && tailRepair)) return "occupancy"
                hasAnchor = hasAnchor || matchedCount(old, new) > 0
            }
            return if (hasAnchor || original.all { row -> row.cps.all { it == null } }) null else "no_cp_anchor"
        }

        fun repairPage(page: List<BoxRow>, offset: Int, allowOverrideOccupied: Boolean = false) {
            repairPageWithCorrections(page, offset, allowOverrideOccupied, overwriteConflicts = false)
        }

        fun repairPageWithCorrections(
            page: List<BoxRow>,
            offset: Int,
            allowOverrideOccupied: Boolean = false,
            overwriteConflicts: Boolean = false,
        ): List<ConflictCorrection> {
            val corrections = mutableListOf<ConflictCorrection>()
            val overlap = minOf(page.size, allRows.size - offset)
            val hasPageAnchor = pageAnchorCount(page, offset) >= 2
            for (i in 0 until overlap) {
                mergeRow(
                    offset + i,
                    page[i],
                    alignedTail = offset + i == allRows.lastIndex && i == page.lastIndex,
                    hasPageAnchor = hasPageAnchor,
                    allowOverrideOccupied = allowOverrideOccupied,
                    overwriteConflicts = overwriteConflicts,
                    corrections = corrections,
                )
            }
            allRows.addAll(page.drop(overlap))
            lastPage = page
            lastPageOffset = offset
            return corrections
        }

        fun dropLastSlot(): Boolean {
            val last = allRows.lastOrNull() ?: return false
            if (last.occupiedCount <= 1) {
                allRows.removeAt(allRows.lastIndex)
            } else {
                val nextCount = last.occupiedCount - 1
                allRows[allRows.lastIndex] = last.copy(
                    cps = List(3) { if (it < nextCount) last.cps.getOrNull(it) else null },
                    occupiedCount = nextCount,
                    occupancy = last.occupancy?.mapIndexed { i, o ->
                        if (i >= nextCount) Occupancy.EMPTY else o
                    },
                )
            }
            return true
        }

        fun reachesTail(page: List<BoxRow>, offset: Int): Boolean =
            page.isNotEmpty() && offset + page.size == allRows.size &&
                page.last().occupiedCount == allRows.last().occupiedCount

        // Presentation only: restored plans deliberately have no last-page evidence.
        fun inferredAlignedTailIndices(): Set<Int> {
            val edge = lastPage.lastOrNull() ?: return emptySet()
            val last = allRows.lastOrNull() ?: return emptySet()
            if (lastPageOffset <= 0 || lastPageOffset + lastPage.size != allRows.size ||
                lastPage.size < 3 || !edge.inferredEdge || !last.inferredEdge ||
                edge.cps.any { it != null } || last.cps.any { it != null } ||
                last.occupiedCount != edge.occupiedCount || last.occupancy != edge.occupancy ||
                Occupancy.UNKNOWN !in edge.occupancy.orEmpty() ||
                Occupancy.OCCUPIED !in edge.occupancy.orEmpty()) return emptySet()
            for (i in lastPage.lastIndex - 2 until lastPage.lastIndex) {
                val row = lastPage[i]
                val stored = allRows[lastPageOffset + i]
                if (row.inferredEdge || row.cps.count { it != null } < 2 ||
                    row.cps != stored.cps) return emptySet()
            }
            val first = allRows.lastIndex * 3
            return (0 until last.occupiedCount).filter { edge.occupancy?.getOrNull(it) == Occupancy.UNKNOWN }.mapTo(mutableSetOf()) { first + it }
        }

        fun lastPageRows(): List<BoxRow> = lastPage

        fun rowCount(): Int = allRows.size

        fun pageHistory(): List<PageSnapshot> = snapshots.toList()

        fun formatPageHistory(): String {
            if (snapshots.isEmpty()) return "（ページ履歴なし）"
            return snapshots.joinToString("\n") { s ->
                val header = "Page ${s.pageIndex} [${s.note}]:"
                if (s.rawRows.isEmpty()) "$header 取得なし"
                else header + "\n" + s.rawRows.mapIndexed { r, cols ->
                    val label = cols.joinToString(", ") { it?.toString() ?: "?" }
                    "  Row ${r + 1}: [$label]"
                }.joinToString("\n")
            }
        }

        fun flattenedCps(): List<Int?> {
            if (allRows.isEmpty()) return emptyList()
            val out = mutableListOf<Int?>()
            for (i in allRows.indices) {
                val row = allRows[i].cps
                if (i < allRows.lastIndex) {
                    out.addAll(List(3) { row.getOrNull(it) })
                } else {
                    val count = allRows[i].occupiedCount
                    for (c in 0 until count) {
                        out.add(row.getOrNull(c))
                    }
                }
            }
            return out
        }
    }
}
