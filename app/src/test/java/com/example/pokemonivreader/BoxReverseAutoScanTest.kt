package com.example.pokemonivreader

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    @Test fun manualRecollectionFillsMultipleSlotsAndOffersOnlyTheRemainder() {
        checkRecollection(automatic = false)
    }

    @Test fun automaticModeStartsIvReadingAfterTheLastManualRecollection() {
        checkRecollection(automatic = true)
    }

    private fun checkRecollection(automatic: Boolean) {
        val main = Handler(Looper.getMainLooper())
        var tapped = false
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var positions = emptyList<String>()
        var manualCaptures = 0
        var downSwipes = 0
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(signature(0x44444444), SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(page(manualCaptures))
            }
            override fun readManualBoxPage(result: (BoxReverseAutoScan.BoxPageResult?) -> Unit) {
                manualCaptures++
                result(page(manualCaptures))
            }
            private fun page(captures: Int) = BoxReverseAutoScan.BoxPageResult(listOf(
                BoxGridCpReader.BoxRow(listOf(700, 699, 698), 100),
                BoxGridCpReader.BoxRow(listOf(500, 400.takeIf { captures > 0 }, 300), 250),
                BoxGridCpReader.BoxRow(listOf(200.takeIf { captures > 0 }, 199, 198.takeIf { captures > 1 }), 400),
                BoxGridCpReader.BoxRow(listOf(100, 99, 98), 550),
            ), 400f to 600f)
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                positions = review.positions
                decision = result
            }
            override fun scrollBoxDown(result: (Boolean) -> Unit) {
                downSwipes++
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
        val scan = BoxReverseAutoScan(main, port, automaticIvStart = automatic) { _, _ -> }
        scan.start()
        advance(8_000)
        assertEquals(3, positions.size)
        assertTrue(positions.contains("CP700／CP699／CP698 のすぐ下・中央"))
        val before = downSwipes
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.COLLECT)
        assertEquals(listOf("CP500／CP400／CP300 のすぐ下・右"), positions)
        assertEquals(before, downSwipes)
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.COLLECT)
        if (!automatic) {
            assertTrue(positions.isEmpty())
            assertEquals(before, downSwipes)
            assertFalse(tapped)
            decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.CONTINUE)
        }
        advance(5_000)
        assertTrue(tapped)
        scan.cancel()
    }

    @Test fun returningToBoxPreservesProgressAndResumesAtTheNextUnreadSlot() {
        val main = Handler(Looper.getMainLooper())
        var decision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var checkpoint: BoxReverseAutoScan.ResumeState? = null
        var tap: Pair<Float, Float>? = null
        val expectedTap = 123f to 456f
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = true
            override fun frame() = ReaderAutoScan.Frame(signature(0x44444444), SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) {
                result(BoxReverseAutoScan.BoxPageResult(
                    listOf(BoxGridCpReader.BoxRow(listOf(500, 400, 300), 100)), null,
                ) { row, col -> expectedTap.takeIf { row == 0 && col == 1 } })
            }
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                assertTrue(review.positions.isEmpty())
                assertTrue(review.nextIndividual.orEmpty().contains("CP400"))
                decision = result
            }
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) { checkpoint = state }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = error("unexpected scroll")
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) {
                tap = x to y
                result(true)
            }
            override fun openAppraisal(result: (Boolean) -> Unit) = result(false)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = error("unexpected capture")
            override fun swipeRight(result: (Boolean) -> Unit) = error("unexpected swipe")
            override fun hint(message: String) {}
        }
        val scan = BoxReverseAutoScan(main, port) { _, _ -> }
        scan.start(BoxReverseAutoScan.ResumeState(listOf(500, 400, 300), 1, 1))
        scan.requestBoxCollection()
        assertTrue(checkpoint!!.collectingCps)
        assertEquals(1, checkpoint!!.saved)
        assertEquals(1, checkpoint!!.cpIndex)
        decision!!.invoke(BoxReverseAutoScan.BoxCpDecision.CONTINUE)
        assertEquals(expectedTap, tap)
        assertFalse(checkpoint!!.collectingCps)
        assertEquals(1, checkpoint!!.cpIndex)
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
