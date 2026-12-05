package com.example.pokemonivreader

import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.example.pokemonivreader.overlayqueue.GoStopOverlayPlacement
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class ReaderBoxWindowLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = requireNotNull(context.getSystemService(WindowManager::class.java))
    private val statusText = "ボックスCP収集中。取得済みのCPを保持して、次に読み取る位置を確認しています。"
    private val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private fun actionParams() = GoStopOverlayPlacement.touchableLayoutParams(type, 20, 100)
    private fun statusParams() = GoStopOverlayPlacement.passthroughLayoutParams(type, 20, 240, .8f)
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync { block() }

    @Test fun actualWindowsStartStopResumeResetAndStartFresh() {
        assertTrue("Grant SYSTEM_ALERT_WINDOW to the debug app on this test emulator", Settings.canDrawOverlays(context))
        val savedContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("window_lifecycle_test_$name", mode)
        }
        val checkpoint = BoxReverseCheckpoint(savedContext)
        val archive = BoxReverseCheckpoint.State(listOf(155), 0, 0)
        assertTrue(checkpoint.clear())
        assertTrue(checkpoint.archive(archive))
        val pair = ReaderWindowPair(manager)
        var scan: BoxReverseAutoScan? = null
        var stopReason: BoxReverseAutoScan.StopReason? = null
        var page: ((BoxReverseAutoScan.BoxPageResult) -> Unit)? = null
        var reviewDecision: ((BoxReverseAutoScan.BoxCpDecision) -> Unit)? = null
        var reviewPopup: ReaderResumePopup? = null
        var inForeground = true
        val port = object : BoxReverseAutoScan.Port {
            override fun foreground() = inForeground
            override fun frame() = ReaderAutoScan.Frame(CaptureGate.Signature(IntArray(400) { 0x222222 }),
                SystemClock.elapsedRealtime(), false)
            override fun readBoxPage(result: (BoxReverseAutoScan.BoxPageResult) -> Unit) { page = result }
            override fun scrollBoxDown(result: (Boolean) -> Unit) = result(false)
            override fun tapPoint(x: Float, y: Float, result: (Boolean) -> Unit) = result(false)
            override fun openAppraisal(result: (Boolean) -> Unit) = result(false)
            override fun capture(recordId: String, cpOverride: Int?, result: (OverlayIvProcessor.Outcome) -> Unit) = Unit
            override fun swipeRight(result: (Boolean) -> Unit) = result(false)
            override fun reviewBoxCps(review: BoxReverseAutoScan.BoxCpReview, result: (BoxReverseAutoScan.BoxCpDecision) -> Unit) {
                reviewDecision = result
                val popup = ReaderResumePopup(context).also { reviewPopup = it }
                assertTrue(popup.showBoxCpGaps(review, result))
            }
            override fun dismissBoxCpReview() { reviewPopup?.dismiss(); reviewPopup = null; reviewDecision = null }
            override fun saveCheckpoint(state: BoxReverseAutoScan.ResumeState) {
                assertTrue(checkpoint.save(BoxReverseCheckpoint.State(state.collectedCps, state.cpIndex, state.saved,
                    collectingCps = state.collectingCps, collectionComplete = state.collectionComplete)))
            }
            override fun resetCpList() = checkpoint.clear()
            override fun hint(message: String) = Unit
            override fun stopped(stage: BoxReverseAutoScan.Stage, reason: BoxReverseAutoScan.StopReason, saved: Int, collectedCps: Int) {
                stopReason = reason
            }
        }

        fun start(resume: BoxReverseAutoScan.ResumeState? = null): ReaderRunningControls {
            assertNull(scan)
            val next = ReaderRunningControls(context, statusText, {}, { scan?.cancel() }, separateStatusWindow = true)
            assertNull(next.actionsView.parent)
            assertNull(next.status.parent)
            assertTrue(pair.open(next.actionsView, actionParams(), next.status, statusParams()))
            val newScan = BoxReverseAutoScan(Handler(Looper.getMainLooper()), port) { _, _ ->
                port.dismissBoxCpReview()
                scan = null
                pair.close()
            }
            scan = newScan
            newScan.start(resume)
            return next
        }

        fun assertRegistered(views: ReaderRunningControls) {
            instrumentation.waitForIdleSync()
            main {
                assertTrue(views.actionsView.isAttachedToWindow)
                assertTrue(views.status.isAttachedToWindow)
                assertNotSame(views.actionsView.windowToken, views.status.windowToken)
                assertEquals(0, (views.actionsView.layoutParams as WindowManager.LayoutParams).flags and
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                assertNotEquals(0, (views.status.layoutParams as WindowManager.LayoutParams).flags and
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                assertTrue((views.status.layoutParams as WindowManager.LayoutParams).alpha < .8f)
                assertEquals(statusText, views.status.text.toString())
                assertNull(views.status.ellipsize)
                assertEquals(View.GONE, views.box?.visibility)
            }
        }

        fun assertRemoved(views: ReaderRunningControls) {
            instrumentation.waitForIdleSync()
            main {
                assertFalse(views.actionsView.isAttachedToWindow)
                assertFalse(views.status.isAttachedToWindow)
                assertNull(scan)
            }
        }

        try {
            lateinit var first: ReaderRunningControls
            main { first = start() }
            assertRegistered(first)
            main {
                val stalePage = checkNotNull(page)
                assertTrue(first.stop.performClick())
                assertEquals(BoxReverseAutoScan.StopReason.USER_STOP, stopReason)
                stalePage(BoxReverseAutoScan.BoxPageResult(emptyList(), null))
            }
            assertRemoved(first)

            lateinit var resumed: ReaderRunningControls
            main {
                val partial = BoxReverseCheckpoint.State(listOf(321, null), 1, 0,
                    collectingCps = true, collectionComplete = false)
                assertTrue(checkpoint.save(partial))
                resumed = start(checkpoint.load()?.toResumeState())
            }
            assertRegistered(resumed)
            main {
                val staleReview = checkNotNull(reviewDecision)
                inForeground = false
                staleReview(BoxReverseAutoScan.BoxCpDecision.Reset)
                assertEquals(BoxReverseAutoScan.StopReason.CP_RESET, stopReason)
                assertNull(checkpoint.load())
                assertEquals(archive, checkpoint.loadArchived())
                staleReview(BoxReverseAutoScan.BoxCpDecision.ContinueCollection)
                assertNull(checkpoint.load())
            }
            assertRemoved(resumed)

            lateinit var fresh: ReaderRunningControls
            main { inForeground = true; page = null; fresh = start() }
            assertRegistered(fresh)
            main {
                inForeground = false
                checkNotNull(page)(BoxReverseAutoScan.BoxPageResult(emptyList(), null))
                assertEquals(BoxReverseAutoScan.StopReason.FOREGROUND_LOST, stopReason)
            }
            assertRemoved(fresh)
        } finally {
            main { scan?.cancel(); pair.close(); reviewPopup?.dismiss() }
            checkpoint.clear()
        }
    }

    @Test fun androidRejectsAWindowViewThatAlreadyHasAParent() {
        assertTrue(Settings.canDrawOverlays(context))
        val pair = ReaderWindowPair(manager)
        main {
            val views = ReaderRunningControls(context, statusText, null, {})
            assertSame(views.root, views.actionsView.parent)
            try {
                assertFalse(pair.open(views.actionsView, actionParams(), views.status, statusParams()))
                assertFalse(views.actionsView.isAttachedToWindow)
                assertFalse(views.status.isAttachedToWindow)
            } finally {
                pair.close()
            }
        }
    }

    @Test fun rollbackAfterEitherWindowRegistrationFails() {
        assertTrue(Settings.canDrawOverlays(context))
        for (failAt in 1..2) {
            var attempted = 0
            val failing = object : WindowManager by manager {
                override fun addView(view: View, params: ViewGroup.LayoutParams) {
                    manager.addView(view, params)
                    if (++attempted == failAt) throw WindowManager.BadTokenException("test $failAt")
                }
            }
            val pair = ReaderWindowPair(failing)
            val views = ReaderRunningControls(context, statusText, null, {}, separateStatusWindow = true)
            try {
                main { assertFalse(pair.open(views.actionsView, actionParams(), views.status, statusParams())) }
                instrumentation.waitForIdleSync()
                main {
                    assertFalse(views.actionsView.isAttachedToWindow)
                    assertFalse(views.status.isAttachedToWindow)
                    assertNull(views.actionsView.parent)
                    assertNull(views.status.parent)
                }
            } finally {
                main { pair.close() }
            }
        }
    }
}
