package com.example.pokemonivreader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BattleLiveClipExportQueueTest {
    @get:Rule val disk = TemporaryFolder()

    private fun source(name: String, bytes: Int): BattleLiveClipExportQueue.Clip {
        val file = File(disk.root, "$name.mp4").apply { writeBytes(ByteArray(bytes)) }
        return BattleLiveClipExportQueue.Clip(file, 1_000L, BattleBoundaryCandidates.Candidate(1L, 2L))
    }

    @Test fun ownsAtMostOneWaitingSourceAndDrainsItExactlyOnce() {
        val queue = BattleLiveClipExportQueue()
        val first = source("first", 10)
        val next = source("next", 10)
        val third = source("third", 10)
        assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(first))
        assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(next))
        assertEquals(BattleLiveClipExportQueue.Offer.DUPLICATE, queue.offer(next.copy()))
        assertEquals(BattleLiveClipExportQueue.Offer.LIMIT, queue.offer(third))
        assertSame(next, queue.finished(first))
        assertNull(queue.finished(first))
        assertNull(queue.abort(first))
        assertNull(queue.finished(next))
        assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(third))
    }

    @Test fun enforcesAggregateBytesWithoutDisplacingAnAcceptedSource() {
        val queue = BattleLiveClipExportQueue(100)
        val first = source("first", 70)
        val oversized = source("oversized", 31)
        val fits = source("fits", 30)
        assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(first))
        assertEquals(BattleLiveClipExportQueue.Offer.LIMIT, queue.offer(oversized))
        assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(fits))
        assertSame(fits, queue.finished(first))
    }

    @Test fun stoppingReturnsOnlyWaitingFileAndCannotDisturbRunningOwner() {
        val queue = BattleLiveClipExportQueue()
        val active = source("active", 10)
        val waiting = source("waiting", 10)
        val after = source("after", 10)
        assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(active))
        assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(waiting))
        assertSame(waiting, queue.stop())
        assertNull(queue.stop())
        assertEquals(BattleLiveClipExportQueue.Offer.DUPLICATE, queue.offer(active.copy()))
        assertEquals(BattleLiveClipExportQueue.Offer.CLOSED, queue.offer(after))
        assertNull(queue.finished(active))
    }

    @Test fun runningOwnerCancellationSealsQueueAndReturnsWaitingFileOnlyOnce() {
        val queue = BattleLiveClipExportQueue()
        val active = source("active", 10)
        val waiting = source("waiting", 10)
        assertEquals(BattleLiveClipExportQueue.Offer.START, queue.offer(active))
        assertEquals(BattleLiveClipExportQueue.Offer.WAITING, queue.offer(waiting))
        assertSame(waiting, queue.abort(active))
        assertNull(queue.abort(active))
        assertNull(queue.stop())
        assertEquals(BattleLiveClipExportQueue.Offer.CLOSED, queue.offer(waiting))
    }
}
