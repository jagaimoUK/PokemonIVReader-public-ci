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

    @Test fun mixedBoxCarriesRecoveredBadgesAndContinuesPastAmbiguousSlotsWithoutRetryOrTagging() {
        val top = BoxGridCpReader.BoxRow(listOf(500, 400, null), 100)
        val bottom = BoxGridCpReader.BoxRow(listOf(250, 250), 300)
        val rows = listOf(top, bottom)
        val fullRows = listOf(top.fill(2, 300), bottom)
        var sig = signature(0x11111111)
        var appraisal = false
        var recaptures = 0
        var taps = 0
        var swipes = 0
        var completed = false
        val seen = mutableListOf<Pair<Int?, ShadowRecognizer.BoxEvidence?>>()
        val confirmed = mutableListOf<String>()
        val progress = mutableListOf<String>()
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                val currentRows = if (recaptures == 0) rows else fullRows
                val statuses = BoxSlotStatus.observe(currentRows) { slot ->
                    when (slot) {
                        BoxGridCpReader.Slot(0, 1), BoxGridCpReader.Slot(1, 0) -> setOf(BoxSlotStatus.SHADOW)
                        else -> emptySet()
                    }
                }
                // No reference JPEG is available. Only the already-read BOX pixels matter.
                result(BoxReverseAutoScan.BoxPageResult(currentRows, 500f to 355f, statuses = statuses))
            }
            override fun recaptureBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                recaptures++
                val statuses = BoxSlotStatus.observe(fullRows) { slot ->
                    when (slot) {
                        BoxGridCpReader.Slot(0, 2) -> setOf(BoxSlotStatus.PURIFIED)
                        BoxGridCpReader.Slot(0, 0) -> setOf(BoxSlotStatus.SHADOW)
                        else -> emptySet()
                    }
                }
                result(BoxReverseAutoScan.BoxPageResult(fullRows, 500f to 355f, statuses = statuses))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                taps++
                appraisal = true
                sig = signature(0x33333333)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("Appraisal is already open")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) =
                error("BOX capture must carry the slot evidence")
            override fun captureBoxDetail(
                frame: ReaderAutoScan.Frame,
                recordId: String,
                cpOverride: Int?,
                boxStatus: ShadowRecognizer.BoxEvidence?,
                result: (OverlayIvProcessor.Outcome) -> Unit,
            ) {
                seen += cpOverride to boxStatus
                val mode = ShadowRecognizer.Mode.NORMAL_ONLY
                val original = ReaderShadowControls.decide(mode, false, emptyList())
                val decision = ShadowRecognizer.withBoxStatus(original, boxStatus, false)
                val pending = decision.state == ShadowRecognizer.State.UNKNOWN
                result(OverlayIvProcessor.Outcome(
                    decision.state.label, true, "1,2,3", cpOverride,
                    if (pending) OverlayIvProcessor.Phase.REVIEW else OverlayIvProcessor.Phase.SAVED,
                    recordId, pendingTagVisible = pending, boxStatusReviewOnly = pending,
                    shadowState = decision.state,
                ))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                swipes++
                sig = signature(if (swipes % 2 == 0) 0x33333333 else 0x77777777)
                result(true)
            }
            override fun saved(recordId: String) { confirmed += recordId }
            override fun hint(message: String) { progress += message }
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, done -> completed = done }
        scan.start()
        advance(22_000)
        assertEquals(listOf(
            250 to null,
            250 to ShadowRecognizer.BoxEvidence.SHADOW,
            300 to ShadowRecognizer.BoxEvidence.PURIFIED,
            400 to ShadowRecognizer.BoxEvidence.SHADOW,
            500 to ShadowRecognizer.BoxEvidence.SHADOW,
        ), seen)
        assertEquals(1, recaptures)
        assertEquals(1, taps)
        assertEquals(4, swipes)
        assertEquals(5, confirmed.size)
        assertTrue(progress.any { it.contains("BOX：シャドウ") })
        assertTrue(progress.any { it.contains("保存済み：2体目・CP250・シャドウ") })
        assertTrue(progress.any { it.contains("直前：2体目・CP250・シャドウ") })
        assertTrue(progress.any { it.contains("保存済み：3体目・CP300・リトレーン") })
        assertTrue(progress.any { it.contains("保存済み：5体目・CP500・シャドウ") })
        assertTrue(completed)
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
                val middle = BoxGridCpReader.RecognizedLine("CP400", 350, 80, 440, 120)
                val right = BoxGridCpReader.RecognizedLine("CP300", 720, 80, 820, 120)
                val lines = mutableListOf(
                    BoxGridCpReader.RecognizedLine("CP500", 35, 80, 120, 120),
                    BoxGridCpReader.RecognizedLine("CP400 CP300", 350, 80, 820, 120, listOf(middle, right)),
                )
                if (pageReads > 1) lines.add(BoxGridCpReader.RecognizedLine("CP200", 35, 280, 120, 320))
                val elements = BoxGridCpReader.extractElementsFromLines(lines, 900, 500)
                val rows = BoxGridCpReader.extractRowsFromElements(elements, 900, 500)
                result(BoxReverseAutoScan.BoxPageResult(rows, 250f to 350f))
            }
            override fun recaptureBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                error("A merged OCR line does not require another capture")
            }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                error("The right CP was already recognized and the BOX should keep scrolling")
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

        assertEquals(2, pageReads)
        assertEquals(3, scrolls)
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

    @Test fun identicalCpPageAfterMotionIsNotAssignedToTheSavedPage() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var scrolls = 0
        var pageReads = 0
        val capturedCps = mutableListOf<Int?>()
        var reviewShown: BoxReverseAutoScan.BoxCpReview? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null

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
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                reviewShown = review
            }
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
        }

        val scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start()
        advance(15_000)

        assertEquals(2, pageReads)
        assertEquals(1, scrolls)
        assertTrue(capturedCps.isEmpty())
        assertNotNull(reviewShown?.message)
        assertEquals(listOf(500, 400, 300), checkpoint?.collectedCps)
        assertEquals(true, checkpoint?.pendingPage)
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
        assertEquals(false, doneResult?.second)
        assertTrue(doneResult!!.first.contains("未保存"))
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
    private open class PartialBoxPort : BoxReverseAutoScan.Port {
        var signature = CaptureGate.Signature(IntArray(400) { 0x44444444 })
        var rows = listOf(BoxGridCpReader.BoxRow(listOf(500, null, 300), 100))
        var recaptured = rows
        var manualRows = rows
        var localCp: Int? = null
        var expectedGap = BoxGridCpReader.Slot(0, 1)
        var recaptures = 0
        var localAttempts = 0
        var manualReads = 0
        var scrolls = 0
        var taps = 0
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        var review: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var returnAvailable = false
        var cachedRows: List<BoxGridCpReader.BoxRow>? = null
        var cachedReads = 0
        var resets = 0
        var boxStatusEvidence = emptyMap<BoxGridCpReader.Slot, Set<BoxSlotStatus>>()
        val savedStatusEdits = mutableListOf<Triple<BoxReverseAutoScan.SavedSlotRecord, BoxSlotStatus, Boolean>>()
        var statusUpdateAllowed = true
        override fun updateSavedStatus(record: BoxReverseAutoScan.SavedSlotRecord, status: BoxSlotStatus, manual: Boolean): Boolean {
            if (!statusUpdateAllowed) return false
            savedStatusEdits += Triple(record, status, manual)
            return true
        }

        override fun foreground() = true
        override fun frame() = ReaderAutoScan.Frame(signature, SystemClock.elapsedRealtime(), false)
        private fun page(value: List<BoxGridCpReader.BoxRow>): BoxReverseAutoScan.BoxPageResult {
            val refs = if (boxStatusEvidence.isEmpty()) null else {
                val rects = value.indices.flatMap { row -> (0..2).map { row to it } }
                    .associateWith { floatArrayOf(0f, 0f, 1f, 1f) }
                BoxReverseAutoScan.BoxReferenceSnapshot("synthetic.jpg", 1234L, rects, rects)
            }
            return BoxReverseAutoScan.BoxPageResult(
                value, 400f to 300f, cardTapPoint = { _, col -> (100f + 300f * col) to 300f },
                referenceSnapshot = refs,
                statuses = BoxSlotStatus.observe(value) { boxStatusEvidence[it].orEmpty() },
            )
        }

        override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
            result(page(rows).copy(recover = { slots, done ->
                localAttempts++
                assertEquals(setOf(expectedGap), slots)
                val cp = localCp
                done(page(rows.mapIndexed { i, row ->
                    if (cp != null && i == expectedGap.row) row.fill(expectedGap.column, cp) else row
                }))
            }))
        }
        override fun recaptureBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
            recaptures++
            result(page(recaptured))
        }
        override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
            manualReads++
            result(page(manualRows))
        }
        override fun readCachedBoxPage(result: (BoxReverseAutoScan.BoxPageResult?) -> Unit) {
            cachedReads++
            result(cachedRows?.let { page(it).copy(frame = frame()) })
        }
        override fun resetCpList(): Boolean {
            resets++
            checkpoint = null
            return true
        }
        override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
            this.review = review
            decision = result
        }
        override fun showReturnToBox(available: Boolean) { returnAvailable = available }
        override fun scrollBoxDown(result: (Boolean) -> Unit) { scrolls++; result(true) }
        override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) { taps++; result(true) }
        override fun openAppraisal(result: (Boolean) -> Unit) = result(false)
        override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) =
            error("unexpected capture")
        override fun swipeRight(result: (Boolean) -> Unit): Unit = error("unexpected swipe")
        override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
        override fun hint(message: String) {}
    }

    private inner class NudgePort : PartialBoxPort() {
        val full = (0..3).map { i ->
            BoxGridCpReader.BoxRow(List(3) { 900 - 3 * i - it }, 150 + i * 430)
        }
        val gap = full.dropLast(1) + full.last().setCp(1, null)
        val gestures = mutableListOf<Pair<Boolean, Boolean>>()
        var available = true
        var inFront = true
        var freeze = false
        var moved = full.drop(1)
        var returning: List<BoxGridCpReader.BoxRow>? = null
        var delayed: (() -> Unit)? = null
        var delayRead = false
        var pageAfterScroll: List<BoxGridCpReader.BoxRow>? = null
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), this) { _, _ -> }
        init {
            rows = gap
            recaptured = gap
            expectedGap = BoxGridCpReader.Slot(3, 1)
        }
        override fun foreground() = inFront
        override fun canRepositionBox() = available
        override fun frame() = ReaderAutoScan.Frame(signature, SystemClock.elapsedRealtime(), false, signature)
        override fun scrollBox(up: Boolean, careful: Boolean, result: (Boolean) -> Unit) {
            gestures += up to careful
            if (careful && !freeze) {
                val restore = returning?.takeIf { !up }
                signature = signature(if (restore == null) 0x11111111 else 0x44444444)
                recaptured = restore ?: moved
            } else if (!careful && gestures.size == 1 && pageAfterScroll != null) {
                signature = signature(0x77777777)
                rows = pageAfterScroll!!
            }
            result(true)
        }
        override fun recaptureBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
            super.recaptureBoxPage { page ->
                val fresh = page.copy(frame = frame())
                if (delayRead && gestures.isNotEmpty()) delayed = { result(fresh) }
                else result(fresh)
            }
        }
        override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
            taps++
            scan.cancel()
            result(true)
        }
        fun runScan() {
            scan.start(expectedTotalCount = 12)
            advance(9_000)
        }
    }

    @Test fun autoNudgeRepairsLowerGapThenUsesUsualBottomProof() {
        val p = NudgePort()
        p.runScan()
        assertEquals(listOf(false to true, false to false), p.gestures)
        assertEquals(2, p.recaptures)
        assertEquals(p.full.flatMap { it.cps }, p.checkpoint?.collectedCps)
        assertNull(p.review)
        assertEquals(1, p.taps)
    }

    @Test fun autoNudgeReacquiresCleanOverlapAfterFailedForwardPlacement() {
        val p = NudgePort().apply {
            rows = full
            pageAfterScroll = full.map { it.copy(cps = listOf(301, 302, 303)) }
        }
        p.runScan()
        assertEquals(listOf(false to false, true to true, false to false), p.gestures)
        assertEquals(1, p.recaptures)
        assertEquals(1, p.taps)
    }

    @Test fun autoNudgeFrozenOrConflictingPageKeepsKnownCpsAndStopsMoving() {
        for (case in 0..2) {
            val p = NudgePort().apply {
                if (case == 0) freeze = true
                if (case == 1) moved = listOf(full[1].setCp(0, 222)) + full.takeLast(2)
                if (case == 2) moved = gap.drop(1)
            }
            p.runScan()
            assertEquals(listOf(false to true), p.gestures)
            assertEquals(if (case == 0) 1 else 2, p.recaptures)
            assertEquals(p.gap.flatMap { it.cps }, p.checkpoint?.collectedCps)
            assertNotNull(p.review)
            assertEquals(0, p.taps)
            p.scan.cancel()
        }
    }

    @Test fun autoNudgeNeverRunsOnCleanPageOrWhenControlIsUnavailable() {
        val clean = NudgePort().apply { rows = full }
        clean.runScan()
        assertEquals(listOf(false to false), clean.gestures)
        assertEquals(0, clean.recaptures)
        assertEquals(1, clean.taps)
        val blocked = NudgePort().apply { available = false }
        blocked.runScan()
        assertTrue(blocked.gestures.isEmpty())
        assertNotNull(blocked.review)
        blocked.scan.cancel()
    }

    @Test fun autoNudgeAtKnownBottomRestoresOnlyAfterUniqueReturnToLastRow() {
        val p = NudgePort()
        val original = p.full.dropLast(1) + p.full.last().copy(cps = listOf(null, null, null))
        p.rows = original.drop(1)
        p.moved = p.full.dropLast(1)
        p.returning = p.full.drop(1)
        p.scan.start(candidatePlan = BoxReverseAutoScan.ResumeState(original.flatMap { it.cps }, 11, 0))
        advance(8_000)
        assertEquals(listOf(true to true, false to true), p.gestures)
        assertEquals(p.full.flatMap { it.cps }, p.checkpoint?.collectedCps)
        assertEquals(1, p.taps)
    }

    @Test fun autoNudgeRejectsWeakIdenticalCpAlignmentAndForgetsOldTap() {
        val p = NudgePort().apply {
            rows = gap.map { row -> row.copy(cps = row.cps.map { it?.let { 777 } }) }
            recaptured = rows
            moved = full.drop(1).map { it.copy(cps = listOf(777,777,777)) }
        }
        p.runScan()
        assertEquals(1, p.gestures.size)
        assertEquals(p.rows.flatMap { it.cps }, p.checkpoint?.collectedCps)
        assertTrue(p.checkpoint!!.pendingPage)
        p.signature = signature(0x44444444)
        p.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.StartIv)
        assertEquals(0, p.taps)
        p.scan.cancel()
    }

    @Test fun autoNudgeDiscardsLateReadAfterCancelOrForegroundLoss() {
        for (cancel in listOf(false, true)) {
            val p = NudgePort().apply { delayRead = true }
            p.runScan()
            if (cancel) p.scan.cancel() else p.inFront = false
            checkNotNull(p.delayed).invoke()
            advance(3_000)
            assertEquals(1, p.gestures.size)
            assertEquals(0, p.taps)
            assertEquals(p.gap.flatMap { it.cps }, p.checkpoint?.collectedCps)
        }
    }

    @Test fun statusHintsFollowSlotsWithIdenticalCpAndConflictFallsBackToUnknown() {
        val left = BoxGridCpReader.Slot(0, 0)
        val missing = BoxGridCpReader.Slot(0, 1)
        val right = BoxGridCpReader.Slot(0, 2)
        val port = PartialBoxPort().apply {
            rows = listOf(BoxGridCpReader.BoxRow(listOf(500, null, 500), 100))
            recaptured = rows
            manualRows = rows
            boxStatusEvidence = mapOf(
                left to setOf(BoxSlotStatus.SHADOW),
                missing to setOf(BoxSlotStatus.NORMAL),
                right to setOf(BoxSlotStatus.PURIFIED),
            )
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        fun hint(index: Int) = port.review!!.referenceForIndex!!.invoke(index)!!.statusHint
        assertEquals(BoxSlotStatus.SHADOW, hint(0))
        assertEquals(BoxSlotStatus.UNKNOWN, hint(1))
        assertEquals(BoxSlotStatus.PURIFIED, hint(2))
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(1))
        assertEquals("✦", port.review!!.badgeLabel(2))

        port.boxStatusEvidence = mapOf(left to setOf(BoxSlotStatus.PURIFIED), right to emptySet())
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertEquals(BoxSlotStatus.UNKNOWN, hint(0))
        assertEquals(BoxSlotStatus.UNKNOWN, hint(2))

        scan.cancel()
        val resumed = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        resumed.start(port.checkpoint!!)
        assertNull(port.review!!.referenceForIndex!!.invoke(0))
        assertNull(port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(2))
        resumed.cancel()
    }

    @Test fun explicitStatusRereadAndManualEditKeepCpPlanAndDoNotStartIv() {
        val port = PartialBoxPort()
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        val original = port.checkpoint!!.collectedCps
        val recaptures = port.recaptures
        val selected = BoxGridCpReader.Slot(0, 0)
        port.boxStatusEvidence = mapOf(
            selected to setOf(BoxSlotStatus.SHADOW),
            BoxGridCpReader.Slot(0, 2) to setOf(BoxSlotStatus.PURIFIED))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.RecollectStatus(0))
        assertEquals(1, port.manualReads)
        assertEquals(recaptures, port.recaptures)
        assertEquals(original, port.checkpoint!!.collectedCps)
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(2))
        assertEquals(0, port.taps)

        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(0, BoxSlotStatus.NORMAL))
        assertEquals(BoxSlotStatus.NORMAL, port.checkpoint!!.slotStatuses[0]?.manualStatus)
        assertNull(port.review!!.badgeLabel(0))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(0, BoxSlotStatus.PURIFIED))
        assertEquals("✦", port.review!!.badgeLabel(0))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(0, BoxSlotStatus.UNKNOWN))
        assertNull(port.checkpoint!!.slotStatuses[0])
        assertEquals(original, port.checkpoint!!.collectedCps)
        assertEquals(1, port.manualReads)
        assertEquals(0, port.taps)
        scan.cancel()
    }

    @Test fun completedBoxStatusReviewUpdatesOnlyLinkedRecordAndRetainsAllReadSlots() {
        val port = PartialBoxPort().apply {
            rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100))
            manualRows = rows
        }
        val link = BoxReverseAutoScan.SavedSlotRecord(500, "history-500")
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start(BoxReverseAutoScan.ResumeState(listOf(500, 400, 300), -1, 3,
            collectingCps = true, collectionComplete = true, readSlots = setOf(0, 1, 2),
            savedRecords = mapOf(0 to link)))
        assertEquals(setOf(0), port.review!!.savedRecordSlots)
        port.boxStatusEvidence = mapOf(BoxGridCpReader.Slot(0, 0) to setOf(BoxSlotStatus.SHADOW))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.RecollectStatus(0))
        assertEquals(listOf(Triple(link, BoxSlotStatus.SHADOW, false)), port.savedStatusEdits)
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertEquals(setOf(0, 1, 2), port.checkpoint!!.readSlots)
        port.statusUpdateAllowed = false
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(0, BoxSlotStatus.NORMAL))
        assertEquals("🔥", port.review!!.badgeLabel(0))
        port.statusUpdateAllowed = true
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(0, BoxSlotStatus.PURIFIED))
        assertEquals(Triple(link, BoxSlotStatus.PURIFIED, true), port.savedStatusEdits.last())
        assertEquals("✦", port.review!!.badgeLabel(0))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(1, BoxSlotStatus.NORMAL))
        assertEquals(2, port.savedStatusEdits.size)
        assertEquals(0, port.taps)
        assertEquals(1, port.manualReads)
        scan.cancel()
    }

    @Test fun stateEvidenceRequiresAPositiveAndUnambiguousObservationInTheCpFrame() {
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 500, null), 100),
            BoxGridCpReader.BoxRow(listOf(300, null, null), 200))
        val observations = BoxSlotStatus.observe(rows) { slot ->
            when (slot) {
                BoxGridCpReader.Slot(0, 0) -> setOf(BoxSlotStatus.UNKNOWN)
                BoxGridCpReader.Slot(0, 1) -> setOf(BoxSlotStatus.SHADOW, BoxSlotStatus.PURIFIED)
                BoxGridCpReader.Slot(1, 0) -> setOf(BoxSlotStatus.NORMAL)
                else -> error("A missing CP cannot be associated with state evidence")
            }
        }
        assertEquals(BoxSlotStatus.UNKNOWN, observations.getValue(BoxGridCpReader.Slot(0, 0)).hint)
        assertEquals(BoxSlotStatus.UNKNOWN, observations.getValue(BoxGridCpReader.Slot(0, 1)).hint)
        assertEquals(BoxSlotStatus.NORMAL, observations.getValue(BoxGridCpReader.Slot(1, 0)).hint)
    }

    @Test fun localPartialReadStopsBeforeRecaptureAndAutomaticallyStartsIvAtTheBottom() {
        val port = PartialBoxPort().apply { localCp = 400 }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        assertEquals(1, port.localAttempts)
        assertEquals(0, port.recaptures)
        assertEquals(1, port.scrolls)
        assertEquals(0, port.taps)
        advance(5_000)
        assertEquals(1, port.taps)
        assertEquals(1, port.localAttempts)
        assertEquals(0, port.recaptures)
        assertNull(port.review)
        scan.cancel()
    }

    @Test fun oneRecapturePreservesPriorCpsAndRejectsAChangedNeighbour() {
        val port = PartialBoxPort().apply {
            recaptured = listOf(BoxGridCpReader.BoxRow(listOf(599, 400, 300), 100))
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        assertEquals(1, port.localAttempts)
        assertEquals(1, port.recaptures)
        assertEquals(0, port.scrolls)
        assertEquals(listOf(500, null, 300), port.checkpoint?.collectedCps)
        assertEquals("中央列（同じ行 左CP500／右CP300）", port.review?.missing?.single()?.label)

        port.manualRows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        assertEquals(1, port.manualReads)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
        advance(5_000)
        assertEquals(1, port.taps)
        assertEquals(1, port.recaptures)
        scan.cancel()
    }

    @Test fun recaptureFillsOnlyTheRequestedSlotWhenItsOccupancyEstimateDropsAKnownCard() {
        val port = PartialBoxPort().apply {
            recaptured = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 102))
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        assertEquals(1, port.recaptures)
        assertEquals(1, port.scrolls)
        assertNull(port.review)
        scan.cancel()
    }

    @Test fun interruptionKeepsMissingCpAndCanEnterItBeforeResumingFromMatchingNeighbours() {
        val port = PartialBoxPort()
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        scan.cancel()
        val checkpoint = port.checkpoint!!
        assertTrue(checkpoint.collectingCps)
        assertFalse(checkpoint.collectionComplete)

        val resumed = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        resumed.start(checkpoint)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EnterCp(1, 400))
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        // Entering CP for a known slot is ignored.
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EnterCp(0, 999))
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        port.manualRows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 160))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertEquals(1, port.scrolls)
        advance(5_000)
        assertEquals(1, port.taps)
        assertTrue(port.returnAvailable)
        resumed.requestBoxCollection()
        assertTrue(port.checkpoint!!.collectingCps)
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        resumed.cancel()
    }

    @Test fun leavingGapUntilBottomDoesNotRetakePhotoOrAutoStartIv() {
        val port = PartialBoxPort()
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
        advance(5_000)
        assertTrue(port.checkpoint!!.collectionComplete)
        assertEquals(1, port.recaptures)
        assertEquals(0, port.taps)
        assertNotNull(port.review)
        assertFalse(port.review!!.canContinueCollection)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EnterCp(1, 400))
        assertEquals(1, port.taps)
        assertEquals(listOf(500, 400, 300), port.checkpoint?.collectedCps)
        scan.cancel()
    }

    @Test fun continueRelocatesTheSavedTailFromTheCachedFrameWithoutRecapturing() {
        val port = PartialBoxPort()
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        port.signature = signature(0x66666666)
        port.cachedRows = listOf(BoxGridCpReader.BoxRow(listOf(500, null, 300), 158))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
        assertEquals(1, port.cachedReads)
        assertEquals(1, port.recaptures)
        assertEquals(0, port.manualReads)
        assertEquals(1, port.scrolls)
        assertEquals(listOf(500, null, 300), port.checkpoint?.collectedCps)
        scan.cancel()
    }

    @Test fun continueWithAnUnknownPositionShowsTheTailCpAndNextAction() {
        val port = PartialBoxPort()
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        port.signature = signature(0x66666666)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
        assertEquals(1, port.cachedReads)
        assertEquals(0, port.scrolls)
        assertTrue(port.review!!.message!!.contains("CP300"))
        assertTrue(port.review!!.message!!.contains("この画面を再読み取り"))
        scan.cancel()
    }

    @Test fun resettingTheCpPlanStopsWithoutSavingAnOldPlanOrStartingIvRead() {
        val port = PartialBoxPort()
        var completed: Boolean? = null
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, ok -> completed = ok }
        scan.start()
        advance(50)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Reset)
        advance(5_000)
        assertEquals(1, port.resets)
        assertNull(port.checkpoint)
        assertEquals(0, port.scrolls)
        assertEquals(0, port.taps)
        assertEquals(false, completed)
    }

    @Test fun resumeRejectsAnObservedDifferentCpAndPreservesTheLastSavedLabel() {
        val main = Handler(Looper.getMainLooper())
        var visibleCp = 401
        val captures = mutableListOf<Int?>()
        val statuses = mutableListOf<ShadowRecognizer.BoxEvidence?>()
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
            override fun captureBoxDetail(
                frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                boxStatus: ShadowRecognizer.BoxEvidence?, result: (OverlayIvProcessor.Outcome) -> Unit,
            ) {
                statuses += boxStatus
                capture(recordId, cpOverride, result)
            }
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected swipe")
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun hint(message: String) {}
        }
        val badge = BoxSlotStatus.Observation(500, emptySet(), BoxSlotStatus.PURIFIED)
        val resume = BoxReverseAutoScan.ResumeState(listOf(500, 400), 0, 1, lastSavedLabel = "1体目・CP400",
            slotStatuses = mapOf(0 to badge))
        var completed: Boolean? = null
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start(resume)
        advance(1_000)
        assertEquals(false, completed)
        assertTrue(captures.isEmpty())
        assertEquals("1体目・CP400", checkpoint?.lastSavedLabel)
        assertEquals(badge, checkpoint?.slotStatuses?.get(0))

        visibleCp = 500
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start(checkpoint)
        advance(2_000)
        assertEquals(listOf(500), captures)
        assertEquals(listOf(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT), statuses)
        assertEquals(true, completed)
    }

    @Test fun resumeWithSavedBadgeUsesExistingCachedBoxPlacementBeforeOpeningDetail() {
        val cps = listOf(500, 400, 300, 290, 280, 270)
        val capturedStatuses = mutableListOf<ShadowRecognizer.BoxEvidence?>()
        val port = object : PartialBoxPort() {
            override fun frame() = super.frame().copy(appraisal = taps > 0)
            override fun swipeRight(result: (Boolean) -> Unit) = result(false)
            override fun captureBoxDetail(
                frame: ReaderAutoScan.Frame,
                recordId: String,
                cpOverride: Int?,
                boxStatus: ShadowRecognizer.BoxEvidence?,
                result: (OverlayIvProcessor.Outcome) -> Unit,
            ) {
                assertEquals(270, cpOverride)
                capturedStatuses += boxStatus
                result(OverlayIvProcessor.Outcome("ok", true))
            }
        }.apply {
            cachedRows = cps.chunked(3).mapIndexed { row, values ->
                BoxGridCpReader.BoxRow(values, 100 + row * 120)
            }
        }
        val badge = BoxSlotStatus.Observation(270, emptySet(), BoxSlotStatus.PURIFIED)
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start(BoxReverseAutoScan.ResumeState(cps, 5, 5, collectionComplete = true,
            readSlots = (0..4).toSet(), slotStatuses = mapOf(5 to badge)))
        advance(100)
        assertEquals(1, port.cachedReads)
        assertEquals(1, port.taps)
        assertEquals(0, port.manualReads)
        assertEquals(0, port.recaptures)
        assertEquals(badge, port.checkpoint?.slotStatuses?.get(5))
        advance(2_000)
        assertEquals(listOf(ShadowRecognizer.BoxEvidence.PURIFIED), capturedStatuses)
    }

    @Test fun cachedBoxFromBeforeResumeCannotPromoteSavedBadgeOnAnOpenDetail() {
        val cps = listOf(500, 400, 300, 290, 280, 270)
        val captured = mutableListOf<ShadowRecognizer.BoxEvidence?>()
        val badge = BoxSlotStatus.Observation(270, emptySet(), BoxSlotStatus.PURIFIED)
        val port = object : PartialBoxPort() {
            var appraisal = false
            override fun frame() = super.frame().copy(appraisal = appraisal)
            override fun readCachedBoxPage(result: (BoxReverseAutoScan.BoxPageResult?) -> Unit) =
                super.readCachedBoxPage { page -> result(page?.copy(frame = frame().copy(at = frame().at - 1_000))) }
            override fun readOpenIndividualCp(result: (Int?) -> Unit) {
                appraisal = true
                result(270)
            }
            override fun swipeRight(result: (Boolean) -> Unit) = result(false)
            override fun captureBoxDetail(
                frame: ReaderAutoScan.Frame, recordId: String, cpOverride: Int?,
                boxStatus: ShadowRecognizer.BoxEvidence?, result: (OverlayIvProcessor.Outcome) -> Unit,
            ) {
                captured += boxStatus
                result(OverlayIvProcessor.Outcome("ok", true))
            }
        }.apply {
            cachedRows = cps.chunked(3).mapIndexed { row, values ->
                BoxGridCpReader.BoxRow(values, 100 + row * 120)
            }
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start(BoxReverseAutoScan.ResumeState(cps, 5, 5, collectionComplete = true,
            readSlots = (0..4).toSet(), slotStatuses = mapOf(5 to badge)))
        advance(2_000)
        assertEquals(1, port.cachedReads)
        assertEquals(0, port.taps)
        assertEquals(listOf(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT), captured)
        assertEquals(badge, port.checkpoint?.slotStatuses?.get(5))
    }

    @Test fun topAreaChangesWhileBoxViewportStableStillConfirmsBottomAndStartsIv() {
        val main = Handler(Looper.getMainLooper())
        var frameSeed = 0
        var appraisal = false
        val stableViewport = signature(0x12345678)
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 120))
        val captures = mutableListOf<Int?>()
        var completed: Boolean? = null
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame(): ReaderAutoScan.Frame {
                val topSig = if (appraisal) signature(0x44444444 + captures.size * 0x11111111)
                    else signature(0x10000000 + (++frameSeed) * 0x01010101)
                return ReaderAutoScan.Frame(
                    signature = topSig,
                    at = SystemClock.elapsedRealtime(),
                    appraisal = appraisal,
                    boxViewport = if (appraisal) null else stableViewport,
                )
            }
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        rows = rows,
                        lastTapPoint = 700f to 280f,
                        cardTapPoint = { _, col -> (100f + col * 300f) to 280f },
                        frame = frame(),
                    )
                )
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                captures += cpOverride
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun hint(message: String) {}
        }
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start()
        advance(12_000)
        assertEquals(true, completed)
        assertEquals(listOf(300, 400, 500), captures)
    }

    @Test fun restartArchivesBeforeClearingAndKeepsPlanOnFalseOrException() {
        for (archiveResult in listOf(true, false, null)) {
            val main = Handler(Looper.getMainLooper())
            val sig = signature(0x11111111)
            val badge = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW))
            val initial = BoxReverseAutoScan.ResumeState(listOf(500, null, 500, 300, 200, 100), 5, 1,
                collectingCps = true, collectionComplete = false, readSlots = setOf(2),
                slotStatuses = mapOf(0 to badge))
            var checkpoint: BoxReverseAutoScan.ResumeState? = initial
            var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
            var review: BoxReverseAutoScan.BoxCpReview? = null
            val archived = mutableListOf<BoxReverseAutoScan.ResumeState>()
            var clears = 0
            var reads = 0
            var saves = 0
            val port = object : BoxReverseAutoScan.Port {
                override fun foreground() = true
                override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
                override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                    reads++
                    result(BoxReverseAutoScan.BoxPageResult(listOf(BoxGridCpReader.BoxRow(listOf(900, 800, 700), 100)), null))
                }
                override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
                override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = error("unexpected")
                override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
                override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
                override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
                override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { saves++; checkpoint = state }
                override fun archiveCheckpoint(state: BoxReverseAutoScan.ResumeState): Boolean {
                    archived += state
                    return archiveResult ?: error("synthetic archive failure")
                }
                override fun clearCheckpoint() { clears++; checkpoint = null }
                override fun reviewBoxCps(value: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                    review = value
                    decision = result
                }
                override fun hint(message: String) {}
            }
            val scan = BoxReverseAutoScan(main, port) { _, _ -> }
            scan.start(initial)
            advance(50)
            val before = checkpoint
            val savesBefore = saves
            decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.RestartFromBeginning)
            advance(50)
            assertEquals(initial.collectedCps, archived.single().collectedCps)
            assertEquals(initial.readSlots, archived.single().readSlots)
            assertEquals(initial.slotStatuses, archived.single().slotStatuses)
            if (archiveResult == true) {
                assertEquals(1, clears)
                assertEquals(1, reads)
                assertEquals(listOf(900, 800, 700), checkpoint?.collectedCps)
                assertTrue(checkpoint!!.slotStatuses.isEmpty())
            } else {
                assertEquals(0, clears)
                assertEquals(0, reads)
                assertEquals(savesBefore, saves)
                assertEquals(before, checkpoint)
                assertEquals(initial.collectedCps, review?.collectedCps)
                assertTrue(review!!.message!!.contains("退避できません"))
            }
            scan.cancel()
        }
    }

    @Test fun mismatchedCandidateArchiveFailureNeverWritesNewPlan() {
        for (archiveResult in listOf(false, null)) {
            val main = Handler(Looper.getMainLooper())
            val sig = signature(0x11111111)
            val badge = BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.PURIFIED))
            val old = BoxReverseAutoScan.ResumeState(listOf(500, 400, 300), 1, 1,
                collectingCps = true, readSlots = setOf(2), slotStatuses = mapOf(0 to badge))
            var writes = 0
            var clears = 0
            var attempts = 0
            var message = ""
            val port = object : BoxReverseAutoScan.Port {
                override fun foreground() = true
                override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
                override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) =
                    result(BoxReverseAutoScan.BoxPageResult(listOf(BoxGridCpReader.BoxRow(listOf(900, 800, 700), 100)), null))
                override fun scrollBoxDown(result: (Boolean) -> Unit) = error("unexpected")
                override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = error("unexpected")
                override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
                override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
                override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
                override fun archiveCheckpoint(state: BoxReverseAutoScan.ResumeState): Boolean {
                    attempts++
                    assertEquals(old, state)
                    return archiveResult ?: error("synthetic archive failure")
                }
                override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { writes++ }
                override fun clearCheckpoint() { clears++ }
                override fun hint(message: String) {}
            }
            BoxReverseAutoScan(main, port) { text, _ -> message = text }.start(candidatePlan = old)
            advance(4_000)
            assertEquals(1, attempts)
            assertEquals(0, writes)
            assertEquals(0, clears)
            assertTrue(message.contains("退避できません"))
        }
    }

    @Test fun candidatePlanArchivesMismatchedOldBoxAndMergesMatchingCurrentBox() {
        val main = Handler(Looper.getMainLooper())
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 120))
        val archived = mutableListOf<BoxReverseAutoScan.ResumeState>()
        val captures = mutableListOf<Int?>()
        var sig = signature(0x11111111)
        var appraisal = false
        var completed: Boolean? = null
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        rows = rows,
                        lastTapPoint = 700f to 280f,
                        cardTapPoint = { _, col -> (100f + col * 300f) to 280f },
                    )
                )
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x22222222)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                captures += cpOverride
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x33333333 + captures.size * 0x11111111)
                result(true)
            }
            override fun archiveCheckpoint(state: BoxReverseAutoScan.ResumeState): Boolean {
                archived += state
                return true
            }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) =
                error("Unexpected review stop: ${review.title}")
            override fun hint(message: String) {}
        }

        val oldPlan = BoxReverseAutoScan.ResumeState(listOf(1900, 1800, 1700), 2, 0, collectingCps = true)
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start(resumeState = null, candidatePlan = oldPlan)
        advance(12_000)
        assertEquals(1, archived.size)
        assertEquals(listOf(1900, 1800, 1700), archived.single().collectedCps)
        assertEquals(listOf(300, 400, 500), captures)
        assertEquals(true, completed)

        captures.clear()
        archived.clear()
        appraisal = false
        completed = null
        sig = signature(0x11111111)
        val matchingPlan = BoxReverseAutoScan.ResumeState(
            collectedCps = listOf(500, 400, 300),
            cpIndex = 1,
            saved = 1,
            collectingCps = true,
            collectionComplete = true,
            readSlots = setOf(2),
        )
        BoxReverseAutoScan(main, port) { _, ok -> completed = ok }.start(resumeState = null, candidatePlan = matchingPlan)
        advance(12_000)
        assertTrue(archived.isEmpty())
        assertEquals(listOf(400, 500), captures)
        assertEquals(true, completed)
    }

    @Test fun missingZeroIncompleteAutoContinuesAndUnplacedZeroUsesPositionTitle() {
        val port = PartialBoxPort()
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        // Resuming an incomplete plan with 0 missing and no cached frame opens position guide with non-zero-missing heading.
        val incompleteClean = BoxReverseAutoScan.ResumeState(
            collectedCps = listOf(500, 400, 300),
            cpIndex = 2,
            saved = 0,
            collectingCps = true,
            collectionComplete = false,
        )
        scan.start(incompleteClean)
        assertEquals("ボックスCP収集の再開（未認識 0件）", port.review!!.title)
        port.manualRows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 160))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        // Automatically continues collection and transitions to IV after reaching bottom.
        assertEquals(1, port.scrolls)
        advance(5_000)
        assertEquals(1, port.taps)
        scan.cancel()

        // Unplaced page with 0 missing on screen asks for position confirmation instead of "未認識 0件".
        val unplacedPort = PartialBoxPort().apply {
            manualRows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 160))
        }
        val unplacedCheckpoint = BoxReverseAutoScan.ResumeState(
            collectedCps = listOf(500, 400, 300),
            cpIndex = 2,
            saved = 0,
            collectingCps = true,
            collectionComplete = false,
            pendingPage = true,
        )
        val unplacedScan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), unplacedPort) { _, _ -> }
        unplacedScan.start(unplacedCheckpoint)
        assertEquals("ボックスの位置確認（未認識 0件）", unplacedPort.review!!.title)
        unplacedScan.cancel()
    }

    private fun confirmedTail(count: Int): BoxGridCpReader.BoxRow = BoxGridCpReader.BoxRow(
        List(3) { if (it < count) 500 - it * 100 else null }, 150, count,
        List(3) { if (it < count) BoxGridCpReader.Occupancy.OCCUPIED else BoxGridCpReader.Occupancy.EMPTY },
    )

    @Test fun partialAndFullBottomRowsStartIvWithoutRequiringTotalCount() {
        for (count in 1..3) {
            val port = PartialBoxPort().apply { rows = listOf(confirmedTail(count)) }
            val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
            scan.start()
            advance(5_000)
            assertEquals(count, port.checkpoint?.collectedCps?.size)
            assertEquals(0, port.recaptures)
            assertEquals(0, port.localAttempts)
            assertEquals(if (count < 3) 1 else 2, port.scrolls)
            assertEquals(1, port.taps)
            assertEquals(null, port.review)
            scan.cancel()
        }
    }

    @Test fun actualUnreadRightCardRemainsPendingEvenIfTotalMatchesRecognizedCps() {
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val row = confirmedTail(2).copy(occupiedCount = 3, occupancy = List(3) { occupied })
        val port = PartialBoxPort().apply {
            rows = listOf(row)
            recaptured = rows
            expectedGap = BoxGridCpReader.Slot(0, 2)
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start(expectedTotalCount = 2)
        advance(4_000)
        assertEquals(listOf(500, 400, null), port.checkpoint?.collectedCps)
        assertEquals(listOf(2), port.review?.missing?.map { it.index })
        assertEquals(1, port.recaptures)
        assertEquals(0, port.taps)
        scan.cancel()
    }

    @Test fun repairsLegacyFourteenCardPlanFromCurrentAlignedCachedPage() {
        val top = (101..112).toList()
        val old = BoxReverseAutoScan.ResumeState(top + listOf(500, 400, null), 14, 1,
            lastSavedLabel = "保存済み", collectingCps = true, collectionComplete = true, readSlots = setOf(12))
        val current = listOf(BoxGridCpReader.BoxRow(top.takeLast(3), 70), confirmedTail(2))
        val port = PartialBoxPort().apply { cachedRows = current }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start(old)
        advance(50)
        assertEquals(top + listOf(500, 400), port.checkpoint?.collectedCps)
        assertEquals(13, port.checkpoint?.cpIndex)
        assertEquals(setOf(12), port.checkpoint?.readSlots)
        assertEquals(1, port.checkpoint?.saved)
        assertEquals("保存済み", port.checkpoint?.lastSavedLabel)
        assertEquals(1, port.cachedReads)
        assertEquals(0, port.recaptures)
        assertEquals(0, port.localAttempts)
        assertEquals(0, port.scrolls)
        assertEquals(1, port.taps)
        assertEquals(null, port.review)
        scan.cancel()
    }

    @Test fun partialLastRowSkipsConfirmationScrollAndDuplicateBottomOcrWithMeasuredSpeedup() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x11111111)
        val rows = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, null), 100, occupiedCount = 2))
        var scrolls = 0
        var pageReads = 0
        var tapAtMs: Long? = null
        val startMs = SystemClock.elapsedRealtime()
        lateinit var scan: BoxReverseAutoScan
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReads++
                result(BoxReverseAutoScan.BoxPageResult(rows, 450f to 200f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapAtMs = SystemClock.elapsedRealtime()
                scan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun hint(message: String) {}
        }
        scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start()
        advance(2_000)
        assertEquals(1, scrolls)
        assertEquals(1, pageReads)
        val elapsedMs = checkNotNull(tapAtMs) - startMs
        assertTrue("Expected fast bottom completion (< 1500ms) but took ${elapsedMs}ms", elapsedMs < 1_500L)
    }

    @Test fun matchingExpectedTotalCountSkipsExtraScrollOnFullRowWhileMismatchKeepsConfirmation() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x11111111)
        val fullRow = listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100, occupiedCount = 3))

        var scrollsMatching = 0
        var pageReadsMatching = 0
        var tappedMatching = false
        lateinit var matchingScan: BoxReverseAutoScan
        val matchingPort = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReadsMatching++
                result(BoxReverseAutoScan.BoxPageResult(fullRow, 750f to 200f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrollsMatching++
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tappedMatching = true
                matchingScan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun hint(message: String) {}
        }
        matchingScan = BoxReverseAutoScan(main, matchingPort) { _, _ -> }
        matchingScan.start(expectedTotalCount = 3)
        advance(2_000)
        assertTrue(tappedMatching)
        assertEquals(1, scrollsMatching)
        assertEquals(1, pageReadsMatching)

        // When collected count does not reach expected total (e.g. mid-box scroll stalled), safety confirmation scroll runs.
        var scrollsMismatch = 0
        var pageReadsMismatch = 0
        lateinit var mismatchScan: BoxReverseAutoScan
        val mismatchPort = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageReadsMismatch++
                result(BoxReverseAutoScan.BoxPageResult(fullRow, 750f to 200f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrollsMismatch++
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                mismatchScan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun hint(message: String) {}
        }
        mismatchScan = BoxReverseAutoScan(main, mismatchPort) { _, _ -> }
        mismatchScan.start(expectedTotalCount = 6)
        advance(5_000)
        assertEquals(2, scrollsMismatch)
        assertEquals(2, pageReadsMismatch)
    }

    @Test fun manualRecollectDefersSameButtonRowAsAutomaticCollection() {
        runManualButtonRowRegression(resume = false)
    }

    @Test fun resumedManualRecollectDefersButtonRowAndKeepsSavedSlotsAndBadges() {
        runManualButtonRowRegression(resume = true)
    }

    private fun runManualButtonRowRegression(resume: Boolean) {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x11111111)
        val unknown = BoxGridCpReader.Occupancy.UNKNOWN
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val rows = listOf(
            BoxGridCpReader.BoxRow(listOf(900, 890, 900), 260),
            BoxGridCpReader.BoxRow(listOf(870, null, 850), 626, occupiedCount = 3),
            BoxGridCpReader.BoxRow(listOf(840, 830, 820), 992),
            BoxGridCpReader.BoxRow(listOf(810, 800, 790), 1358),
            BoxGridCpReader.BoxRow(listOf(780, 770, 760), 1724),
            BoxGridCpReader.BoxRow(listOf(null, null, null), 2088, 3, listOf(unknown, unknown, occupied)),
        )
        val original = rows.take(5).flatMap { it.cps }
        val shadow = BoxSlotStatus.Observation(900, setOf(BoxSlotStatus.SHADOW))
        val purified = BoxSlotStatus.Observation(900, setOf(BoxSlotStatus.PURIFIED))
        val statuses = mapOf(BoxGridCpReader.Slot(0, 0) to shadow, BoxGridCpReader.Slot(0, 2) to purified)
        val savedSlots = if (resume) setOf(12) else emptySet()
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        var review: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var manualReads = 0
        var manualRecoveries = 0
        var autoReads = 0
        var scrolls = 0
        val logs = mutableListOf<BoxReverseAutoScan.BoxAttemptLog>()
        lateinit var scan: BoxReverseAutoScan

        fun page(value: List<BoxGridCpReader.BoxRow>) = BoxReverseAutoScan.BoxPageResult(
            value, 750f to 2088f,
            cardTapPoint = { r, c -> (100f + c * 300f) to value[r].centerY.toFloat() },
            bottomButtonZoneY = 1812, statuses = statuses,
        )
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                autoReads++
                result(page(rows))
            }
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                manualReads++
                result(page(rows).copy(recover = { slots, done ->
                    manualRecoveries++
                    assertEquals(setOf(BoxGridCpReader.Slot(1, 1)), slots)
                    // The real recovery callback returns the original full page, including the deferred row.
                    val recovered = if (manualRecoveries == 1) rows else
                        rows.toMutableList().apply { this[1] = this[1].fill(1, 860) }
                    done(page(recovered))
                }))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                scan.cancel()
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = error("not at confirmed bottom")
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun reviewBoxCps(value: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                review = value
                decision = result
            }
            override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) { logs += attempt }
            override fun hint(message: String) {}
        }
        scan = BoxReverseAutoScan(main, port) { _, _ -> }
        if (resume) {
            scan.start(BoxReverseAutoScan.ResumeState(original, 14, savedSlots.size,
                collectingCps = true, collectionComplete = false, readSlots = savedSlots,
                slotStatuses = mapOf(0 to shadow, 2 to purified)))
        } else scan.start()
        advance(4_000)
        assertEquals(original, checkpoint?.collectedCps)
        assertEquals(listOf(4), review?.missing?.map { it.index })
        assertEquals(0, scrolls)
        val readsBeforeManual = autoReads

        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(100)
        assertEquals(original, checkpoint?.collectedCps)
        assertEquals(14, checkpoint?.cpIndex)
        assertEquals(listOf(4), review?.missing?.map { it.index })
        assertEquals(savedSlots, checkpoint?.readSlots)
        assertEquals(mapOf(0 to shadow, 2 to purified), checkpoint?.slotStatuses)
        // These pages intentionally have no reference JPEG.
        assertNull(review?.referenceForIndex?.invoke(0))
        assertEquals("🔥", review?.badgeLabel(0))
        assertEquals("✦", review?.badgeLabel(2))
        assertNull(review?.badgeLabel(4))
        val first = logs.last { it.kind == "BOX_RECOLLECT" }
        assertEquals("NO_PROGRESS", first.reason)
        assertTrue(first.trace.contains("trim_bottom_button_row"))
        assertTrue(first.trace.contains("missing=1->1"))

        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(100)
        assertEquals(original.toMutableList().apply { this[4] = 860 }, checkpoint?.collectedCps)
        assertEquals(savedSlots, checkpoint?.readSlots)
        assertEquals(mapOf(0 to shadow, 2 to purified), checkpoint?.slotStatuses)
        assertEquals(2, manualReads)
        assertEquals(2, manualRecoveries)
        assertEquals(readsBeforeManual, autoReads)
        assertEquals(1, scrolls)
        val second = logs.last { it.kind == "BOX_RECOLLECT" }
        assertEquals("OK", second.reason)
        assertTrue(second.trace.contains("missing=1->0"))
    }

    @Test fun manualRecollectKeepsConfirmedBottomPartialRowInsideButtonZone() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x33333333)
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val empty = BoxGridCpReader.Occupancy.EMPTY
        val rows = listOf(
            BoxGridCpReader.BoxRow(listOf(900, null, 880), 100, 3),
            BoxGridCpReader.BoxRow(listOf(870, 860, 850), 1100),
            BoxGridCpReader.BoxRow(listOf(840, 830, null), 2088, 2, listOf(occupied, occupied, empty)),
        )
        val original = rows.take(2).flatMap { it.cps } + listOf(840, 830)
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        var tapped: Pair<Float, Float>? = null
        lateinit var scan: BoxReverseAutoScan
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) = error("unexpected")
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                val filled = rows.toMutableList().apply { this[0] = this[0].fill(1, 890) }
                result(BoxReverseAutoScan.BoxPageResult(filled, 400f to 2088f,
                    cardTapPoint = { r, c -> (100f + c * 300f) to filled[r].centerY.toFloat() },
                    bottomButtonZoneY = 1812))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = error("unexpected")
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = x to y
                scan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                decision = result
            }
            override fun hint(message: String) {}
        }
        scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start(BoxReverseAutoScan.ResumeState(original, 7, 0, collectingCps = true, collectionComplete = true))
        advance(100)
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(100)
        assertEquals(original.toMutableList().apply { this[1] = 890 }, checkpoint?.collectedCps)
        assertEquals(400f to 2088f, tapped)
    }

    @Test fun manualRecollectRunsPartialRecoveryResolvesMissingAndCorrelatesLogs() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x11111111)
        val initialRows = listOf(
            BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100),
            BoxGridCpReader.BoxRow(listOf(492, null, null), 300, occupiedCount = 3),
        )
        var manualRecoverCalls = 0
        var partialSuccess = false
        var lastReview: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        val attemptLogs = mutableListOf<BoxReverseAutoScan.BoxAttemptLog>()
        var tapped = false
        val refSnapshot = BoxReverseAutoScan.BoxReferenceSnapshot(
            imagePath = "/tmp/synthetic-unused.jpg",
            capturedAtMs = 1234L,
            slotTargetRects = mapOf((1 to 2) to floatArrayOf(0.66f, 0.4f, 1f, 0.9f)),
            slotLabelRects = mapOf((1 to 2) to floatArrayOf(0.66f, 0.4f, 1f, 0.5f)),
        )
        lateinit var scan: BoxReverseAutoScan
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        rows = initialRows,
                        lastTapPoint = 750f to 360f,
                        cardTapPoint = { _, col -> (100f + 300f * col) to 360f },
                        diagnostics = listOf("source=projection columnsAssigned:Kept(L/M/R)=2:2/1:1/1:1"),
                        referenceSnapshot = refSnapshot,
                    )
                )
            }
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                // Full-screen manual OCR still leaves row 1 col 1 & 2 null, but provides partial recover!
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        rows = initialRows,
                        lastTapPoint = 750f to 360f,
                        cardTapPoint = { _, col -> (100f + 300f * col) to 360f },
                        diagnostics = listOf("source=projection manual=true"),
                        recover = { slots, done ->
                            manualRecoverCalls++
                            assertEquals(setOf(BoxGridCpReader.Slot(1, 1), BoxGridCpReader.Slot(1, 2)), slots)
                            val updated = listOf(
                                initialRows[0],
                                if (partialSuccess) BoxGridCpReader.BoxRow(listOf(492, 480, 470), 300, occupiedCount = 3)
                                else BoxGridCpReader.BoxRow(listOf(492, 480, null), 300, occupiedCount = 3),
                            )
                            done(
                                BoxReverseAutoScan.BoxPageResult(
                                    rows = updated,
                                    lastTapPoint = 750f to 360f,
                                    cardTapPoint = { _, col -> (100f + 300f * col) to 360f },
                                    diagnostics = listOf("row=1 col=2 partial=true", "row=1 col=3 partial=$partialSuccess"),
                                )
                            )
                        },
                    )
                )
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = true
                scan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                lastReview = review
                decision = result
            }
            override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) {
                attemptLogs += attempt
            }
            override fun hint(message: String) {}
        }

        scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start(
            BoxReverseAutoScan.ResumeState(
                collectedCps = listOf(547, 530, 496, 492, null, null),
                cpIndex = 5,
                saved = 0,
                collectingCps = true,
                collectionComplete = true,
            )
        )
        advance(100)
        assertNotNull(lastReview)
        assertEquals(listOf(4, 5), lastReview!!.missing.map { it.index })
        assertEquals(5, lastReview!!.focusIndex)
        assertEquals(listOf(547, 530, 496, 492, null, null), lastReview!!.collectedCps)

        // First manual recollect resolves col 1 (480) only -> excludes slot 4, leaves slot 5!
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(100)
        assertEquals(1, manualRecoverCalls)
        assertEquals(listOf(547, 530, 496, 492, 480, null), checkpoint?.collectedCps)
        assertEquals(listOf(5), lastReview!!.missing.map { it.index })
        assertTrue(lastReview!!.message!!.contains("1件のCPを補完"))

        // Second manual recollect resolves col 2 (470) -> completes review and taps last card!
        partialSuccess = true
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(100)
        assertEquals(2, manualRecoverCalls)
        assertEquals(listOf(547, 530, 496, 492, 480, 470), checkpoint?.collectedCps)
        assertTrue(tapped)
        assertTrue(attemptLogs.any { it.kind == "BOX_RECOLLECT" && it.reason == "PARTIAL_OK" })
        assertTrue(attemptLogs.any { it.kind == "BOX_RECOLLECT" && it.reason == "OK" })
        val stopEvent = attemptLogs.last { it.kind == "BOX_STOP" }
        assertTrue(stopEvent.userStop)
        assertEquals(attemptLogs.first().sessionId, stopEvent.sessionId)
    }

    @Test fun recollectReportsNewVisibleGapsEvenWhenPreviousPlanHadNoneOrWasRepaired() {
        for (oldMiddle in listOf(400, null)) {
            val logs = mutableListOf<BoxReverseAutoScan.BoxAttemptLog>()
            val port = object : PartialBoxPort() {
                override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) { logs += attempt }
            }
            port.manualRows = listOf(
                BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100),
                BoxGridCpReader.BoxRow(listOf(null, null, null), 300, occupiedCount = 3),
                BoxGridCpReader.BoxRow(listOf(200, 150, 100), 500),
            )
            val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
            scan.start(BoxReverseAutoScan.ResumeState(
                listOf(500, oldMiddle, 300), 2, 0, collectingCps = true,
                collectionComplete = false, pendingPage = true,
            ))
            port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
            advance(100)
            val attempt = logs.last { it.kind == "BOX_RECOLLECT" }
            assertEquals(if (oldMiddle == null) "PARTIAL_OK" else "NO_PROGRESS", attempt.reason)
            assertEquals(oldMiddle != null, attempt.failed)
            assertTrue(attempt.trace.contains("onScreen=true"))
            assertTrue(attempt.trace.contains(if (oldMiddle == null) "filled=1" else "filled=0"))
            assertEquals(listOf(3, 4, 5), port.review!!.missing.map { it.index })
            assertFalse(port.review!!.message!!.contains("含まれていません"))
            assertEquals(listOf(500, 400, 300, null, null, null, 200, 150, 100), port.checkpoint!!.collectedCps)
            assertEquals(1, port.manualReads)
            assertEquals(0, port.recaptures + port.taps + port.scrolls)
            scan.cancel()
        }
    }

    @Test fun manualRecollectReportsFailureReasonsAndPreservesKnownCps() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x22222222)
        var manualRows = emptyList<BoxGridCpReader.BoxRow>()
        var lastReview: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        val attemptLogs = mutableListOf<BoxReverseAutoScan.BoxAttemptLog>()
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {}
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(manualRows, null))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {}
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                lastReview = review
                decision = result
            }
            override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) { attemptLogs += attempt }
            override fun hint(message: String) {}
        }

        val initial = listOf(100, 200, 300, 100, 200, 300, 547, 530, 496, 492, null, null)
        val scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start(BoxReverseAutoScan.ResumeState(initial, 11, 0, collectingCps = true, collectionComplete = true))
        advance(50)

        // 1. Ambiguous duplicate rows -> placement rejected without modifying checkpoint CPs.
        manualRows = listOf(BoxGridCpReader.BoxRow(listOf(100, 200, 300), 100))
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(50)
        assertEquals(initial, checkpoint?.collectedCps)
        assertTrue(lastReview!!.message!!.contains("複数"))
        assertEquals("PLACEMENT_FAILED", attemptLogs.last().reason)

        // 2. Located screen that does not include the missing slot -> TARGET_NOT_VISIBLE.
        manualRows = listOf(
            BoxGridCpReader.BoxRow(listOf(100, 200, 300), 100),
            BoxGridCpReader.BoxRow(listOf(547, 530, 496), 300),
        )
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(50)
        assertEquals(initial, checkpoint?.collectedCps)
        assertTrue(lastReview!!.message!!.contains("含まれていません"))
        assertTrue(lastReview!!.message!!.contains("保存計画の4行目"))
        assertTrue(lastReview!!.message!!.contains("CP547"))
        assertEquals("TARGET_NOT_VISIBLE", attemptLogs.last().reason)

        // 3. Target is on screen but still unreadable -> NO_PROGRESS.
        manualRows = listOf(
            BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100),
            BoxGridCpReader.BoxRow(listOf(492, null, null), 300, occupiedCount = 3),
        )
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(50)
        assertEquals(initial, checkpoint?.collectedCps)
        assertTrue(lastReview!!.message!!.contains("読み取れませんでした"))
        assertEquals("NO_PROGRESS", attemptLogs.last().reason)

        scan.cancel()
    }

    @Test fun completedBoxRecollectUsesAnchoredTailButNeverHidesRealOrAmbiguousRow() {
        val cps = listOf(600, 590, 580, 570, 560, 550, 540, 530, 520)
        val perRow = listOf(
            BoxGridCpReader.BoxRow(cps.subList(3, 6), 1000),
            BoxGridCpReader.BoxRow(cps.subList(6, 9), 1440),
        )
        // In production an inferred neighbor exists only if image evidence marked at
        // least one slot as occupied. This shape is possible for cards AND the control band.
        val inferredOccupancy = listOf(BoxGridCpReader.Occupancy.UNKNOWN,
            BoxGridCpReader.Occupancy.UNKNOWN, BoxGridCpReader.Occupancy.OCCUPIED)
        val control = BoxGridCpReader.BoxRow(listOf(null, null, null), 1880, 3,
            occupancy = inferredOccupancy, inferredEdge = true)
        val variants = listOf(
            Triple(control, 9, true),
            Triple(control, null, true),
            Triple(control, 12, false),
            Triple(control.copy(inferredEdge = false), 9, false),
            Triple(control.copy(cps = listOf(510, null, null)), 9, false),
        )
        for ((row, expected, opensLast) in variants) {
            val main = Handler(Looper.getMainLooper())
            var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
            var checkpoint: BoxReverseAutoScan.ResumeState? = null
            val taps = mutableListOf<Pair<Float, Float>>()
            val port = object : BoxReverseAutoScan.Port {
                override fun foreground() = true
                override fun frame() = ReaderAutoScan.Frame(signature(0x38383838), SystemClock.elapsedRealtime(), false)
                override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {}
                override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                    result(BoxReverseAutoScan.BoxPageResult(perRow + row, 900f to 2050f,
                        cardTapPoint = { r, c -> (100f + c * 100f) to (1000f + r * 440f) },
                        frame = frame(), bottomButtonZoneY = 1812))
                }
                override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
                override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                    taps.add(x to y); result(true)
                }
                override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
                override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {}
                override fun swipeRight(result: (Boolean) -> Unit) = result(true)
                override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
                override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                    decision = result
                }
                override fun hint(message: String) {}
            }
            val scan = BoxReverseAutoScan(main, port) { _, _ -> }
            scan.start(BoxReverseAutoScan.ResumeState(cps, 8, 0, collectingCps = true,
                collectionComplete = true, pendingPage = true), expectedTotalCount = expected)
            decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
            advance(100)
            assertEquals("row=$row expected=$expected", if (opensLast) listOf(300f to 1440f) else emptyList(), taps)
            assertEquals(cps, checkpoint?.collectedCps)
            assertEquals(8, checkpoint?.cpIndex)
            scan.cancel()
        }
    }

    @Test fun manualRecollectTrimsConfirmedEmptyTailSlotsAndStartsIv() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x33333333)
        var tapped = false
        var lastReview: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val empty = BoxGridCpReader.Occupancy.EMPTY
        val unknown = BoxGridCpReader.Occupancy.UNKNOWN
        var readCount = 0
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                readCount++
                val rows = listOf(
                    BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100, 3),
                    BoxGridCpReader.BoxRow(listOf(null, null, null), 300, 3, listOf(unknown, unknown, occupied)),
                )
                result(BoxReverseAutoScan.BoxPageResult(rows, 220f to 340f))
            }
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                val rows = listOf(
                    BoxGridCpReader.BoxRow(listOf(547, 530, 496), 100, 3),
                    BoxGridCpReader.BoxRow(listOf(492, null, null), 300, 1, listOf(occupied, empty, empty)),
                )
                result(BoxReverseAutoScan.BoxPageResult(rows, 220f to 340f, cardTapPoint = { r, c -> (100f + c * 150f) to (100f + r * 200f) }))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = true
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {}
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                lastReview = review
                decision = result
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start()
        advance(4_000)
        assertTrue(readCount >= 1)
        assertEquals(listOf(3, 4, 5), lastReview!!.missing.map { it.index })

        // Manual recollect on the scrolled/settled page trims the 2 empty tail slots, continues bottom proof, and starts IV!
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(4_000)
        assertEquals(listOf(547, 530, 496, 492), checkpoint?.collectedCps)
        assertTrue(tapped)
        scan.cancel()
    }

    @Test fun toggleExcludeTrimsTrailingSlotAndSkipsMiddleSlotAcrossCheckpoint() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x44444444)
        var lastReview: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        val capturedCps = mutableListOf<Int?>()
        var finished = false
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {}
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                capturedCps += cpOverride
                result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
            }
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                lastReview = review
                decision = result
            }
            override fun hint(message: String) {}
        }

        // Start with missing slot in the middle (index 1) and trailing slot (index 3).
        val scan = BoxReverseAutoScan(main, port) { _, ok -> if (ok) finished = true }
        scan.start(
            BoxReverseAutoScan.ResumeState(
                collectedCps = listOf(500, null, 300, null),
                cpIndex = 3,
                saved = 0,
                collectingCps = true,
                collectionComplete = true,
            )
        )
        advance(50)
        assertEquals(listOf(1, 3), lastReview!!.missing.map { it.index })

        // 1. Mark middle slot (index 1) as × -> keeps list length 4 and adds index 1 to excludedSlots.
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(1, exclude = true))
        advance(50)
        assertEquals(listOf(500, null, 300, null), lastReview!!.collectedCps)
        assertEquals(setOf(1), lastReview!!.excludedSlots)
        assertEquals(listOf(3), lastReview!!.missing.map { it.index })

        // 2. Undo and re-exclude index 1 to verify toggle off/on.
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(1, exclude = false))
        advance(50)
        assertTrue(lastReview!!.excludedSlots.isEmpty())
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(1, exclude = true))
        advance(50)

        // 3. Mark trailing slot (index 3) as × -> trims tail to length 3 (500, null, 300) and moves cpIndex to 2.
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(3, exclude = true))
        advance(50)
        assertEquals(listOf(500, null, 300), checkpoint!!.collectedCps)
        assertEquals(setOf(1), checkpoint!!.excludedSlots)
        assertEquals(2, checkpoint!!.cpIndex)
        assertTrue(lastReview!!.missing.isEmpty())
        scan.cancel()

        // 4. Persist through BoxReverseCheckpoint and resume IV scan: skips excluded index 1 cleanly.
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val store = BoxReverseCheckpoint(ctx)
        assertTrue(store.save(BoxReverseCheckpoint.State(
            checkpoint!!.collectedCps, checkpoint!!.cpIndex, 0,
            collectingCps = false, collectionComplete = true, excludedSlots = checkpoint!!.excludedSlots,
        )))
        val loaded = store.load()!!
        assertEquals(setOf(1), loaded.excludedSlots)
        assertEquals(2, loaded.remaining)

        var step = 0
        val detailSig1 = signature(0x55555555)
        val detailSig2 = signature(0x66666666)
        val detailPort = object : BoxReverseAutoScan.Port by port {
            override fun frame() = ReaderAutoScan.Frame(
                if (step == 0) detailSig1 else detailSig2,
                SystemClock.elapsedRealtime(),
                appraisal = true,
            )
            override fun swipeRight(result: (Boolean) -> Unit) {
                step++
                result(true)
            }
        }
        val ivRunner = BoxReverseAutoScan(main, detailPort) { _, ok -> if (ok) finished = true }
        ivRunner.start(loaded.toResumeState())
        advance(3_000)
        assertTrue(finished)
        assertEquals(listOf(300, 500), capturedCps)
        ivRunner.cancel()
        store.clear()
    }

    @Test fun manualRecollectCorrectsMisreadCpAndSupportsManualEditClearAndRestart() {
        val main = Handler(Looper.getMainLooper())
        val sig = signature(0x77777777)
        var lastReview: BoxReverseAutoScan.BoxCpReview? = null
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        val archived = mutableListOf<BoxReverseAutoScan.ResumeState>()
        var cleared = 0
        val attemptLogs = mutableListOf<BoxReverseAutoScan.BoxAttemptLog>()
        var manualRows = listOf(
            BoxGridCpReader.BoxRow(listOf(810, 800, 715), 100),
            BoxGridCpReader.BoxRow(listOf(690, 680, 670), 300),
        )
        var autoRows = listOf(
            BoxGridCpReader.BoxRow(listOf(1500, 1490, 1480), 100),
        )
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(autoRows, 700f to 280f))
            }
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(manualRows, 700f to 280f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(true)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {}
            override fun swipeRight(result: (Boolean) -> Unit) = result(true)
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun archiveCheckpoint(state: BoxReverseAutoScan.ResumeState): Boolean {
                archived += state
                return true
            }
            override fun clearCheckpoint() { cleared++ }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                lastReview = review
                decision = result
            }
            override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) { attemptLogs += attempt }
            override fun hint(message: String) {}
        }

        // Stored plan has 713 instead of 715 with missing=0 and collectionComplete=false.
        val initial = listOf(900, 890, 880, 810, 800, 713, 690, 680, 670)
        val scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start(
            BoxReverseAutoScan.ResumeState(
                collectedCps = initial,
                cpIndex = 8,
                saved = 0,
                collectingCps = true,
                collectionComplete = false,
            )
        )
        advance(50)
        assertNotNull(lastReview)
        assertTrue(lastReview!!.missing.isEmpty())

        // 1. Manual edit directly changes unread 713 -> 714 and ClearCp sets it back to null.
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EditCp(5, 714))
        advance(50)
        assertEquals(714, lastReview!!.collectedCps[5])
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ClearCp(5))
        advance(50)
        assertNull(lastReview!!.collectedCps[5])

        // Restore 713 and verify manual_recollect resolves conflict (713 -> 715) and continues scroll!
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EnterCp(5, 713))
        advance(50)
        assertEquals(713, lastReview!!.collectedCps[5])
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(50)
        assertEquals(715, checkpoint!!.collectedCps[5])
        assertTrue(attemptLogs.any { it.kind == "BOX_RECOLLECT" && it.reason == "OK" && it.trace.contains("713->715") })

        // 2. RestartFromBeginning archives the old plan, clears checkpoint, and starts scanning fresh!
        scan.cancel()
        val scan2 = BoxReverseAutoScan(main, port) { _, _ -> }
        scan2.start(
            BoxReverseAutoScan.ResumeState(
                collectedCps = listOf(900, 890, 880),
                cpIndex = 2,
                saved = 0,
                collectingCps = true,
                collectionComplete = false,
            )
        )
        advance(50)
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.RestartFromBeginning)
        advance(50)
        assertEquals(1, archived.size)
        assertEquals(listOf(900, 890, 880), archived.single().collectedCps)
        assertTrue(cleared >= 1)
        assertEquals(listOf(1500, 1490, 1480), checkpoint!!.collectedCps)
        scan2.cancel()
    }

    @Test fun midScrollTrimsBottomButtonZoneOccludedRowAndReadsItAfterScroll() {
        val main = Handler(Looper.getMainLooper())
        val occupied = BoxGridCpReader.Occupancy.OCCUPIED
        val unknown = BoxGridCpReader.Occupancy.UNKNOWN
        var sig = signature(0x11111111)
        var pageNum = 0
        var scrolls = 0
        var tapped = false
        var reviewOpened = false
        val page1Rows = listOf(
            BoxGridCpReader.BoxRow(listOf(900, 890, 880), 100),
            BoxGridCpReader.BoxRow(listOf(870, 860, 850), 600),
            BoxGridCpReader.BoxRow(listOf(840, 830, 820), 1100),
            BoxGridCpReader.BoxRow(listOf(810, 800, 790), 1600),
            // Row 4 sits in Pokémon GO's bottom × / sort button zone (centerY >= 1812): center & right occluded.
            BoxGridCpReader.BoxRow(listOf(780, null, null), 2096, occupiedCount = 3, occupancy = listOf(occupied, unknown, occupied)),
        )
        val page2Rows = listOf(
            BoxGridCpReader.BoxRow(listOf(840, 830, 820), 100),
            BoxGridCpReader.BoxRow(listOf(810, 800, 790), 600),
            // Previously occluded row now sits cleanly in the middle of the screen.
            BoxGridCpReader.BoxRow(listOf(780, 770, 760), 1100),
            BoxGridCpReader.BoxRow(listOf(750, 740, null), 1600, occupiedCount = 2),
        )
        lateinit var scan: BoxReverseAutoScan
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                pageNum++
                val rows = if (pageNum == 1) page1Rows else page2Rows
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        rows = rows,
                        lastTapPoint = 450f to 1650f,
                        cardTapPoint = { r, c -> (100f + c * 300f) to (rows[r].centerY + 50f) },
                        bottomButtonZoneY = 1812,
                    )
                )
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                if (scrolls == 1) sig = signature(0x22222222)
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = true
                scan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                reviewOpened = true
                result(BoxReverseAutoScan.BoxCpDecision.Stop)
            }
            override fun hint(message: String) {}
        }
        scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start()
        advance(6_000)
        assertFalse("Should not halt on bottom-button occluded row", reviewOpened)
        assertTrue("Should complete bottom scan and start IV automatically", tapped)
        assertEquals(2, scrolls)
    }

    @Test fun bottomBounceWithIdenticalTailRowsTransitionsToIvWithoutPlacementFailed() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x33333333)
        var scrolls = 0
        var tapped = false
        var reviewCount = 0
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        val attemptLogs = mutableListOf<BoxReverseAutoScan.BoxAttemptLog>()
        val tailRows = listOf(
            BoxGridCpReader.BoxRow(listOf(590, 580, 570), 200),
            BoxGridCpReader.BoxRow(listOf(560, 550, 540), 700),
            BoxGridCpReader.BoxRow(listOf(530, 520, 510), 1200),
        )
        lateinit var scan: BoxReverseAutoScan
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        rows = tailRows,
                        lastTapPoint = 750f to 1300f,
                        cardTapPoint = { r, c -> (100f + c * 300f) to (tailRows[r].centerY + 80f) },
                    )
                )
            }
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) = readBoxPage(result)
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                scrolls++
                // Simulate rubber-band bounce at the bottom changing the viewport signature on every scroll.
                sig = signature(0x33333333 + scrolls * 0x11111111)
                result(true)
            }
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tapped = true
                scan.cancel()
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = error("unexpected")
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected")
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                reviewCount++
                decision = result
            }
            override fun recordBoxAttempt(attempt: BoxReverseAutoScan.BoxAttemptLog) { attemptLogs += attempt }
            override fun hint(message: String) {}
        }

        // Start from incomplete plan with 2 missing tail slots, resolve via manual recollect, then bounce at bottom.
        scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start(
            BoxReverseAutoScan.ResumeState(
                collectedCps = listOf(590, 580, 570, 560, 550, 540, 530, null, null),
                cpIndex = 8,
                saved = 0,
                collectingCps = true,
                collectionComplete = false,
            )
        )
        advance(50)
        assertEquals(1, reviewCount)
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        advance(8_000)
        assertTrue("Should confirm bottom after bounce and tap into IV", tapped)
        assertEquals("Should not re-open review popup with PLACEMENT_FAILED", 1, reviewCount)
        assertTrue(attemptLogs.none { it.reason == "PLACEMENT_FAILED" })
        assertEquals(2, scrolls)
    }

    @Test fun reviewPhaseOpensVisualTeachDialogAndSelectingCandidateSavesRecordAndResumes() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x44444444)
        var appraisal = false
        var cpIndexCaptureCount = 0
        var holdCalls = 0
        val savedIds = mutableListOf<String>()
        val reviewRequests = mutableListOf<BoxReverseAutoScan.DetailReviewRequest>()
        var pendingDecision: ((BoxReverseAutoScan.DetailReviewDecision) -> Unit)? = null
        var dismissed = 0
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
                cpIndexCaptureCount++
                if (cpOverride == 200) {
                    result(
                        OverlayIvProcessor.Outcome(
                            text = "13,10,9 / 図鑑の名前と一致しません：要確認として仮保存",
                            added = false,
                            displayIv = "13,10,9",
                            displayCp = 200,
                            phase = OverlayIvProcessor.Phase.REVIEW,
                            recordId = "rec-200",
                            formCandidates = listOf("nidoran_male" to "ニドラン♂", "nidoran_female" to "ニドラン♀"),
                        )
                    )
                } else {
                    result(OverlayIvProcessor.Outcome("ok", true, "0,15,15", cpOverride, OverlayIvProcessor.Phase.SAVED, recordId))
                }
            }
            override fun reviewDetail(
                request: BoxReverseAutoScan.DetailReviewRequest,
                result: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
            ) {
                reviewRequests += request
                pendingDecision = result
            }
            override fun dismissDetailReview() {
                dismissed++
            }
            override fun holdCurrent(
                expected: ReaderAutoScan.Frame,
                expectedCp: Int?,
                result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit,
            ) {
                holdCalls++
                result(
                    com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result(
                        true,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Stage.DONE,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Reason.VERIFIED,
                    )
                )
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x66666666)
                result(true)
            }
            override fun saved(recordId: String) { savedIds += recordId }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(6_000)

        assertEquals(1, reviewRequests.size)
        assertEquals("rec-200", reviewRequests.single().recordId)
        assertEquals(200, reviewRequests.single().displayCp)
        assertEquals(BoxReverseAutoScan.Stage.REVIEW_DETAIL, reviewRequests.single().let { BoxReverseAutoScan.Stage.REVIEW_DETAIL })
        assertEquals(0, holdCalls)
        assertNull(doneResult)

        // Ensure scan stays cleanly paused in REVIEW_DETAIL for longer than capture timeout before user chooses.
        advance(35_000)
        assertNull(doneResult)

        pendingDecision!!.invoke(BoxReverseAutoScan.DetailReviewDecision.Resolved("ニドラン♀", 200))
        advance(4_000)

        assertEquals(1, dismissed)
        assertEquals(0, holdCalls)
        assertTrue(savedIds.contains("rec-200"))
        assertEquals(true, doneResult?.second)
        assertTrue(doneResult!!.first.contains("保存 2 体"))
    }

    @Test fun reviewDetailCanSkipWithPendingAndEnableAutoPendingForRestOfSession() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x44444444)
        var appraisal = false
        var reviewCalls = 0
        var holdCalls = 0
        var pendingDecision: ((BoxReverseAutoScan.DetailReviewDecision) -> Unit)? = null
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
                result(
                    OverlayIvProcessor.Outcome(
                        text = "review",
                        added = false,
                        displayIv = "13,10,9",
                        displayCp = cpOverride,
                        phase = OverlayIvProcessor.Phase.REVIEW,
                        recordId = "rec-$cpOverride",
                    )
                )
            }
            override fun reviewDetail(
                request: BoxReverseAutoScan.DetailReviewRequest,
                result: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
            ) {
                reviewCalls++
                pendingDecision = result
            }
            override fun holdCurrent(
                expected: ReaderAutoScan.Frame,
                expectedCp: Int?,
                result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit,
            ) {
                holdCalls++
                result(
                    com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result(
                        true,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Stage.DONE,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Reason.VERIFIED,
                    )
                )
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                sig = signature(0x66666666)
                result(true)
            }
            override fun hint(message: String) {}
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(6_000)

        assertEquals(1, reviewCalls)
        pendingDecision!!.invoke(BoxReverseAutoScan.DetailReviewDecision.SkipWithPending(autoPendingForSession = true))
        advance(8_000)

        assertEquals("Only first REVIEW item should open popup; second auto-skips to #pending", 1, reviewCalls)
        assertEquals(2, holdCalls)
        assertEquals(false, doneResult?.second)
        assertTrue(doneResult!!.first.contains("保存 0 体"))
    }

    @Test fun reviewDetailWaitsBrieflyForTransientForegroundRecoveryWithoutFalseStop() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x44444444)
        var appraisal = false
        var fg = true
        var pendingDecision: ((BoxReverseAutoScan.DetailReviewDecision) -> Unit)? = null
        var stoppedReason: BoxReverseAutoScan.StopReason? = null
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = fg
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(listOf(BoxGridCpReader.BoxRow(listOf(200), 100)), 400f to 300f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x55555555)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                result(
                    OverlayIvProcessor.Outcome(
                        text = "review",
                        added = false,
                        displayIv = "13,10,9",
                        displayCp = cpOverride,
                        phase = OverlayIvProcessor.Phase.REVIEW,
                        recordId = "rec-200",
                    )
                )
            }
            override fun reviewDetail(
                request: BoxReverseAutoScan.DetailReviewRequest,
                result: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
            ) {
                pendingDecision = result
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
        advance(6_000)

        // Simulate transient overlay/IME teardown holding focus for 120ms when decision fires.
        fg = false
        pendingDecision!!.invoke(BoxReverseAutoScan.DetailReviewDecision.Resolved("ニドラン♀", 200))
        advance(100)
        assertNull("Must wait briefly for GO focus return instead of stopping immediately", stoppedReason)
        fg = true
        advance(1_000)

        assertEquals(BoxReverseAutoScan.StopReason.COMPLETED, stoppedReason)
        assertEquals(true, doneResult?.second)
        assertTrue(doneResult!!.first.contains("保存 1 体"))
    }

    @Test fun reviewWithMultipleFormCandidatesAndKnownCpOpensPopupImmediatelyOnFirstAttempt() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x44444444)
        var appraisal = false
        var captures = 0
        var reviewCalls = 0
        var stoppedReason: BoxReverseAutoScan.StopReason? = null
        var pendingDecision: ((BoxReverseAutoScan.DetailReviewDecision) -> Unit)? = null
        var doneResult: Pair<String, Boolean>? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(listOf(BoxGridCpReader.BoxRow(listOf(316), 100)), 400f to 300f))
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x55555555)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(true)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                captures++
                result(
                    OverlayIvProcessor.Outcome(
                        text = "13,10,9 / タイプだけでは地方・フォルムを区別できません：ライチュウ, ライチュウ（アローラ）：要確認として仮保存",
                        added = false,
                        displayIv = "13,10,9",
                        displayCp = cpOverride,
                        phase = OverlayIvProcessor.Phase.REVIEW,
                        recordId = "rec-raichu",
                        formCandidates = listOf("raichu" to "ライチュウ", "raichu_alolan" to "ライチュウ（アローラ）"),
                    )
                )
            }
            override fun reviewDetail(
                request: BoxReverseAutoScan.DetailReviewRequest,
                result: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
            ) {
                reviewCalls++
                pendingDecision = result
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
        advance(6_000)

        assertEquals(1, captures)
        assertEquals(1, reviewCalls)
        assertNull(stoppedReason)

        pendingDecision!!.invoke(BoxReverseAutoScan.DetailReviewDecision.Resolved("ライチュウ（アローラ）", 316))
        advance(1_000)

        assertEquals(BoxReverseAutoScan.StopReason.COMPLETED, stoppedReason)
        assertEquals(true, doneResult?.second)
        assertTrue(doneResult!!.first.contains("保存 1 体"))
    }

    @Test fun unholdsPendingTagAfterSavedAndResolvedCaptureWhenPendingRibbonIsVisible() {
        val main = Handler(Looper.getMainLooper())
        var sig = signature(0x11111111)
        var appraisal = false
        var captures = 0
        var unholdCalls = 0
        var stoppedReason: BoxReverseAutoScan.StopReason? = null
        var doneResult: Pair<String, Boolean>? = null
        var pendingDecision: ((BoxReverseAutoScan.DetailReviewDecision) -> Unit)? = null

        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(sig, SystemClock.elapsedRealtime(), appraisal)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(
                    BoxReverseAutoScan.BoxPageResult(
                        listOf(BoxGridCpReader.BoxRow(listOf(316, 400), 100)),
                        400f to 300f,
                    )
                )
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(true)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                appraisal = true
                sig = signature(0x55555555)
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) {
                appraisal = true
                result(true)
            }
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) {
                captures++
                if (captures == 1) {
                    result(
                        OverlayIvProcessor.Outcome(
                            text = "ok",
                            added = true,
                            displayIv = "0,15,15",
                            displayCp = cpOverride,
                            phase = OverlayIvProcessor.Phase.SAVED,
                            recordId = recordId,
                            pendingTagVisible = true,
                        )
                    )
                } else {
                    result(
                        OverlayIvProcessor.Outcome(
                            text = "review",
                            added = false,
                            displayIv = "13,10,9",
                            displayCp = cpOverride,
                            phase = OverlayIvProcessor.Phase.REVIEW,
                            recordId = "rec-nidoran",
                            formCandidates = listOf("nidoran_male" to "ニドラン♂", "nidoran_female" to "ニドラン♀"),
                            pendingTagVisible = true,
                        )
                    )
                }
            }
            override fun unholdCurrent(
                expected: ReaderAutoScan.Frame,
                expectedCp: Int?,
                result: (com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result) -> Unit,
            ) {
                unholdCalls++
                appraisal = false
                result(
                    com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Result(
                        true,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Stage.DONE,
                        com.example.pokemonivreader.overlayqueue.GoHoldWorkflow.Reason.VERIFIED,
                    )
                )
            }
            override fun reviewDetail(
                request: BoxReverseAutoScan.DetailReviewRequest,
                result: (BoxReverseAutoScan.DetailReviewDecision) -> Unit,
            ) {
                pendingDecision = result
            }
            override fun swipeRight(result: (Boolean) -> Unit) {
                assertTrue("Reopen appraisal before swiping after #pending removal", appraisal)
                sig = signature(0x66666666)
                result(true)
            }
            override fun hint(message: String) {}
            override fun stopped(stage: BoxReverseAutoScan.Stage, reason: BoxReverseAutoScan.StopReason, saved: Int, collectedCps: Int) {
                stoppedReason = reason
            }
        }

        val scan = BoxReverseAutoScan(main, port) { msg, completed ->
            doneResult = msg to completed
        }
        scan.start()
        advance(10_000)

        assertEquals(2, captures)
        assertEquals(1, unholdCalls)
        assertNotNull(pendingDecision)
        pendingDecision!!.invoke(BoxReverseAutoScan.DetailReviewDecision.Resolved("ニドラン♀", 316))
        advance(6_000)

        assertEquals(2, unholdCalls)
        assertEquals(BoxReverseAutoScan.StopReason.COMPLETED, stoppedReason)
        assertEquals(true, doneResult?.second)
        assertTrue(doneResult!!.first.contains("保存 2 体"))
    }

    @Test fun boxReviewPersistsLocalRepairsWithoutForegroundAndDoesNotOperateGo() {
        var goForeground = true
        val port = object : PartialBoxPort() {
            override fun foreground() = goForeground
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        assertNotNull(port.review)
        val taps = port.taps
        val scrolls = port.scrolls
        goForeground = false
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(1, exclude = true))
        assertTrue(1 in port.checkpoint!!.excludedSlots)
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.ToggleExclude(1, exclude = false))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EnterCp(1, 400))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EditCp(1, 401))
        assertEquals(listOf(500, 401, 300), port.checkpoint!!.collectedCps)
        assertEquals(taps, port.taps)
        assertEquals(scrolls, port.scrolls)
        scan.cancel()
    }

    @Test fun repeatedDetectionMissesKeepAlignedBadgesButConflictOrCpEditClearsOnlyAffectedSlot() {
        val left = BoxGridCpReader.Slot(0, 0)
        val right = BoxGridCpReader.Slot(0, 2)
        val port = PartialBoxPort().apply {
            rows = listOf(BoxGridCpReader.BoxRow(listOf(500, null, 700), 100))
            recaptured = rows
            manualRows = rows
            boxStatusEvidence = mapOf(
                left to setOf(BoxSlotStatus.SHADOW),
                right to setOf(BoxSlotStatus.PURIFIED),
            )
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertEquals("✦", port.review!!.badgeLabel(2))

        // 1st transient miss on the same aligned page must NOT flicker away confirmed marks.
        port.boxStatusEvidence = emptyMap()
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertEquals("✦", port.review!!.badgeLabel(2))

        repeat(3) {
            port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
            assertEquals("🔥", port.review!!.badgeLabel(0))
            assertEquals("✦", port.review!!.badgeLabel(2))
        }

        // Positive contradictory evidence is not a miss; do not display either
        // badge for that slot. The other slot remains unaffected.
        port.boxStatusEvidence = mapOf(right to setOf(BoxSlotStatus.SHADOW))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(2))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.EditCp(0, 510))
        assertNull(port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(2))
        scan.cancel()
    }

    @Test fun reopenedDuplicateCpDoesNotMisapplyPriorManualStatusOrFreshVerificationOnSameCp() {
        val left = BoxGridCpReader.Slot(0, 0)
        val right = BoxGridCpReader.Slot(0, 2)
        val port = PartialBoxPort().apply {
            rows = listOf(
                BoxGridCpReader.BoxRow(listOf(500, null, 500), 100),
                BoxGridCpReader.BoxRow(listOf(720, 830, 940), 220),
            )
            recaptured = rows
            manualRows = rows
            boxStatusEvidence = mapOf(left to setOf(BoxSlotStatus.SHADOW))
        }
        val scan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        scan.start()
        advance(50)
        assertEquals("🔥", port.review!!.badgeLabel(0))

        // Within the current verified session, manual corrections are respected across noisy reads/misses.
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(0, BoxSlotStatus.NORMAL))
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(2, BoxSlotStatus.PURIFIED))
        assertNull(port.review!!.badgeLabel(0))
        assertEquals("✦", port.review!!.badgeLabel(2))
        port.boxStatusEvidence = mapOf(left to setOf(BoxSlotStatus.SHADOW), right to emptySet())
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertNull(port.review!!.badgeLabel(0))
        assertEquals("✦", port.review!!.badgeLabel(2))
        scan.cancel()

        // After resuming a saved plan, same slot + same duplicate CP (500) could be a reordered/swapped Pokémon.
        // Recollecting with a miss on slot 2 must NOT auto-promote prior manualStatus to fresh/verified,
        // and fresh auto-SHADOW on slot 0 must NOT be overridden by the stale prior-session manual NORMAL.
        val resumed = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ -> }
        resumed.start(port.checkpoint!!)
        assertNull(port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(2))

        port.boxStatusEvidence = mapOf(left to setOf(BoxSlotStatus.SHADOW), right to emptySet())
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.Recollect)
        assertEquals("🔥", port.review!!.badgeLabel(0))
        assertNull(port.review!!.badgeLabel(2))

        // Only an explicit fresh manual edit on the aligned reopened page applies in the new session.
        port.decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.SetStatus(2, BoxSlotStatus.PURIFIED))
        assertEquals("✦", port.review!!.badgeLabel(2))
        resumed.cancel()
    }

    @Test fun displayBadgePolicySeparatesDisplayContinuityFromAlignmentBreakdown() {
        val cps = listOf<Int?>(500, 600, 500)
        val statuses = mapOf(
            0 to BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.SHADOW)),
            2 to BoxSlotStatus.Observation(500, setOf(BoxSlotStatus.PURIFIED)),
        )
        // Verified aligned state shows confirmed marks.
        assertEquals("🔥", BoxSlotStatus.displayBadge(cps, 0, emptySet(), emptyMap(), statuses, emptySet()))
        assertEquals("✦", BoxSlotStatus.displayBadge(cps, 2, emptySet(), emptyMap(), statuses, emptySet()))
        // Alignment breakdown / unverified slot hides unverified marks while saved history stays explicit.
        assertNull(BoxSlotStatus.displayBadge(cps, 0, emptySet(), emptyMap(), statuses, setOf(0, 2)))
        assertEquals("🔥", BoxSlotStatus.displayBadge(cps, 0, emptySet(), mapOf(0 to BoxSlotStatus.SHADOW), statuses, setOf(0, 2)))
        // Entity trust remains AMBIGUOUS_SLOT for reopened duplicate CP without fresh verification.
        val reopened = BoxSlotStatus.duplicateBadgeCps(cps, statuses)
        assertEquals(ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT,
            BoxSlotStatus.forReverseCapture(statuses, cps, 0, positionVerified = true, reopenedBadgeCps = reopened))
    }
}
