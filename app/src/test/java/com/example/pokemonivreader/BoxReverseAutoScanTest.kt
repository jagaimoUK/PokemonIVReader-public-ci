package com.example.pokemonivreader

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class BoxReverseAutoScanTest {
    private fun signature(color: Int) = CaptureGate.Signature(
        IntArray(400) { color }
    )

    private fun advance(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    }

    @Test fun scrollsToBottomTapsLastAndCapturesReverseWithCollectedCps() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var pageReads = 0
        var scrolls = 0
        var tapped: Pair<Float, Float>? = null
        val capturedCps = mutableListOf<Int?>()
        var swipesRight = 0
        var doneResult: Pair<String, Boolean>? = null

        var finishedSummary: BoxReverseAutoScan.ScanSummary? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReads++
                val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100))
                result(BoxReverseAutoScan.BoxPageResult(rows, 750f to 200f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = x to y
                appraisal = true
                sig = signature(0x22222222)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) { result(true) }
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                swipesRight++
                sig = signature(0x22222222 + swipesRight * 0x44444444)
                result(true)
            }
            override fun hint(message: String) {}
            override fun finished(summary: BoxReverseAutoScan.ScanSummary) {
                finishedSummary = summary
            }
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(100)
        assertEquals(1, pageReads)
        assertEquals(1, scrolls)

        // Keep signature unchanged -> confirmation scroll + bottom detection + tap
        advance(5200)
        assertEquals(2, scrolls)
        assertNotNull(tapped)
        assertEquals(750f to 200f, tapped)

        // Wait for detail appraisal stabilization & first capture (CP300), then swipe right (CP400), then (CP500)
        advance(8000)
        assertEquals(listOf(300, 400, 500), capturedCps)
        assertEquals(2, swipesRight)
        assertNotNull(doneResult)
        assertTrue(doneResult!!.second)
        assertTrue(doneResult!!.first.contains("保存 3 体"))
        assertNotNull(finishedSummary)
        assertEquals(3, finishedSummary!!.collectedCount)
        assertTrue(finishedSummary!!.verificationReport.contains("500, 400, 300"))
        assertTrue(finishedSummary!!.verificationReport.contains("CP300"))
    }

    @Test fun selectedCardBackgroundMustBeFlatOnBothSidesOfAKnownGridCard() {
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 120))
        val grid = BoxGridSelection.grid(600, 1000, Rect(0, 100, 600, 850), rows)
        val lightGreen = 0xffc3eacb.toInt()
        val white = 0xfffafafa.toInt()
        assertEquals(listOf(grid.slots.first().tap), BoxGridSelection.marked(grid) { x, _ ->
            if (x < 200 || x in 280..320) lightGreen else white
        })
        assertTrue(BoxGridSelection.marked(grid) { x, _ ->
            if (x < 90) lightGreen else white
        }.isEmpty())
        assertTrue(BoxGridSelection.marked(grid) { _, _ -> white }.isEmpty())
        val dark = 0xff334433.toInt()
        val label = grid.slots.first().label
        val ink = BoxGridSelection.labelInk(grid) { x, y -> if (label.contains(x, y)) dark else lightGreen }
        assertTrue(BoxGridSelection.stillSameGrid(ink,
            BoxGridSelection.labelInk(grid) { x, y -> if (label.contains(x, y)) dark else white }))
        assertFalse(BoxGridSelection.stillSameGrid(ink, BoxGridSelection.labelInk(grid) { _, _ -> white }))
    }

    @Test fun normalPaleGreenBackgroundWithoutBottomTagButtonIsNeverTreatedAsSelected() {
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 120))
        val grid = BoxGridSelection.grid(600, 1000, Rect(0, 100, 600, 850), rows)
        val lightGreen = 0xffc3eacb.toInt()
        val white = 0xfffafafa.toInt()
        fun normalPaleGreenPixel(x: Int, @Suppress("UNUSED_PARAMETER") y: Int): Int =
            if (x < 200 || x in 280..320) lightGreen else white

        // No bottom TAG (n) button -> pale green background or "TAG" in a Pokémon name must NOT trigger selection.
        assertNull(BoxGridSelection.detectMarked(grid, emptyList(), ::normalPaleGreenPixel))
        assertNull(BoxGridSelection.detectMarked(
            grid,
            listOf(
                BoxGridCpReader.RecognizedLine("TAG (1)", 100, 400, 220, 440), // inside grid, not bottom bar
                BoxGridCpReader.RecognizedLine("TAG", 100, 860, 180, 900),     // bare TAG without count
                BoxGridCpReader.RecognizedLine("タグ", 240, 860, 320, 900),    // bare タグ without count
            ),
            ::normalPaleGreenPixel,
        ))

        // Real selection mode with bottom TAG (n) / タグ (n) / split TAG + (n) detects only the pale-green card.
        for (bottomLines in listOf(
            listOf(BoxGridCpReader.RecognizedLine("TAG (1)", 120, 860, 260, 905)),
            listOf(BoxGridCpReader.RecognizedLine("タグ (2)", 120, 860, 260, 905)),
            listOf(
                BoxGridCpReader.RecognizedLine("TAG", 120, 860, 190, 905),
                BoxGridCpReader.RecognizedLine("(1)", 196, 860, 250, 905),
            ),
        )) {
            val detected = BoxGridSelection.detectMarked(grid, bottomLines, ::normalPaleGreenPixel)
            assertNotNull(detected)
            assertEquals(listOf(grid.slots.first().tap), detected!!.points)
        }
    }

    @Test fun confirmedSelectionIsClearedBeforeOpeningTheLastCardUsingTheCollectedPlan() {
        runSelectionCase(clears = true)
    }

    @Test fun unchangedSelectionIsNeverRetappedAndPreservesTheCheckpoint() {
        runSelectionCase(clears = false)
    }

    private fun runSelectionCase(clears: Boolean) {
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100))
        val grid = BoxGridSelection.grid(900, 1600, Rect(0, 100, 900, 1200), rows)
        val selected = mutableListOf(grid.slots.first().tap, grid.slots.last().tap)
        val originallySelected = selected.toList()
        val finalTap = 750f to 285f
        val taps = mutableListOf<Pair<Float, Float>>()
        var appraisal = false
        var pageReads = 0
        var savedCheckpoint: BoxReverseAutoScan.ResumeState? = null
        var finishedSummary: BoxReverseAutoScan.ScanSummary? = null
        var capturedCp: Int? = null
        lateinit var scan: BoxReverseAutoScan
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(signature(0x11111111), SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                val selection = if (++pageReads == 1) null else BoxGridSelection.Marked(grid, selected.toList(), emptySet())
                result(BoxReverseAutoScan.BoxPageResult(rows, finalTap, selection))
            }
            override fun boxSelection(marked: BoxGridSelection.Marked, after: Long): List<Pair<Float, Float>>? =
                selected.toList().takeIf { SystemClock.elapsedRealtime() > after }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                val point = x to y
                taps += point
                assertEquals(listOf(500, 400, 300), savedCheckpoint?.collectedCps)
                assertEquals(2, savedCheckpoint?.cpIndex)
                if (point == finalTap) {
                    assertTrue(selected.isEmpty())
                    appraisal = true
                } else if (clears) assertTrue(selected.remove(point))
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("No appraisal action before the last card opens")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCp = cpOverride
                scan.cancel()
            }
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { savedCheckpoint = state }
            override fun hint(message: String) = Unit
            override fun finished(summary: BoxReverseAutoScan.ScanSummary) { finishedSummary = summary }
        }
        scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(25_000)
        assertEquals(2, pageReads)
        assertEquals(listOf(500, 400, 300), savedCheckpoint?.collectedCps)
        assertEquals(2, savedCheckpoint?.cpIndex)
        if (clears) {
            assertEquals(originallySelected + finalTap, taps)
            assertEquals(300, capturedCp)
        } else {
            assertEquals(originallySelected.take(1), taps)
            assertNull(capturedCp)
            assertEquals(BoxReverseAutoScan.StopReason.BOX_SELECTION_UNRESOLVED, finishedSummary?.reason)
        }
    }

    @Test fun opensAppraisalAcrossMultipleStepsAfterTappingLastCard() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var opens = 0
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(
                    listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 100)),
                    500f to 200f
                ))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                sig = signature(0x22222222)
                appraisal = false
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) {
                opens++
                // 1st fails during transition, 2nd opens menu, 3rd taps appraise, 4th taps leader intro
                if (opens >= 4) appraisal = true
                result(opens >= 2)
            }
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x33333333)
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(100)
        advance(5200) // confirmation scroll + bottom detection + tap
        advance(10_000) // 4 openAppraisal steps + capture + swipe + capture
        assertTrue("Expected >= 4 openAppraisal calls, got $opens", opens >= 4)
        assertEquals(listOf(400, 500), capturedCps)
        assertTrue(doneResult?.second == true)
    }

    @Test fun savesCheckpointOnStopAndResumesWithoutRescanningBox() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x22222222)
        var appraisal = true
        var pageReads = 0
        var savedCheckpoint: BoxReverseAutoScan.ResumeState? = null
        var cleared = false
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReads++
                result(BoxReverseAutoScan.BoxPageResult(emptyList(), null))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x44444444)
                result(true)
            }
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) {
                savedCheckpoint = state
            }
            override fun clearCheckpoint() {
                cleared = true
                savedCheckpoint = null
            }
            override fun hint(message: String) {}
        }

        val initialResume = BoxReverseAutoScan.ResumeState(
            collectedCps = listOf(500, 400, 300),
            cpIndex = 1,
            saved = 1,
            lastTapPoint = 750f to 200f
        )
        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start(initialResume)
        advance(5000)

        assertEquals(0, pageReads)
        assertEquals(listOf(400, 500), capturedCps)
        assertTrue(cleared)
        assertNull(savedCheckpoint)
        assertTrue(doneResult?.second == true)
        assertTrue(doneResult?.first?.contains("保存 3 体") == true)
    }

    @Test fun unchangedFrameAfterSwipeRetriesAndPreservesCheckpointInsteadOfCompletingEarly() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x22222222)
        var swipesRight = 0
        var savedCheckpoint: BoxReverseAutoScan.ResumeState? = null
        var cleared = false
        var stoppedReason: BoxReverseAutoScan.StopReason? = null
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), true)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(
                    listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100)),
                    750f to 200f
                ))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                swipesRight++
                result(true)
            }
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) {
                savedCheckpoint = state
            }
            override fun clearCheckpoint() {
                cleared = true
                savedCheckpoint = null
            }
            override fun hint(message: String) {}
            override fun stopped(stage: BoxReverseAutoScan.Stage, reason: BoxReverseAutoScan.StopReason, saved: Int, collectedCps: Int) {
                stoppedReason = reason
            }
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start(BoxReverseAutoScan.ResumeState(listOf(500, 400, 300), cpIndex = 2, saved = 0))
        advance(10_000)

        assertEquals(3, swipesRight) // 1 initial + 2 retries
        assertEquals(BoxReverseAutoScan.StopReason.SWIPE_FAILED, stoppedReason)
        assertFalse(cleared)
        assertNotNull(savedCheckpoint)
        assertEquals(1, savedCheckpoint!!.cpIndex)
        assertEquals(1, savedCheckpoint!!.saved)
        assertEquals(false, doneResult?.second)
    }

    @Test fun continuesBoxScanWhenConfirmationScrollMovesScreen() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var pageReads = 0
        var scrolls = 0
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReads++
                val rows = if (pageReads == 1) {
                    listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100))
                } else {
                    listOf(
                        BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100),
                        BoxGridCpReader.BoxRow(listOf(200, null, null), 300),
                    )
                }
                result(BoxReverseAutoScan.BoxPageResult(rows, 250f to 350f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                // 1st scroll fails to change screen; 2nd (confirmation) scroll succeeds!
                if (scrolls == 2) {
                    sig = signature(0x22222222)
                }
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x33333333)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x44444444 + capturedCps.size * 0x11111111)
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(12_000)

        assertTrue(pageReads >= 3)
        assertEquals(listOf(200, 300, 400, 500), capturedCps)
        assertTrue(doneResult?.second == true)
    }

    @Test fun unboundedReverseContinuesWithNullCpOverrideUntilSwipeStopsAtHead() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var swipes = 0
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), true)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {}
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", 888, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                swipes++
                if (swipes <= 2) {
                    sig = signature(0x11111111 + swipes * 0x22222222)
                }
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start(
            BoxReverseAutoScan.ResumeState(
                collectedCps = emptyList(),
                cpIndex = -1,
                saved = 5,
                unboundedReverse = true,
            )
        )
        advance(12_000)

        assertEquals(listOf<Int?>(null, null), capturedCps)
        assertTrue(doneResult?.second == true)
        assertTrue(doneResult?.first?.contains("保存 7 体") == true)
    }

    @Test fun doesNotLoopAtBottomWhenScrollCausesTransientFlicker() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var scrolls = 0
        var tapped: Pair<Float, Float>? = null
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(
                    listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100)),
                    750f to 200f
                ))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                // Simulate brief overscroll bounce that returns to the exact same frame before 350ms
                sig = signature(0x55555555)
                main.postDelayed({ sig = signature(0x11111111) }, 150L)
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = x to y
                appraisal = true
                sig = signature(0x22222222)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x22222222 + capturedCps.size * 0x11111111)
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(12_000)

        assertEquals(2, scrolls)
        assertNotNull(tapped)
        assertEquals(listOf(300, 400, 500), capturedCps)
        assertTrue(doneResult?.second == true)
    }

    @Test fun doesNotTreatDuplicateOcrAsProofOfTheBottom() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var scrolls = 0
        var pageReads = 0
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReads++
                result(BoxReverseAutoScan.BoxPageResult(
                    listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100)),
                    750f to 200f
                ))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                if (scrolls == 1) sig = signature(0x22222222)
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x55555555)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps.add(cpOverride)
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x55555555 + capturedCps.size * 0x11111111)
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(15_000)

        assertEquals(3, pageReads)
        assertEquals(3, scrolls)
        assertEquals(listOf(300, 400, 500), capturedCps)
        assertTrue(doneResult?.second == true)
    }

    @Test fun stopsWithFrameUnavailableInsteadOfHangingWhenInitialBoxFrameIsNull() {
        val main = Handler(Looper.getMainLooper())
        var stoppedReason: BoxReverseAutoScan.StopReason? = null
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame(): ReaderAutoScan.Frame? = null
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {}
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {}
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun hint(message: String) {}
            override fun stopped(stage: BoxReverseAutoScan.Stage, reason: BoxReverseAutoScan.StopReason, saved: Int, collectedCps: Int) {
                stoppedReason = reason
            }
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(12_000)

        assertEquals(BoxReverseAutoScan.StopReason.FRAME_UNAVAILABLE, stoppedReason)
        assertEquals(false, doneResult?.second)
    }

    @Test fun skipsAndContinuesWhenReadFailsAndPendingTagSucceeds() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x44444444)
        var appraisal = false
        var cpIndexCaptureCount = 0
        var holdCalls = 0
        var reopenCalls = 0
        val capturedCps = mutableListOf<Int?>()
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(listOf(BoxGridCpReader.BoxRow(listOf(100, 200), 100)), 400f to 300f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x55555555)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) {
                reopenCalls++
                appraisal = true
                result(true)
            }
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                cpIndexCaptureCount++
                if (cpIndexCaptureCount <= 3) {
                    result(OverlayIvProcessor.Outcome("fail", false, null, null, OverlayIvProcessor.Phase.FAILED, recordId))
                } else {
                    capturedCps += cpOverride
                    result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
                }
            }
            override fun holdCurrent(
                expected: ReaderAutoScan.Frame,
                expectedCp: Int?,
                result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit,
            ) {
                holdCalls++
                appraisal = false
                result(
                    com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result(
                        true,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Stage.DONE,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Reason.VERIFIED,
                    )
                )
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                assertTrue("Reopen appraisal before swiping to the next individual", appraisal)
                sig = signature(0x66666666)
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(12_000)

        assertEquals(1, holdCalls)
        assertEquals(1, reopenCalls)
        assertEquals(listOf(100), capturedCps)
        assertEquals(true, doneResult?.second)
    }

    @Test fun stopsWhenReadFailsAndPendingTagFails() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x44444444)
        var appraisal = false
        var stoppedReason: BoxReverseAutoScan.StopReason? = null
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(listOf(BoxGridCpReader.BoxRow(listOf(100, 200), 100)), 400f to 300f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x55555555)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                result(OverlayIvProcessor.Outcome("fail", false, null, null, OverlayIvProcessor.Phase.FAILED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun hint(message: String) {}
            override fun stopped(stage: BoxReverseAutoScan.Stage, reason: BoxReverseAutoScan.StopReason, saved: Int, collectedCps: Int) {
                stoppedReason = reason
            }
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(12_000)

        assertEquals(BoxReverseAutoScan.StopReason.READ_FAILED, stoppedReason)
        assertEquals(false, doneResult?.second)
        assertTrue(doneResult?.first?.contains("#pendingタグも付けられませんでした") == true)
    }
    @Test fun rereadsAnUnreadCpWhileScrollingBackBeforeOpeningLastCard() {
        val main = Handler(Looper.getMainLooper())
        var tapped = false
        var review: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var view = 1
        var reopened = false
        var refreshed = false
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(signature(if (view == 1) 0x44444444 else 0x66666666), SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                if (reopened && view == 0) refreshed = true
                result(BoxReverseAutoScan.BoxPageResult(
                    listOf(BoxGridCpReader.BoxRow(listOf(500, if (refreshed) 400 else null, 300), 100)), 400f to 300f))
            }
            override fun reviewMissingBoxCps(positions: List<String>, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                assertEquals(listOf("上から1行目・中央"), positions)
                review = result
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun scrollBox(up: Boolean, careful: Boolean, result: (Boolean) -> Unit) {
                assertTrue(careful)
                if (up) {
                    reopened = true
                    view = 0
                } else view = 1
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = true
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(false)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected capture")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected swipe")
            override fun hint(message: String) {}
        }
        val scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start()
        advance(8_000)
        assertNotNull(review)
        assertFalse(tapped)
        review?.invoke(BoxReverseAutoScan.BoxCpDecision.RETRY_LIST)
        advance(12_000)
        assertTrue(refreshed)
        assertTrue(tapped)
        scan.cancel()
    }

    @Test fun resumeRejectsAnObservedDifferentCpAndPreservesTheLastSavedLabel() {
        val main = Handler(Looper.getMainLooper())
        var visibleCp = 401
        val captures = mutableListOf<Int?>()
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(signature(0x44444444), SystemClock.elapsedRealtime(), true)
            override fun readOpenIndividualCp(result: (Int?) -> Unit) = result(visibleCp)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) = error("unexpected grid read")
            override fun scrollBoxDown(result: (Boolean) -> Unit) = error("unexpected scroll")
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = error("unexpected tap")
            override fun openAppraisal(result: (Boolean) -> Unit) = error("appraisal already open")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                captures += cpOverride
                result(OverlayIvProcessor.Outcome("ok", true))
            }
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected swipe")
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun hint(message: String) {}
        }
        val resume = BoxReverseAutoScan.ResumeState(listOf(500, 400), 0, 1, lastSavedLabel = "1体目・CP400")
        var completed: Boolean? = null
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start(resume)
        advance(1_000)
        assertEquals(false, completed)
        assertTrue(captures.isEmpty())
        assertEquals("1体目・CP400", checkpoint?.lastSavedLabel)

        visibleCp = 500
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start(checkpoint)
        advance(2_000)
        assertEquals(listOf(500), captures)
        assertEquals(true, completed)
    }

}
