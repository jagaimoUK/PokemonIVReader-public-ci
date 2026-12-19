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

    @Test fun totalLimitPreservesAllExistingReferencesAndRespectsArchiveOrder() {
        val targetPath = dirs.newFolder("total-limit")
        val target = VisualMemoryStore(targetPath)
        val jpeg = ByteArrayOutputStream().use {
            assertTrue(ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", it))
            it.toByteArray()
        }
        fun species(n: Int) = when (n) {
            511 -> "new-form-a"
            512 -> "new-form-b"
            else -> "test-form-${n / 24}"
        }
        fun archive(numbers: List<Int>): ByteArray {
            val rows = org.json.JSONArray()
            val output = ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(output).use { zip ->
                fun entry(name: String, data: ByteArray) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
                numbers.forEachIndexed { i, n ->
                    val id = "entry-$i"
                    rows.put(org.json.JSONObject().put("recordId", id).put("speciesId", species(n))
                        .put("origin", "manual").put("createdAt", 0)
                        .put("ocrKey", VisualMemoryIndex.ocrKey("different-synthetic-$n")))
                    entry("$id.jpg", jpeg)
                    val vector = ByteArrayOutputStream().use { bytes ->
                        java.io.DataOutputStream(bytes).use { data ->
                            repeat(VisualMemoryIndex.DIMENSIONS) { data.writeFloat(if (it == n) 1f else 0f) }
                        }
                        bytes.toByteArray()
                    }
                    entry("$id.vec", vector)
                }
                entry("manifest.json", org.json.JSONObject().put("format", "pokemonivreader-visual-backup-v1")
                    .put("model", VisualMemoryIndex.MODEL).put("samples", rows).toString().toByteArray())
            }
            return output.toByteArray()
        }

        assertEquals(VisualMemoryStore.RestoreReport(511, 0, 0), target.restoreBackupReport(archive((0..510).toList())))
        val existing = target.read().samples.map { it.recordId }.toSet()
        assertEquals(511, existing.size)
        val original = existing.flatMap { listOf("$it.jpg", "$it.vec") }
            .associateWith { java.io.File(targetPath, it).readBytes() }
        val mixed = archive(listOf(0, 511, 512, 511))
        assertEquals(VisualMemoryStore.RestoreReport(1, 2, 1), target.restoreBackupReport(mixed))
        val reloaded = VisualMemoryStore(targetPath)
        val after = reloaded.read().samples
        assertEquals(existing.size + 1, after.size)
        assertTrue(after.any { it.speciesId == "new-form-a" })
        assertFalse(after.any { it.speciesId == "new-form-b" })
        assertTrue(after.map { it.recordId }.containsAll(existing))
        val index = java.io.File(targetPath, "index.json")
        val bytes = index.readBytes()
        assertEquals(VisualMemoryStore.RestoreReport(0, 3, 1), reloaded.restoreBackupReport(mixed))
        assertArrayEquals(bytes, index.readBytes())
        original.forEach { (name, content) ->
            assertArrayEquals(name, content, java.io.File(targetPath, name).readBytes())
        }
    }

    @Test fun secondVisualWriteFailureKeepsOldIndexAndAllowsRetry() {
        val targetPath = dirs.newFolder("io-target")
        var changes = 0
        val target = VisualMemoryStore(targetPath) { changes++ }
        val source = VisualMemoryStore(dirs.newFolder("io-source"))
        val probe = VisualMemoryStore(dirs.newFolder("io-probe"))
        val jpeg = ByteArrayOutputStream().use {
            assertTrue(ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", it))
            it.toByteArray()
        }
        fun seed(store: VisualMemoryStore, name: String, form: String, coordinate: Int) {
            val vector = FloatArray(VisualMemoryIndex.DIMENSIONS).apply { this[coordinate] = 1f }
            assertTrue(store.capture(name, vector, jpeg))
            assertTrue(store.teach(name, form, "manual", name))
        }
        seed(target, "original", "dewgong", 0)
        seed(source, "new-a", "azumarill", 1)
        seed(source, "new-b", "skarmory", 2)
        val archive = source.exportBackup()
        val order = VisualMemoryBackup.decode(archive).map { it.species }
        assertEquals(2, order.distinct().size)
        assertEquals(VisualMemoryStore.RestoreReport(2, 0, 0), probe.restoreBackupReport(archive))
        val idsByForm = probe.read().samples.associate { it.speciesId to it.recordId }
        val first = idsByForm.getValue(order[0])
        val second = idsByForm.getValue(order[1])

        val oldId = target.read().samples.single().recordId
        val originals = listOf("index.json", "$oldId.jpg", "$oldId.vec").associateWith {
            java.io.File(targetPath, it).readBytes()
        }
        val obstruction = java.io.File(targetPath, "$second.jpg.tmp")
        assertTrue(obstruction.mkdir())
        val beforeChanges = changes
        try {
            target.restoreBackupReport(archive)
            fail("Expected the second thumbnail write to fail")
        } catch (_: java.io.IOException) {
            // First files may already exist even though no new reference was persisted.
        }
        val reopened = VisualMemoryStore(targetPath) { changes++ }
        assertEquals(beforeChanges, changes)
        assertEquals(listOf(oldId), reopened.read().samples.map { it.recordId })
        originals.forEach { (name, bytes) ->
            assertArrayEquals(name, bytes, java.io.File(targetPath, name).readBytes())
        }
        assertTrue(java.io.File(targetPath, "$first.jpg").isFile)
        assertTrue(java.io.File(targetPath, "$first.vec").isFile)
        assertTrue(obstruction.delete())
        assertEquals(VisualMemoryStore.RestoreReport(2, 0, 0), reopened.restoreBackupReport(archive))
        assertEquals(beforeChanges + 1, changes)
        assertEquals(setOf(oldId, first, second),
            VisualMemoryStore(targetPath).read().samples.map { it.recordId }.toSet())
        originals.filterKeys { it != "index.json" }.forEach { (name, bytes) ->
            assertArrayEquals(name, bytes, java.io.File(targetPath, name).readBytes())
        }
    }
}
