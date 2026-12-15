package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BoxPurificationPreviewTest {
    private val wooper = EvolutionMath.Stats(75, 66, 146)
    private val quagsire = BoxPurificationPreview.Target("quagsire", "ヌオー", EvolutionMath.Stats(152, 143, 216))
    private val machoke = EvolutionMath.Stats(177, 125, 190)
    private val machamp = BoxPurificationPreview.Target("machamp", "カイリキー", EvolutionMath.Stats(234, 159, 207))
    private fun note(
        cp: Int,
        ivs: List<Int>,
        stats: EvolutionMath.Stats,
        targets: List<BoxPurificationPreview.Target> = emptyList(),
    ) = BoxPurificationPreview.calculate(
        true, BoxPurificationPreview.ActualState.SHADOW, "box_shadow_badge", true, cp, ivs, stats, targets
    )!!

    @Test fun exactGlEvolutionBoundaryAfterPurificationNotActualCp() {
        val observedIvs = mutableListOf(9, 13, 13)
        val lower = note(453, observedIvs, wooper, listOf(quagsire))
        val upper = note(454, listOf(10, 12, 12), wooper, listOf(quagsire))
        assertEquals(453, lower.observedCp)
        assertEquals(473, lower.hypotheticalCp)
        assertEquals(listOf(11, 15, 15), lower.hypotheticalIv)
        assertEquals(listOf(9, 13, 13), observedIvs)
        assertEquals(1500, lower.evolution.single().hypotheticalCp)
        assertEquals(1501, upper.evolution.single().hypotheticalCp)
        assertTrue(lower.formatDisplayLines().any { it.contains("ヌオー") && it.contains("GL CP範囲内") })
        assertTrue(upper.formatDisplayLines().any { it.contains("ヌオー") && it.contains("GL CP上限超過") })
        assertTrue(upper.formatDisplayLines().any { it.contains("実測CP454 → 試算CP474") })
        assertTrue(upper.formatDisplayLines().any { it == "元の個体値（検索で使う）：10 / 12 / 12" })
        assertTrue(upper.formatDisplayLines().any { it.contains("試算用IV 12/14/14") })
    }

    @Test fun exactUlEvolutionBoundaryAndNoDecreasingHighLevel() {
        val lower = note(1619, listOf(12, 10, 13), machoke, listOf(machamp))
        val upper = note(1620, listOf(11, 13, 11), machoke, listOf(machamp))
        assertEquals(1656, lower.hypotheticalCp)
        assertEquals(2500, lower.evolution.single().hypotheticalCp)
        assertEquals(2501, upper.evolution.single().hypotheticalCp)
        assertTrue(lower.formatDisplayLines().any { it.contains("カイリキー") && it.contains("UL CP範囲内") })
        assertTrue(upper.formatDisplayLines().any { it.contains("カイリキー") && it.contains("UL CP上限超過") })
    }

    @Test fun onlyIdenticalCpsAcrossAllPossibleLevelsCanBeShown() {
        val karp = EvolutionMath.Stats(29, 85, 85)
        val gyarados = BoxPurificationPreview.Target("gyarados", "ギャラドス", EvolutionMath.Stats(237, 186, 216))
        // CP10 -> four possible original PLs, all become PL25 under the explicit model.
        val consensus = note(10, listOf(0, 0, 0), karp, listOf(gyarados))
        assertNotNull(consensus.hypotheticalCp)
        assertNotNull(consensus.evolution.single().hypotheticalCp)
        val uncertain = note(10, listOf(0, 0, 0), EvolutionMath.Stats(30, 6, 6))
        assertNull(uncertain.hypotheticalCp)
        assertTrue(uncertain.formatDisplayLines().any { it.contains("元のPL候補") })
        val targetUncertain = note(10, listOf(0, 0, 0), EvolutionMath.Stats(1,1,1), listOf(gyarados))
        assertEquals(10, targetUncertain.hypotheticalCp)
        assertNull(targetUncertain.evolution.single().hypotheticalCp)
        assertTrue(targetUncertain.formatDisplayLines().any { it.contains("ギャラドス：試算CPを確定できません") })
    }

    @Test fun offAndAlreadyPurifiedAreInertAndWeakOverlayEvidenceIsHeld() {
        val ivs = listOf(9,13,13)
        assertNull(BoxPurificationPreview.calculate(false, BoxPurificationPreview.ActualState.SHADOW,
            "box_shadow_badge", true, 453, ivs, wooper))
        assertNull(BoxPurificationPreview.calculate(true, BoxPurificationPreview.ActualState.NORMAL_OR_PURIFIED,
            "box_purified_badge", true, 453, ivs, wooper))
        val weak = BoxPurificationPreview.calculate(true, BoxPurificationPreview.ActualState.SHADOW,
            "manual", true, 453, ivs, wooper)!!
        assertNull(weak.hypotheticalCp)
        assertTrue(weak.formatDisplayLines().any { it.contains("同一BOX枠") })
        val badIv = BoxPurificationPreview.calculate(true, BoxPurificationPreview.ActualState.SHADOW,
            "box_shadow_badge", false,453, ivs, wooper)!!
        assertNull(badIv.hypotheticalCp)
        val wrongProfile = BoxPurificationPreview.calculate(true, BoxPurificationPreview.ActualState.SHADOW,
            "box_shadow_badge", true,453, ivs, wooper, knownIncompatibleProfile=true)!!
        assertNull(wrongProfile.hypotheticalCp)
    }

    @Test fun unknownCpKeepsOnlyAssumptionsAndReasonNoFakeCandidate() {
        val unknown = note(9999, listOf(9,13,13), wooper, listOf(quagsire))
        assertNull(unknown.hypotheticalCp)
        assertTrue(unknown.evolution.isEmpty())
        assertEquals("リトレーン後の試算", unknown.title)
        assertTrue(unknown.formatDisplayLines().first().contains("TL25以上・相棒CPブーストなし"))
        assertFalse(unknown.formatDisplayLines().any { it.contains("GL CP範囲内") || it.contains("&purified") })
    }
}
