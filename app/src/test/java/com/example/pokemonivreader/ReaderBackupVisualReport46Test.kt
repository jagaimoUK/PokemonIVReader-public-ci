package com.example.pokemonivreader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderBackupVisualReport46Test {
    private fun message(added: Int, duplicate: Int, capacity: Int): String {
        val summary = ReaderDataBackup.Summary(0, 0, 0, 0, 0, 128)
        return ReaderDataBackup.Restored(
            summary, 0, 0, 0, 0,
            VisualMemoryStore.RestoreReport(added, duplicate, capacity)
        ).describe()
    }

    @Test fun emptyArchiveShowsZeroAddedWithoutSkipClaims() {
        val result = message(0, 0, 0)
        assertTrue(result.contains("追加した認識見本: 0件"))
        assertFalse(result.contains("ため追加しなかった"))
    }

    @Test fun duplicateOnlyIsNotReportedAsRestored() {
        val result = message(0, 2, 0)
        assertTrue(result.contains("追加した認識見本: 0件"))
        assertTrue(result.contains("同じ認識見本があるため追加しなかった件数: 2件"))
        assertFalse(result.contains("上限に達した"))
    }

    @Test fun capacityAndDuplicateAndAddedAreCountedSeparately() {
        val result = message(1, 2, 3)
        assertTrue(result.contains("追加した認識見本: 1件"))
        assertTrue(result.contains("同じ認識見本があるため追加しなかった件数: 2件"))
        assertTrue(result.contains("上限に達したため追加しなかった認識見本: 3件"))
    }
}
