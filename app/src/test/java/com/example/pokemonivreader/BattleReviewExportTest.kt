package com.example.pokemonivreader

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleReviewExportTest {
    private val data = ByteArray(240000) { it.toByte() }

    @Test fun shortWritesPreserveEveryByte() = runBlocking {
        val target = ByteArrayOutputStream()
        BattleReviewExport.transferFully(data.size) { offset, count ->
            val n = minOf(777, count)
            target.write(data, offset, n)
            n
        }
        assertArrayEquals(data, target.toByteArray())
    }

    @Test fun verificationHandlesShortReadsAndRejectsPrematureEof() = runBlocking {
        val target = ByteArray(data.size)
        BattleReviewExport.transferFully(data.size) { offset, count ->
            val n = minOf(359, count)
            data.copyInto(target, offset, offset, offset + n)
            n
        }
        assertArrayEquals(data, target)
        for (invalid in listOf(-1, 0, 16385)) {
            assertThrows(IOException::class.java) {
                runBlocking {
                    BattleReviewExport.transferFully(data.size) { offset, count ->
                        if (offset == 0) count else invalid
                    }
                }
            }
        }
    }

    @Test fun noSpaceAndStalledWritesFail() {
        for (stall in listOf(false, true)) {
            assertThrows(IOException::class.java) {
                runBlocking {
                    BattleReviewExport.transferFully(data.size) { offset, count ->
                        if (offset == 0) count else if (stall) 0 else throw IOException("ENOSPC")
                    }
                }
            }
        }
    }

    @Test fun cancellationStopsAtNextChunk() = runBlocking {
        var attempts = 0
        val job = launch {
            val self = currentCoroutineContext()[Job]!!
            BattleReviewExport.transferFully(data.size) { _, count ->
                attempts++
                self.cancel(CancellationException())
                count
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, attempts)
    }
}
