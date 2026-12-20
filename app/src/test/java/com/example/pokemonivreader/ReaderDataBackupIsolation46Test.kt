package com.example.pokemonivreader

import android.content.Context
import com.example.pokemonivreader.overlayqueue.OverlayQueueStore
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ReaderDataBackupIsolation46Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val pref get() = context.getSharedPreferences("overlay_queue_placement", Context.MODE_PRIVATE)
    private val capture get() = File(File(context.filesDir, ScreenCaptureService.CAPTURE_DIR), "capture_46_1.png")
    private val key = "bubble_x_ratio"
    private val archivePixelBytes = byteArrayOf(1, 2, 3)
    private val currentPixelBytes = byteArrayOf(4, 5, 6)
    private val archivedPosition = 0.375f

    private fun validArchive(): ByteArray {
        val parent = requireNotNull(capture.parentFile)
        assertTrue(parent.isDirectory || parent.mkdirs())
        // The current archive treats capture entries as opaque bytes.
        capture.writeBytes(archivePixelBytes)
        assertTrue(pref.edit().putFloat(key, archivedPosition).commit())
        return ReaderDataBackup.export(context).also {
            assertEquals(1, ReaderDataBackup.inspect(it, context).captures)
        }
    }

    @Test fun emptyDestinationRestoresCaptureAndRealPlacementKey() {
        val zip = validArchive()
        assertTrue(capture.delete())
        assertTrue(pref.edit().remove(key).commit())
        assertEquals(1, ReaderDataBackup.restore(context, zip).importedFiles)
        assertArrayEquals(archivePixelBytes, capture.readBytes())
        assertEquals(archivedPosition, pref.getFloat(key, -1f), 0f)
    }

    @Test fun retryPreservesExistingPositionAndDoesNotDuplicateIdenticalCapture() {
        val zip = validArchive()
        assertTrue(pref.edit().putFloat(key, 0.625f).commit())
        repeat(2) {
            val r = ReaderDataBackup.restore(context, zip)
            assertEquals(0, r.importedFiles)
            assertEquals(1, r.skippedSettings)
            assertEquals(0.625f, pref.getFloat(key, -1f), 0f)
            assertArrayEquals(archivePixelBytes, capture.readBytes())
        }
    }

    @Test fun collisionRejectsBeforeImportingPositionAndPreservesImage() {
        val zip = validArchive()
        assertTrue(pref.edit().remove(key).commit())
        capture.writeBytes(currentPixelBytes)
        val error = runCatching { ReaderDataBackup.restore(context, zip) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message.orEmpty().contains("同名の保存画像"))
        assertArrayEquals(currentPixelBytes, capture.readBytes())
        assertFalse(pref.contains(key))
    }
    private fun seedQueue() {
        OverlayQueueStore(context).use { store ->
            store.writableDatabase.execSQL("INSERT INTO sessions (_id, created_at) VALUES (7, 1234)")
            store.writableDatabase.execSQL(
                "INSERT INTO items (_id, session_id, sequence, search_text, nickname) VALUES (19, 7, 1, 'test', 'name')"
            )
        }
    }

    private fun requireSingleQueueRow(copyCount: Int) {
        OverlayQueueStore(context).use { store ->
            val db = store.readableDatabase
            db.rawQuery("SELECT _id, created_at FROM sessions", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(7, it.getInt(0))
                assertEquals(1234, it.getInt(1))
                assertFalse(it.moveToNext())
            }
            db.rawQuery("SELECT _id, session_id, search_text, nickname, search_copy_count FROM items", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(19, it.getInt(0))
                assertEquals(7, it.getInt(1))
                assertEquals("test", it.getString(2))
                assertEquals("name", it.getString(3))
                assertEquals(copyCount, it.getInt(4))
                assertFalse(it.moveToNext())
            }
        }
    }

    @Test fun queueAlreadyCommittedDuringCaptureFailureIsReusedWithoutDuplicatingRows() {
        seedQueue()
        val zip = validArchive()
        assertEquals(1, ReaderDataBackup.inspect(zip, context).queueItems)
        assertTrue(context.deleteDatabase("overlay_copy_queue.db"))
        val captureDir = requireNotNull(capture.parentFile)
        assertTrue(capture.delete())
        assertTrue(captureDir.delete())
        // Creates an actual I/O failure at image creation, after queue commit.
        captureDir.writeText("fixture obstruction")
        val error = runCatching { ReaderDataBackup.restore(context, zip) }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
        requireSingleQueueRow(0)
        assertTrue(captureDir.delete())
        assertEquals(1, ReaderDataBackup.restore(context, zip).importedFiles)
        assertEquals(0, ReaderDataBackup.restore(context, zip).importedFiles)
        requireSingleQueueRow(0)
        assertArrayEquals(archivePixelBytes, capture.readBytes())
    }

    @Test fun sameQueueIdsButChangedProgressRejectBeforePreferenceOrCaptureWrites() {
        seedQueue()
        val zip = validArchive()
        OverlayQueueStore(context).use {
            it.writableDatabase.execSQL("UPDATE items SET search_copy_count = 1 WHERE _id = 19")
        }
        assertTrue(pref.edit().remove(key).commit())
        assertTrue(capture.delete())
        val error = runCatching { ReaderDataBackup.restore(context, zip) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message.orEmpty().contains("検索キュー履歴"))
        requireSingleQueueRow(1)
        assertFalse(pref.contains(key))
        assertFalse(capture.exists())
    }
}
