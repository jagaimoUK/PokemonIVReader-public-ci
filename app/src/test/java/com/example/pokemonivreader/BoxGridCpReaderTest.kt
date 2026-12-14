package com.example.pokemonivreader

import android.graphics.Bitmap
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxGridCpReaderTest {
    @Test fun alignedInferredTailHintIsTransientAndDoesNotChangeStoredCps() {
        val known = List(72) { 100 + it }
        val occupancy = listOf(BoxGridCpReader.Occupancy.UNKNOWN, BoxGridCpReader.Occupancy.UNKNOWN,
            BoxGridCpReader.Occupancy.OCCUPIED)
        val top = BoxGridCpReader.BoxRow(List(3) { null },143,3,occupancy,inferredEdge=true)
        val middle = (21..23).map { i -> BoxGridCpReader.BoxRow(known.subList(i*3,i*3+3),583+440*(i-21)) }
        val tail = BoxGridCpReader.BoxRow(List(3) { null },1903,3,occupancy,inferredEdge=true)
        fun sample(row: BoxGridCpReader.BoxRow): BoxGridCpReader.Collector {
            val c=BoxGridCpReader.Collector()
            c.restore(known)
            val page=listOf(top)+middle+row
            val offset=checkNotNull(c.locatePage(page,allowExtend=true))
            c.repairPageWithCorrections(page,offset)
            return c
        }
        val c=sample(tail)
        assertEquals(setOf(72,73,74),c.inferredAlignedTailIndices())
        assertEquals(known+List(3){null},c.flattenedCps())
        assertTrue(c.fill(72, 299))
        assertTrue(c.inferredAlignedTailIndices().isEmpty())
        assertTrue(sample(tail.copy(inferredEdge=false)).inferredAlignedTailIndices().isEmpty())
        val restarted=BoxGridCpReader.Collector()
        restarted.restore(known+List(3){null})
        assertTrue(restarted.inferredAlignedTailIndices().isEmpty())
        assertEquals(known+List(3){null},restarted.flattenedCps())
    }

    @Test fun parseCpTextHandlesHalfAndFullWidth() {
        assertEquals(1497, BoxGridCpReader.parseCpText("CP 1497"))
        assertEquals(593, BoxGridCpReader.parseCpText("ＣＰ：５９３"))
        assertEquals(10, BoxGridCpReader.parseCpText("cp10"))
        assertNull(BoxGridCpReader.parseCpText("Jigglypuff"))
        assertNull(BoxGridCpReader.parseCpText("CP 5"))
    }

    @Test fun extractRowsAndMergeOverlappingScrollPages() {
        val page1 = BoxGridCpReader.extractRowsFromElements(
            listOf(
                BoxGridCpReader.CpElement(1497, 50, 20, 150, 60),
                BoxGridCpReader.CpElement(593, 380, 22, 480, 62),
                BoxGridCpReader.CpElement(563, 710, 21, 810, 61),
                BoxGridCpReader.CpElement(559, 50, 220, 150, 260),
                BoxGridCpReader.CpElement(554, 380, 225, 480, 265),
                BoxGridCpReader.CpElement(533, 710, 223, 810, 263),
            ),
            gridWidth = 900,
            gridHeight = 1000,
        )
        assertEquals(2, page1.size)
        assertEquals(listOf(1497, 593, 563), page1[0].cps)
        assertEquals(listOf(559, 554, 533), page1[1].cps)

        // Page 2 overlaps bottom row [559, 554, 533] and adds a partial last row [522, 521, null]
        val page2 = BoxGridCpReader.extractRowsFromElements(
            listOf(
                BoxGridCpReader.CpElement(559, 50, 20, 150, 60),
                BoxGridCpReader.CpElement(554, 380, 22, 480, 62),
                BoxGridCpReader.CpElement(533, 710, 21, 810, 61),
                BoxGridCpReader.CpElement(522, 50, 220, 150, 260),
                BoxGridCpReader.CpElement(521, 380, 225, 480, 265),
            ),
            gridWidth = 900,
            gridHeight = 1000,
        )
        val collector = BoxGridCpReader.Collector()
        assertEquals(2, collector.appendPage(page1))
        assertEquals(1, collector.appendPage(page2))
        // Identical page again is ignored
        assertEquals(0, collector.appendPage(page2))

        assertEquals(listOf(1497, 593, 563, 559, 554, 533, 522, 521), collector.flattenedCps())

        val tap = BoxGridCpReader.lastCardTapPoint(page2, Rect(0, 300, 900, 1300))!!
        // Column 1 (center) of width 900 -> x = 450
        assertEquals(450f, tap.first, 1f)
        assertTrue(tap.second > 300f + 220f)
    }

    @Test fun extractElementsFromLinesPairsSplitCpAndDigitsWithoutPickingNicknames() {
        val lines = listOf(
            BoxGridCpReader.RecognizedLine("CP", 40, 20, 90, 50),
            BoxGridCpReader.RecognizedLine("1497", 95, 18, 210, 56),
            BoxGridCpReader.RecognizedLine("CP 593", 380, 20, 500, 56),
            BoxGridCpReader.RecognizedLine("2026", 50, 250, 180, 290), // nickname without CP label
        )
        val elements = BoxGridCpReader.extractElementsFromLines(lines, gridWidth = 900, gridHeight = 1000)
        val cps = elements.map { it.cp }.sortedDescending()
        assertEquals(listOf(1497, 593), cps)
    }

    @Test fun partialRecoveryPairsSplitLabelAndNumberAcrossAnArtificialColumnBoundary() {
        val image = Bitmap.createBitmap(900, 500, Bitmap.Config.ARGB_8888)
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(900, null, 700), 150))
        val label = BoxGridCpReader.RecognizedLine("CP", 70, 24, 96, 42)
        val digits = BoxGridCpReader.RecognizedLine("38", 100, 23, 129, 43)
        val partial = listOf(label, digits)
        // The old recovery path reused whole-grid semantics on each 300px slot.
        assertTrue(BoxGridCpReader.extractElementsFromLines(partial, 300, 71).isEmpty())
        var reads = 0
        var recovered: List<BoxGridCpReader.BoxRow>? = null
        BoxGridCpReader.recoverSlots(image, 0, 900, 500, rows, BoxGridCpReader.missingSlots(rows),
            read = { crop, emit ->
                reads++
                assertEquals(300, crop.width)
                emit(partial)
            }) { recovered = it }
        assertEquals(1, reads)
        assertEquals(listOf(900, 38, 700), recovered?.single()?.cps)
        image.recycle()
    }

    @Test fun singleSlotStillRejectsAmbiguousOrUnrelatedDigits() {
        val label = BoxGridCpReader.RecognizedLine("CP", 70, 24, 96, 42)
        val near = BoxGridCpReader.RecognizedLine("38", 100, 23, 129, 43)
        val second = BoxGridCpReader.RecognizedLine("83", 132, 24, 152, 42)
        val far = BoxGridCpReader.RecognizedLine("73", 240, 24, 265, 42)
        val lower = BoxGridCpReader.RecognizedLine("61", 100, 65, 128, 71)
        for (lines in listOf(listOf(label, near, second), listOf(label, far), listOf(label, lower))) {
            assertTrue(BoxGridCpReader.extractElementsFromLines(lines, 300, 71, singleSlotCrop = true).isEmpty())
        }
    }

    @Test fun mergedOcrLineYieldsThreeCardsAtTheirOwnPositionsIncludingDuplicateCp() {
        val line = BoxGridCpReader.RecognizedLine("ＣＰ 1200 CP:900 CP1200", 124, 70, 1005, 100,
            parts = listOf(
                BoxGridCpReader.RecognizedLine("ＣＰ", 124, 70, 150, 100),
                BoxGridCpReader.RecognizedLine("1200", 157, 70, 207, 100),
                BoxGridCpReader.RecognizedLine("CP:900", 445, 72, 538, 98),
                BoxGridCpReader.RecognizedLine("CP1200", 930, 71, 1005, 99),
            ))
        val bounds = Rect(100, 0, 1002, 500)
        val positioned = BoxGridCpReader.positionCpLines(listOf(line))
        val elements = BoxGridCpReader.extractElementsFromLines(
            BoxGridCpReader.linesInGrid(positioned, bounds), bounds.width(), bounds.height())
        assertEquals(listOf(65, 391, 867), elements.map { it.centerX })
        assertEquals(listOf(1200, 900, 1200),
            BoxGridCpReader.extractRowsFromElements(elements, bounds.width(), bounds.height()).single().cps)

        // Moving the learned edge before the right CP's center reports it outside the grid.
        assertEquals(2, BoxGridCpReader.linesInGrid(positioned, Rect(100, 0, 960, 500)).size)
        assertTrue(BoxGridCpReader.positionCpLines(listOf(line.copy(parts = emptyList()))).isEmpty())
    }

    @Test fun onlyTheIndividualCpCenterDeterminesWhetherItIsWithinTheLearnedGrid() {
        val expected = BoxGridCpReader.RecognizedLine("CP400", 520, 80, 600, 110)
        val line = BoxGridCpReader.RecognizedLine("CP900 CP400", 5, 80, 600, 110, listOf(
            BoxGridCpReader.RecognizedLine("CP900", 5, 80, 80, 110),
            expected,
        ))
        val bounds = Rect(400, 0, 600, 400)
        assertFalse(bounds.contains(line.centerX, line.centerY))
        val gridLines = BoxGridCpReader.linesInGrid(BoxGridCpReader.positionCpLines(listOf(line)), bounds)
        val cps = BoxGridCpReader.extractElementsFromLines(gridLines, bounds.width(), bounds.height())
        assertEquals(listOf(null, null, 400),
            BoxGridCpReader.extractRowsFromElements(cps, bounds.width(), bounds.height()).single().cps)
    }

    @Test fun mergedElementUsesSymbolBoxesAndDoesNotPairDistantDigits() {
        val text = "CP500CP999"
        val symbols = text.mapIndexed { i, char ->
            val x = if (i < 5) 30 + i * 12 else 630 + (i - 5) * 12
            BoxGridCpReader.RecognizedLine(char.toString(), x, 50, x + 10, 67)
        }
        val element = BoxGridCpReader.RecognizedLine(text, 30, 50, 688, 67, symbols)
        val positioned = BoxGridCpReader.positionCpLines(listOf(element.copy(parts = listOf(element))))
        val elements = BoxGridCpReader.extractElementsFromLines(positioned, 900, 500)
        assertEquals(listOf(500, null, 999), BoxGridCpReader.extractRowsFromElements(elements, 900, 500).single().cps)

        val distant = BoxGridCpReader.RecognizedLine("CP 2026", 100, 50, 520, 67, listOf(
            BoxGridCpReader.RecognizedLine("CP", 100, 50, 124, 67),
            BoxGridCpReader.RecognizedLine("2026", 460, 50, 520, 67),
        ))
        assertTrue(BoxGridCpReader.extractElementsFromLines(listOf(distant), 900, 500).isEmpty())
    }

    @Test fun rightRecoveryUsesSameBoundariesAsColumnAssignmentAtDifferentWidths() {
        for (width in listOf(600, 901, 902, 1102)) {
            val gridLeft = 17
            val rightStart = BoxGridCpReader.columnEdge(2, width)
            assertEquals(1, BoxGridCpReader.columnAt(rightStart - 1, width))
            assertEquals(2, BoxGridCpReader.columnAt(rightStart, width))
            assertEquals(2, BoxGridCpReader.columnAt(width - 1, width))
            assertNull(BoxGridCpReader.columnAt(width, width))
            val image = Bitmap.createBitmap(gridLeft + width + 11, 500, Bitmap.Config.ARGB_8888)
            val rows = listOf(BoxGridCpReader.BoxRow(listOf(900, 800, null), 150, occupiedCount = 3))
            val report = mutableListOf<String>()
            var recovered: List<BoxGridCpReader.BoxRow>? = null
            BoxGridCpReader.recoverSlots(image, gridLeft, width, 500, rows, BoxGridCpReader.missingSlots(rows),
                report = { report.add(it) }, read = { crop, emit ->
                    assertEquals(width - rightStart, crop.width)
                    emit(listOf(BoxGridCpReader.RecognizedLine("CP700", crop.width - 52, crop.height / 2 - 6,
                        crop.width - 1, crop.height / 2 + 6)))
                }) { recovered = it }
            assertTrue(report.single().contains("crop=[${gridLeft + rightStart},"))
            assertEquals(listOf(900, 800, 700), recovered?.single()?.cps)
            image.recycle()
        }
    }

    @Test fun conflictingCpsInOneColumnLeaveThatSlotForRecovery() {
        val elements = listOf(
            BoxGridCpReader.CpElement(123, 70, 20, 140, 55),
            BoxGridCpReader.CpElement(777, 710, 20, 780, 55),
            BoxGridCpReader.CpElement(999, 810, 20, 870, 55),
        )
        val row = BoxGridCpReader.extractRowsFromElements(elements, 900, 500).single()
        assertEquals(listOf(123, null, null), row.cps)
        assertEquals(3, row.occupiedCount)
    }

    @Test fun collectorBackfillsMissingColumnAndRecoversFromClippedTopRow() {
        val page1 = listOf(
            BoxGridCpReader.BoxRow(listOf(1497, 593, 563), 100),
            BoxGridCpReader.BoxRow(listOf(559, 554, 533), 300),
            // Clipped bottom edge misses center column
            BoxGridCpReader.BoxRow(listOf(522, null, 500), 500),
        )
        val page2 = listOf(
            BoxGridCpReader.BoxRow(listOf(559, 554, 533), 100),
            // Same row now fully visible
            BoxGridCpReader.BoxRow(listOf(522, 521, 500), 300),
            BoxGridCpReader.BoxRow(listOf(490, 480, 470), 500),
        )
        val page3 = listOf(
            // Clipped top edge misreads one col of earlier row, followed by 2 exact overlapping rows
            BoxGridCpReader.BoxRow(listOf(null, 55, null), 20),
            BoxGridCpReader.BoxRow(listOf(522, 521, 500), 220),
            BoxGridCpReader.BoxRow(listOf(490, 480, 470), 420),
            BoxGridCpReader.BoxRow(listOf(460, null, null), 620),
        )

        val collector = BoxGridCpReader.Collector()
        assertEquals(3, collector.appendPage(page1))
        assertEquals(1, collector.appendPage(page2))
        assertEquals(1, collector.appendPage(page3))

        assertEquals(
            listOf(1497, 593, 563, 559, 554, 533, 522, 521, 500, 490, 480, 470, 460),
            collector.flattenedCps()
        )
        val history = collector.formatPageHistory()
        assertTrue(history.contains("Page 1"))
        assertTrue(history.contains("重複2行"))
        assertTrue(history.contains("上端見切れ1行スキップ"))
    }
    @Test fun cropRecoveryEnhancesOnlyUnresolvedSlotsAndLeavesKnownCpAlone() {
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(null, 500, null), 150, occupiedCount = 3))
        val image = Bitmap.createBitmap(900, 500, Bitmap.Config.ARGB_8888)
        val widths = mutableListOf<Int>()
        var repaired: List<BoxGridCpReader.BoxRow>? = null
        BoxGridCpReader.recoverSlots(image, 0, 900, 500, rows, BoxGridCpReader.missingSlots(rows),
            read = { crop, emit ->
                widths.add(crop.width)
                val cp = when (widths.size) {
                    1 -> 600
                    3 -> 400
                    else -> null
                }
                emit(cp?.let {
                    listOf(BoxGridCpReader.RecognizedLine("CP$it", 15, crop.height / 2 - 5, 140, crop.height / 2 + 5))
                }.orEmpty())
            }) { repaired = it }
        assertEquals(listOf(300, 300, 600), widths)
        assertEquals(listOf(600, 500, 400), repaired?.single()?.cps)
        assertFalse(image.isRecycled)
        image.recycle()
    }

    @Test fun recognizesOccupiedTrailingSlotsAndBlankCpRowsWithoutCountingEmptyColumns() {
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 90))
        val unreadLabel = BoxGridCpReader.RecognizedLine("CP", 35, 275, 65, 305)
        val occupied = BoxGridCpReader.withOccupiedSlots(rows, listOf(unreadLabel), 900, 610) { x, y ->
            if (x in 710..780 && y in 155..210) 0xff553366.toInt() else 0xffeeeeee.toInt()
        }
        assertEquals(listOf(3, 1), occupied.map { it.occupiedCount })
        val collector = BoxGridCpReader.Collector()
        collector.appendPage(occupied)
        assertEquals(listOf(500, 400, null, null), collector.flattenedCps())
        assertEquals(setOf(BoxGridCpReader.Slot(0, 2), BoxGridCpReader.Slot(1, 0)),
            BoxGridCpReader.missingSlots(occupied))
    }

    @Test fun tallRowsIgnoreHalfPitchSortLabelAndPreserveUniqueScrollOverlap() {
        val width = 1035
        val height = 2246
        val values = listOf(810, 810, 808, 807, 806, 805, 804, 803, 802, 801, 800, 799)
        val centers = listOf(544, 985, 1426, 1867)
        val lines = values.mapIndexed { index, cp ->
            val y = centers[index / 3]
            val x = index % 3 * 345 + 70
            BoxGridCpReader.RecognizedLine("CP$cp", x, y - 12, x + 120, y + 12)
        } + BoxGridCpReader.RecognizedLine("CP", 910, 2075, 980, 2099)
        val elements = BoxGridCpReader.extractElementsFromLines(lines, width, height)
        val rows = BoxGridCpReader.extractRowsFromElements(elements, width, height)
        val visible = BoxGridCpReader.withOccupiedSlots(rows, lines, width, height,
            listOf(Rect(0, 0, width, height)), bottomButtonZoneY = 1812) { _, _ -> error("covered") }
        assertEquals(centers, visible.map { it.centerY })
        assertEquals(values, visible.flatMap { it.cps })
        val collector = BoxGridCpReader.Collector()
        collector.appendPage(listOf(BoxGridCpReader.BoxRow(listOf(813, 812, 811), 100)) + rows.take(2))
        assertEquals(2, collector.appendPage(visible, requireOverlap = true))
        assertEquals(listOf(813, 812, 811) + values, collector.flattenedCps())
        assertTrue(BoxGridCpReader.missingSlots(visible).isEmpty())
    }

    @Test fun tallGridPreservesObscuredMissingRowAndRealBottomEvidence() {
        val rows = listOf(100, 541, 982, 1864).mapIndexed { i, y ->
            BoxGridCpReader.BoxRow(listOf(710 - i, 610 - i, 510 - i), y)
        }
        val covered = listOf(Rect(0, 0, 1035, 2246))
        val visible = BoxGridCpReader.withOccupiedSlots(rows, emptyList(), 1035, 2246, covered,
            bottomButtonZoneY = 1812) { _, _ -> error("covered") }
        assertEquals(listOf(100, 541, 982, 1423, 1864), visible.map { it.centerY })
        assertEquals(3, BoxGridCpReader.missingSlots(visible).size)
        val actualLabel = BoxGridCpReader.RecognizedLine("CP", 40, 1854, 85, 1874)
        val labeled = BoxGridCpReader.withOccupiedSlots(rows.take(3) + visible[3].copy(cps = listOf(510, 410, 310)),
            listOf(actualLabel), 1035, 2246, covered, bottomButtonZoneY = 1812) { _, _ -> error("covered") }
        assertEquals(1864, labeled.last().centerY)
        assertTrue(labeled.last().knownOccupied(0))
        val partial = BoxGridCpReader.BoxRow(listOf(null, null, 205), 2085)
        val numeric = BoxGridCpReader.withOccupiedSlots(rows + partial, emptyList(), 1035, 2246, covered,
            bottomButtonZoneY = 1812) { _, _ -> error("covered") }
        assertEquals(205, numeric.last().cps[2])
    }

    @Test fun interpolatedRowIsDroppedOnlyWhenAllThreeSlotsAreProvenEmpty() {
        val rows = listOf(
            BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100),
            BoxGridCpReader.BoxRow(listOf(510, 410, 310), 300),
            BoxGridCpReader.BoxRow(listOf(530, 430, 330), 700),
        )
        val bg = 0xffeeeeee.toInt()
        val empty = BoxGridCpReader.withOccupiedSlots(rows, emptyList(), 900, 1000) { _, _ -> bg }
        assertEquals(listOf(100, 300, 700), empty.map { it.centerY })
        val occupied = BoxGridCpReader.withOccupiedSlots(rows, emptyList(), 900, 1000) { x, y ->
            if (x in 100..188 && y in 557..632) 0xff553366.toInt() else bg
        }
        assertTrue(occupied.single { it.centerY == 500 }.knownOccupied(0))
        val covered = BoxGridCpReader.withOccupiedSlots(
            rows, emptyList(), 900, 1000, listOf(Rect(90, 538, 215, 640)),
        ) { _, _ -> bg }
        assertEquals(BoxGridCpReader.Occupancy.UNKNOWN, covered.single { it.centerY == 500 }.occupancy?.first())
        val collector = BoxGridCpReader.Collector()
        collector.appendPage(empty)
        assertEquals(rows.flatMap { it.cps }, collector.flattenedCps())
    }

    @Test fun smoothGradientDoesNotPopulateEmptyTrailingSlots() {
        val cp = listOf(501, 402, 303)
        for (count in 1..3) {
            val row = BoxGridCpReader.BoxRow(List(3) { if (it < count) cp[it] else null }, 290)
            val observed = BoxGridCpReader.withOccupiedSlots(listOf(row), emptyList(), 900, 630) { x, _ ->
                // The old one-edge comparison saw >46 levels of contrast in the right column.
                val tone = 25 + (x - 600).coerceAtLeast(0) * 3 / 4
                0xff000000.toInt() or (tone shl 16) or (tone shl 8) or tone
            }.single()
            assertEquals(count, observed.occupiedCount)
            assertEquals(count < 3, observed.hasEmptySuffix())
            assertTrue(BoxGridCpReader.missingSlots(listOf(observed)).isEmpty())
        }
    }

    @Test fun hpBarEstablishesAnUnreadCardAndCoveredOrClippedSuffixRemainsUncertain() {
        val input = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 270))
        val background = 0xffeeeeee.toInt()
        val withHp = BoxGridCpReader.withOccupiedSlots(input, emptyList(), 900, 620) { x, y ->
            if (y in 436..438 && x in 695..804) 0xff60d9a5.toInt() else background
        }
        assertEquals(BoxGridCpReader.Occupancy.OCCUPIED, withHp.single().occupancy?.last())
        assertEquals(setOf(BoxGridCpReader.Slot(0, 2)), BoxGridCpReader.missingSlots(withHp))
        val covered = BoxGridCpReader.withOccupiedSlots(
            input, emptyList(), 900, 620, listOf(Rect(615, 245, 890, 506)),
        ) { _, _ -> background }
        val clipped = BoxGridCpReader.withOccupiedSlots(input, emptyList(), 900, 380) { _, _ -> background }
        val indistinct = BoxGridCpReader.withOccupiedSlots(input, emptyList(), 900, 620) { x, y ->
            if (y in 337..405 && x in 708..786) 0xffdddddd.toInt() else background
        }
        for (rows in listOf(covered, clipped, indistinct)) {
            assertEquals(BoxGridCpReader.Occupancy.UNKNOWN, rows.single().occupancy?.last())
            assertEquals(3, rows.single().occupiedCount)
            assertFalse(rows.single().hasEmptySuffix())
            assertTrue(BoxGridCpReader.missingSlots(rows).isEmpty())
        }
    }

    @Test fun trimsOnlyAnAnchoredEmptySuffixAndPreservesConflictingEvidence() {
        val previous = BoxGridCpReader.BoxRow(listOf(501, 402, null), 270, 3)
        val empty = BoxGridCpReader.Occupancy.EMPTY
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val current = previous.copy(occupiedCount = 2, occupancy = listOf(occupied, occupied, empty))
        val collector = BoxGridCpReader.Collector()
        collector.appendPage(listOf(previous))
        collector.appendPage(listOf(current), requireOverlap = true)
        assertEquals(listOf(501, 402), collector.flattenedCps())
        assertTrue(collector.reachesTail(listOf(current), 0))

        for ((old, protected) in listOf(
            listOf(501, 402, 303) to emptySet(),
            listOf(501, 402, null) to setOf(2),
        )) {
            collector.restore(old, protected)
            assertNull(collector.locatePage(listOf(current)))
            assertEquals(old, collector.flattenedCps())
        }

        val confirmedThird = previous.copy(occupancy = listOf(occupied, occupied, occupied))
        collector.restore(emptyList())
        collector.appendPage(listOf(confirmedThird))
        collector.appendPage(listOf(current), requireOverlap = true)
        assertEquals(listOf(501, 402, null), collector.flattenedCps())

        collector.restore(listOf(501, 402, null, 501, 402, null))
        assertNull(collector.locatePage(listOf(current)))
        collector.restore(listOf(501, null, null))
        val singleAnchor = current.copy(cps = listOf(501, null, null), occupiedCount = 1,
            occupancy = listOf(occupied, empty, empty))
        assertNull(collector.locatePage(listOf(singleAnchor)))
    }

    @Test fun uniqueScrolledPageFillsOnlyItsGapAndRejectsDuplicateAnchorsReordersAndDeletion() {
        val collector = BoxGridCpReader.Collector()
        collector.restore(listOf(101, null, 300, 101, null, 300, 800, 801, 802))
        val ambiguous = listOf(BoxGridCpReader.BoxRow(listOf(101, 200, 300), 125))
        assertNull(collector.locatePage(ambiguous))
        val matched = ambiguous + BoxGridCpReader.BoxRow(listOf(800, 801, 802), 340)
        assertEquals(1, collector.locatePage(matched))
        collector.repairPage(matched, 1)
        assertEquals(listOf(101, null, 300, 101, 200, 300, 800, 801, 802), collector.flattenedCps())
        assertNull(collector.locatePage(listOf(matched.first().copy(cps = listOf(300, 200, 101)), matched.last())))
        assertNull(collector.locatePage(listOf(matched.first(), matched.last().copy(cps = listOf(800, 801), occupiedCount = 2))))
        assertFalse(collector.fill(0, 555))
    }

    @Test fun locatesPartialTailWithUnreadNullsAndDiagnosesLocateFailures() {
        val collector = BoxGridCpReader.Collector()
        collector.restore(listOf(547, 530, 496, 492, null, null))
        val incoming = listOf(
            BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100),
            BoxGridCpReader.BoxRow(listOf(492, 480, null), 300, occupiedCount = 2),
        )
        assertEquals(0, collector.locatePage(incoming))
        collector.repairPage(incoming, 0)
        assertEquals(listOf(547, 530, 496, 492, 480, null), collector.flattenedCps())

        assertEquals("empty_page", collector.diagnoseLocateFailure(emptyList()))
        assertEquals("conflict", collector.diagnoseLocateFailure(listOf(
            BoxGridCpReader.BoxRow(listOf(547, 999, 496), 100),
            BoxGridCpReader.BoxRow(listOf(492, 480, null), 300),
        )))
        assertEquals("insufficient_anchors", collector.diagnoseLocateFailure(listOf(
            BoxGridCpReader.BoxRow(listOf(547, null, null), 100),
            BoxGridCpReader.BoxRow(listOf(null, null, null), 300, occupiedCount = 3),
        )))
        assertEquals("tail_mismatch", collector.diagnoseLocateFailure(listOf(
            BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100),
            BoxGridCpReader.BoxRow(listOf(null, null, null), 300),
        )))
        collector.restore(listOf(100, 200, 300, 100, 200, 300))
        assertEquals("ambiguous(2)", collector.diagnoseLocateFailure(listOf(
            BoxGridCpReader.BoxRow(listOf(100, 200, 300), 100),
        )))
    }

    @Test fun singleCpWithTrailingNonAlphanumericSymbolKeepsItsPosition() {
        val line = BoxGridCpReader.RecognizedLine(
            "CP496★",
            640,
            70,
            740,
            100,
            parts = listOf(
                BoxGridCpReader.RecognizedLine("CP", 640, 70, 670, 100),
                BoxGridCpReader.RecognizedLine("496★", 674, 70, 740, 100),
            ),
        )
        val positioned = BoxGridCpReader.positionCpLines(listOf(line))
        assertEquals(1, positioned.size)
        val elements = BoxGridCpReader.extractElementsFromLines(positioned, 900, 500)
        assertEquals(listOf(null, null, 496), BoxGridCpReader.extractRowsFromElements(elements, 900, 500).single().cps)
    }

    @Test fun manualRecollectTrimsFalseOccupiedTrailingEmptySlotsWhenAnchoredAbove() {
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val empty = BoxGridCpReader.Occupancy.EMPTY
        val unknown = BoxGridCpReader.Occupancy.UNKNOWN
        val collector = BoxGridCpReader.Collector()
        collector.appendPage(
            listOf(
                BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100, 3),
                BoxGridCpReader.BoxRow(listOf(null, null, null), 300, 3, listOf(unknown, unknown, occupied)),
            )
        )
        assertEquals(listOf(547, 530, 496, null, null, null), collector.flattenedCps())

        val manualPage = listOf(
            BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100, 3),
            BoxGridCpReader.BoxRow(listOf(492, null, null), 300, 1, listOf(occupied, empty, empty)),
        )
        // Automatic locate keeps false OCCUPIED conservative, while manual locate allows overriding unread false OCCUPIED.
        assertNull(collector.locatePage(manualPage, allowExtend = false, allowOverrideOccupied = false))
        assertEquals(0, collector.locatePage(manualPage, allowExtend = false, allowOverrideOccupied = true))
        collector.repairPage(manualPage, 0, allowOverrideOccupied = true)
        assertEquals(listOf(547, 530, 496, 492), collector.flattenedCps())
    }

    @Test fun editCpAndMinorConflictLocateFixUnreadMisreadWhileProtectingReadSlotsAndWrongBoxes() {
        val collector = BoxGridCpReader.Collector()
        collector.restore(
            listOf(713, 600, 500, 400, 300, 200),
            protectedSlots = setOf(5),
        )
        // Manual edit / clear works on unread slots and rejects protected readSlots.
        assertTrue(collector.editCp(0, 715))
        assertEquals(715, collector.flattenedCps()[0])
        assertTrue(collector.editCp(0, null))
        assertEquals(null, collector.flattenedCps()[0])
        assertTrue(collector.editCp(0, 713))
        assertFalse(collector.editCp(5, 299))

        // 1 misread CP (713 -> 715) with 5 matching CPs (4+ distinct) is accepted by minor-conflict locate and overwritten.
        val correctedPage = listOf(
            BoxGridCpReader.BoxRow(listOf(715, 600, 500), 100),
            BoxGridCpReader.BoxRow(listOf(400, 300, 200), 300),
        )
        assertNull(collector.locatePage(correctedPage))
        assertEquals(0, collector.locatePageAllowingMinorConflicts(correctedPage))
        val corrections = collector.repairPageWithCorrections(correctedPage, 0, overwriteConflicts = true)
        assertEquals(listOf(BoxGridCpReader.Collector.ConflictCorrection(0, 713, 715)), corrections)
        assertEquals(listOf(715, 600, 500, 400, 300, 200), collector.flattenedCps())

        // Conflict on a protected read slot or another box with too many mismatches is rejected.
        assertNull(collector.locatePageAllowingMinorConflicts(listOf(
            BoxGridCpReader.BoxRow(listOf(715, 600, 500), 100),
            BoxGridCpReader.BoxRow(listOf(400, 300, 299), 300),
        )))
        assertNull(collector.locatePageAllowingMinorConflicts(listOf(
            BoxGridCpReader.BoxRow(listOf(715, 600, 999), 100),
            BoxGridCpReader.BoxRow(listOf(888, 300, 777), 300),
        )))
    }

    @Test fun appendPageAcceptsIdenticalLastPageWithDistinctCpsWhenViewportShiftedAndRejectsAmbiguous() {
        val tailPage = listOf(
            BoxGridCpReader.BoxRow(listOf(500, 490, 480), 100),
            BoxGridCpReader.BoxRow(listOf(470, 460, 450), 300),
            BoxGridCpReader.BoxRow(listOf(440, 430, 420), 500),
        )
        val collector = BoxGridCpReader.Collector()
        assertEquals(3, collector.appendPage(tailPage))
        // Bounce at bottom shifts viewport (sameScreen=false) but returns identical distinct tail rows -> accepted at offset 0.
        assertEquals(0, collector.appendPage(tailPage, requireOverlap = true, sameScreen = false))
        assertEquals(0, collector.lastPageOffset)

        // All-identical CPs (distinct < 2) stay rejected when sameScreen=false.
        val flatPage = listOf(BoxGridCpReader.BoxRow(listOf(500, 500, 500), 100))
        val flatCollector = BoxGridCpReader.Collector()
        assertEquals(1, flatCollector.appendPage(flatPage))
        assertEquals(0, flatCollector.appendPage(flatPage, requireOverlap = true, sameScreen = false))
        assertEquals(-1, flatCollector.lastPageOffset)
    }
}
