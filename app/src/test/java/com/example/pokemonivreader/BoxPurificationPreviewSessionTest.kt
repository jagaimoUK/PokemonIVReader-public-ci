package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BoxPurificationPreviewSessionTest {
    @Test fun snapshotsSurviveShowingResultsAndTargetsNeverReplaceEachOther() {
        val ephemeral = BoxPurificationPreviewSession()
        val rawLines = mutableListOf("実測CP1420 → 試算用CP1560")
        val first = BoxPurificationPreviewSession.Card("試算：同じCP", rawLines)
        val second = BoxPurificationPreviewSession.Card("試算：同じCP", listOf("試算保留"))
        ephemeral.record(ephemeral.generation, "box-1", first)
        ephemeral.record(ephemeral.generation, "box-2", second)
        rawLines[0] = "書き換え"
        val saved = ephemeral.snapshot()
        assertEquals(listOf(second, BoxPurificationPreviewSession.Card("試算：同じCP", listOf("実測CP1420 → 試算用CP1560"))), saved.cards)
        assertEquals(saved, ephemeral.snapshot())
        ephemeral.forget("box-2")
        assertEquals(1, ephemeral.snapshot().cards.size)
        assertEquals(2, saved.cards.size)
        assertFalse(ephemeral.snapshot().limited)
    }

    @Test fun offResetOrFreshRunCannotAcceptOldDelayedNoteAndBoundIsExplicit() {
        val ephemeral = BoxPurificationPreviewSession(limit = 2)
        fun card(n: Int) = BoxPurificationPreviewSession.Card("試算 $n", listOf(n.toString()))
        val first = ephemeral.generation
        ephemeral.record(first, "1", card(1))
        ephemeral.record(first, "2", card(2))
        ephemeral.record(first, "3", card(3))
        assertEquals(listOf(card(3), card(2)), ephemeral.snapshot().cards)
        assertTrue(ephemeral.snapshot().limited)
        ephemeral.clear()
        ephemeral.record(first, "4", card(4))
        assertTrue(ephemeral.snapshot().cards.isEmpty())
        assertFalse(ephemeral.snapshot().limited)
        ephemeral.record(ephemeral.generation, "4", card(4))
        assertEquals(listOf(card(4)), ephemeral.snapshot().cards)
    }

    @Test fun appDisplayReceivesActualAndHypotheticalValuesWithoutChangingTheInput() {
        val actualIv = mutableListOf(10, 12, 12)
        val actualCp = 454
        val session = BoxPurificationPreviewSession()
        val note = BoxPurificationPreview.calculate(
            true, BoxPurificationPreview.ActualState.SHADOW, "box_shadow_badge", true,
            actualCp, actualIv, EvolutionMath.Stats(75, 66, 146),
            listOf(BoxPurificationPreview.Target("quagsire", "ヌオー", EvolutionMath.Stats(152, 143, 216))),
        )!!
        session.recordProjection(session.generation, "same-actual", "ウパー", note)
        val actual = session.snapshot().cards.single()
        assertEquals("リトレーン後の試算：ウパー", actual.title)
        val lines = actual.lines.joinToString("\n")
        assertTrue("TL25以上・相棒CPブーストなし" in lines)
        assertTrue("元の個体値（検索で使う）：10 / 12 / 12" in lines)
        assertTrue("実測CP454 → 試算CP474" in lines)
        assertTrue("試算用IV 12/14/14" in lines)
        assertTrue("試算CP1501 ／ GL CP上限超過" in lines)
        assertEquals(listOf(10, 12, 12), actualIv)
        assertEquals(454, actualCp)
        val uncertain = BoxPurificationPreview.calculate(
            true, BoxPurificationPreview.ActualState.UNCONFIRMED, null, true,
            actualCp, actualIv, EvolutionMath.Stats(75, 66, 146),
        )!!
        session.recordProjection(session.generation, "uncertain", null, uncertain)
        assertTrue(session.snapshot().cards.first().lines.any { it.startsWith("試算保留") })
        assertFalse(session.snapshot().cards.first().lines.any { it.contains("試算CP") && it.contains("→") })
        assertNotNull(note.hypotheticalCp)
    }
}
