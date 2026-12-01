package com.example.pokemonivreader.overlayqueue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoStopPopupContentTest {
    @Test fun targetCpStaysAheadOfStatusAndChangesWithTheNextIndividual() {
        val content = GoStopPopupContent()
        content.beginIndividual("669&CP131")
        content.update("検索結果を確認しています".repeat(20))
        assertTrue(content.hasTargetCp)
        assertTrue(content.text().startsWith("⏹ 停止 | 処理対象 CP 131 | "))
        content.update("名前を入力しています")
        assertEquals("⏹ 停止 | 処理対象 CP 131 | 名前を入力しています", content.text())

        content.beginIndividual("Stunky&cp202")
        assertEquals("⏹ 停止 | 処理対象 CP 202", content.text())
        content.clear()
        assertFalse(content.hasTargetCp)
        assertEquals("⏹ 停止", content.text())
    }

    @Test fun missingRangeAndMultipleCpDoNotShowThePreviousTarget() {
        val content = GoStopPopupContent()
        for (search in listOf("Stunky", "Stunky&cp131-150", "Stunky&cp131&cp150")) {
            content.beginIndividual("Stunky&cp202")
            content.beginIndividual(search)
            content.update("確認中")
            assertFalse(content.hasTargetCp)
            assertEquals("⏹ 停止 | 確認中", content.text())
        }
    }
}
