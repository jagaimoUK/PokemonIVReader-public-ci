package com.example.pokemonivreader

import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Looper
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class BattleLiveCaptureStopTest {
    private fun field(service: BattleLiveCaptureService, name: String) =
        BattleLiveCaptureService::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun recording(block: (BattleLiveCaptureService, BattleLiveClipExportQueue) -> Unit) {
        val controller: ServiceController<BattleLiveCaptureService> =
            Robolectric.buildService(BattleLiveCaptureService::class.java).create()
        val service = controller.get()
        val lifecycle = field(service, "lifecycle").get(service) as BattleLiveCaptureLifecycle
        check(lifecycle.begin(userConsented = true, readerActive = false) && lifecycle.ready())
        field(service, "running").setBoolean(service, true)
        val queue = field(service, "exports").get(service) as BattleLiveClipExportQueue
        try {
            block(service, queue)
            assertFalse(field(service, "running").getBoolean(service))
            assertEquals(BattleLiveCaptureLifecycle.State.STOPPED, lifecycle.state)
        } finally {
            controller.destroy()
        }
    }

    private fun source(service: BattleLiveCaptureService, name: String):
        BattleLiveClipExportQueue.Clip {
        val file = File(service.cacheDir, "stop-fixture-$name.mp4").apply { writeBytes(byteArrayOf(1)) }
        return BattleLiveClipExportQueue.Clip(file, 0L, BattleBoundaryCandidates.Candidate(1L, 2L))
    }

    @Test fun explicitStopRetainsAcceptedWaitingClipAndRejectsLateEncoderOutput() =
        recording { service, queue ->
            // Deterministically model the producer handing off verified files while
            // the active exporter is suspended on media IO, then send the real notification action.
            val active = source(service, "active")
            val waiting = source(service, "waiting")
            val late = source(service, "late")
            assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(active))
            assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(waiting))
            repeat(2) {
                service.onStartCommand(Intent("battle-live-test.stop"), 0, 1)
            }
            assertFalse(field(service, "running").getBoolean(service))
            assertEquals(BattleLiveClipExportQueue.Offer.CLOSED, queue.offer(late))
            assertTrue("Explicit STOP must keep already accepted terminal clip", waiting.file.exists())
            assertTrue((field(service, "exportScope").get(service) as CoroutineScope).isActive)
            assertSame(waiting, queue.finished(active))
            assertEquals(BattleLiveClipExportQueue.Offer.DUPLICATE, queue.offer(waiting.copy()))
            assertNull(queue.finished(waiting))
            assertEquals(BattleLiveClipExportQueue.Offer.CLOSED, queue.offer(late))
        }

    @Test fun explicitStopBoundsAnUnresponsiveExportWithoutKeepingCaptureActive() =
        recording { service, queue ->
            val active = source(service, "timeout-active")
            val waiting = source(service, "timeout-waiting")
            assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(active))
            assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(waiting))
            service.onStartCommand(Intent("battle-live-test.stop"), 0, 1)
            val scope = field(service, "exportScope").get(service) as CoroutineScope
            assertFalse(field(service, "running").getBoolean(service))
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofSeconds(29))
            assertTrue(scope.isActive)
            assertTrue(waiting.file.exists())
            looper.idleFor(Duration.ofSeconds(1))
            assertFalse(scope.isActive)
            assertFalse(waiting.file.exists())
        }

    @Test fun osRevocationStillClosesAndCancelsWithoutRetainingWaitingClip() =
        recording { service, queue ->
            val active = source(service, "active")
            val waiting = source(service, "waiting")
            assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(active))
            assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(waiting))
            (field(service, "projectionCallback").get(service) as MediaProjection.Callback).onStop()
            assertFalse(waiting.file.exists())
            assertNull(queue.finished(active))
        }

    @Test fun explicitStopWithoutAnyAcceptedClipClosesQueueImmediately() =
        recording { service, queue ->
            service.onStartCommand(Intent("battle-live-test.stop"), 0, 1)
            assertEquals(BattleLiveClipExportQueue.Offer.CLOSED,
                queue.offer(source(service, "late")))
        }
}
