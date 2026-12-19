package com.example.pokemonivreader

import android.content.Context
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
}
