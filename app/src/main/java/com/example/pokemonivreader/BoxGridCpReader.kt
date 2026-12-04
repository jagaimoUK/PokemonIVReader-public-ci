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

    data class BoxRow(
        val cps: List<Int?>,
        val centerY: Int,
        val occupiedCount: Int = cps.indexOfLast { it != null } + 1,
    ) {
        fun fill(column: Int, cp: Int): BoxRow {
            if (cps.getOrNull(column) != null) return this
            return copy(
                cps = List(3) { if (it == column) cp else cps.getOrNull(it) },
                occupiedCount = maxOf(occupiedCount, column + 1),
            )
        }
    }

    data class Slot(val row: Int, val column: Int)

    fun missingSlots(rows: List<BoxRow>): Set<Slot> = buildSet {
        rows.forEachIndexed { row, value ->
            val count = if (row < rows.lastIndex) 3 else value.occupiedCount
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
            if (boxes.first() === glyphs.getOrNull(start - 1)?.second || boxes.last() === glyphs.getOrNull(end)?.second) {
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
            for (j in lines.indices) {
                if (consumed[j] || i == j) continue
                val num = lines[j]
                val cp = parseDigitsOnly(num.text) ?: continue
                if (columnAt(label.centerX, gridWidth) != columnAt(num.centerX, gridWidth)) continue
                val yDiff = abs(num.centerY - label.centerY)
                if (yDiff > maxYDiff) continue
                val xGap = num.left - label.right
                if (xGap < -label.height || xGap > maxColGap) continue
                val score = yDiff * 2 + abs(maxOf(0, xGap))
                if (score < bestScore) {
                    bestScore = score
                    bestIdx = j
                    bestCp = cp
                }
            }
            if (bestIdx >= 0) {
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
                occupiedCount = byColumn.keys.max() + 1)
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
            if (index < 0) anchors.add(BoxRow(List(3) { null }, line.centerY, column + 1))
            else {
                val row = anchors[index]
                anchors[index] = row.copy(occupiedCount = maxOf(row.occupiedCount, column + 1))
            }
        }
        val sorted = anchors.sortedBy { it.centerY }
        // A row between observed labels can be located using the row pitch measured in this image.
        val gaps = sorted.zipWithNext { a, b -> b.centerY - a.centerY }
        val pitch = gaps.filter { it in (columnWidth * .45f).toInt()..(columnWidth * 1.15f).toInt() }
            .minOrNull()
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
        fun hasSprite(y: Int, column: Int): Boolean {
            val top = y + (columnWidth * .19f).roundToInt()
            val bottom = y + (columnWidth * .49f).roundToInt()
            if (top < 0 || bottom >= height) return false
            val left = columnWidth * column
            val edgeX = (left + columnWidth * .12f).toInt()
            val step = (columnWidth / 30).toInt().coerceAtLeast(1)
            var hits = 0
            var samples = 0
            for (sy in top until bottom step step) {
                val background = pixel(edgeX, sy)
                for (sx in (left + columnWidth * .31f).toInt() until
                    (left + columnWidth * .69f).toInt() step step) {
                    val sample = pixel(sx, sy)
                    val difference = maxOf(
                        abs((sample ushr 16 and 255) - (background ushr 16 and 255)),
                        abs((sample ushr 8 and 255) - (background ushr 8 and 255)),
                        abs((sample and 255) - (background and 255)),
                    )
                    if (difference >= 46) hits++
                    samples++
                }
            }
            return hits >= 8 && hits * 8 >= samples
        }
        if (pitch != null && sorted.isNotEmpty()) {
            val after = sorted.last().centerY + pitch
            val before = sorted.first().centerY - pitch
            if ((0..2).any { hasSprite(after, it) }) candidates.add(BoxRow(List(3) { null }, after))
            if ((0..2).any { hasSprite(before, it) }) candidates.add(BoxRow(List(3) { null }, before))
        }
        return candidates.sortedBy { it.centerY }.map { row ->
            val visible = (0..2).lastOrNull { hasSprite(row.centerY, it) }?.plus(1) ?: 0
            row.copy(occupiedCount = maxOf(row.occupiedCount, visible))
        }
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
                    val values = extractElementsFromLines(lines, image.width, image.height)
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
        private val allRows = mutableListOf<BoxRow>()
        private var lastPage: List<BoxRow> = emptyList()
        var lastPageOffset: Int = 0
            private set

        fun restore(cps: List<Int?>) {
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

        private fun mergeRows(existing: BoxRow, incoming: BoxRow): BoxRow {
            val merged = (0..2).map { c -> existing.cps.getOrNull(c) ?: incoming.cps.getOrNull(c) }
            return existing.copy(cps = merged, occupiedCount = maxOf(existing.occupiedCount, incoming.occupiedCount))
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
            if (lastPage.isNotEmpty() && pageRows.map { it.cps to it.occupiedCount } == lastPage.map { it.cps to it.occupiedCount }) {
                if (requireOverlap && !sameScreen) {
                    lastPageOffset = -1
                    return 0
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
                allRows[targetIdx] = mergeRows(allRows[targetIdx], pageRows[skippedHead + i])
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

        /** Find an unambiguous alignment using surrounding CPs in the same columns. */
        fun locatePage(page: List<BoxRow>, allowExtend: Boolean = false): Int? {
            if (page.isEmpty() || allRows.isEmpty()) return null
            return allRows.indices.filter { offset ->
                val overlap = minOf(page.size, allRows.size - offset)
                if (!allowExtend && overlap != page.size) return@filter false
                val pairs = (0 until overlap).map { i -> allRows[offset + i] to page[i] }
                if (pairs.any { (old, new) -> conflicts(old, new) }) return@filter false
                if (offset + overlap == allRows.size && !allowExtend &&
                    allRows.last().occupiedCount != page.last().occupiedCount) return@filter false
                val matches = pairs.flatMap { (old, new) ->
                    old.cps.mapIndexedNotNull { column, cp -> cp?.takeIf { new.cps.getOrNull(column) == it } }
                }
                matches.distinct().size >= 2 ||
                    (allRows.size == 1 && page.size == 1 && matches.size == 1 &&
                        allRows.first().occupiedCount == 1 && page.first().occupiedCount == 1)
            }.singleOrNull()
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
        ): String? {
            if (original.size != incoming.size) return "row_count"
            if (!matchesAt(incoming, offset)) return "plan_conflict"
            var hasAnchor = false
            for ((old, new) in original.zip(incoming)) {
                if (abs(old.centerY - new.centerY) > maxDrift) return "row_position"
                if (!fillingOnly && old.occupiedCount != new.occupiedCount) return "occupancy"
                hasAnchor = hasAnchor || matchedCount(old, new) > 0
            }
            return if (hasAnchor || original.all { row -> row.cps.all { it == null } }) null else "no_cp_anchor"
        }

        fun repairPage(page: List<BoxRow>, offset: Int) {
            val overlap = minOf(page.size, allRows.size - offset)
            for (i in 0 until overlap) allRows[offset + i] = mergeRows(allRows[offset + i], page[i])
            allRows.addAll(page.drop(overlap))
            lastPage = page
            lastPageOffset = offset
        }

        fun reachesTail(page: List<BoxRow>, offset: Int): Boolean =
            page.isNotEmpty() && offset + page.size == allRows.size &&
                page.last().occupiedCount == allRows.last().occupiedCount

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
