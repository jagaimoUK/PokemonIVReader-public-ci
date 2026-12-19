package com.example.pokemonivreader

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class VisualMemoryRestoreCap46Test {
    @get:Rule val dirs = TemporaryFolder()

    @Test fun preserveOlderManualReferencesAndClassifyRetryWithoutEviction() {
        val targetPath = dirs.newFolder("target")
        val target = VisualMemoryStore(targetPath)
        val src = VisualMemoryStore(dirs.newFolder("import"))
        val thumbnail = BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB)
        val jpeg = ByteArrayOutputStream().use {
            assertTrue(ImageIO.write(thumbnail, "jpg", it))
            it.toByteArray()
        }
        fun seed(store: VisualMemoryStore, id: String, vectorIndex: Int) {
            val v = FloatArray(VisualMemoryIndex.DIMENSIONS).apply { this[vectorIndex] = 1f }
            assertTrue(store.capture(id, v, jpeg))
            assertTrue(store.teach(id, "dewgong", "manual", "synthetic-$vectorIndex"))
        }
        repeat(23) { seed(target, "old-$it", it) }
        seed(src, "existing", 0)
        seed(src, "fills-last-slot", 23)
        seed(src, "must-not-displace", 24)
        val old = target.read().samples.associate { it.recordId to it.ocrKey }
        assertEquals(23, old.size)
        val oldFiles = old.keys.flatMap { id -> listOf("$id.jpg", "$id.vec") }.associateWith {
            java.io.File(targetPath, it).readBytes()
        }
        assertEquals(46, oldFiles.size)
        val zip = src.exportBackup()

        assertEquals(VisualMemoryStore.RestoreReport(1, 1, 1), target.restoreBackupReport(zip))
        val reloaded = VisualMemoryStore(targetPath)
        val new = reloaded.read().samples.associate { it.recordId to it.ocrKey }
        assertEquals(24, new.size)
        assertTrue(new.entries.containsAll(old.entries))
        assertTrue(new.containsValue(VisualMemoryIndex.ocrKey("synthetic-23")))
        assertFalse(new.containsValue(VisualMemoryIndex.ocrKey("synthetic-24")))
        val indexFile = java.io.File(targetPath, "index.json")
        val before = indexFile.readBytes()
        assertEquals(VisualMemoryStore.RestoreReport(0, 2, 1), reloaded.restoreBackupReport(zip))
        assertArrayEquals(before, indexFile.readBytes())
        oldFiles.forEach { (name, bytes) ->
            assertArrayEquals(name, bytes, java.io.File(targetPath, name).readBytes())
        }
        assertEquals(new, VisualMemoryStore(targetPath).read().samples.associate { it.recordId to it.ocrKey })
    }
}
