package com.example.pokemonivreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleClipSignalsTest {
    @Test fun exactNormalizedLabelsAndControlCharacters() {
        assertTrue(BattleClipSignals.cpLabel("ＣＰ １２３４"))
        assertFalse(BattleClipSignals.cpLabel("not CP 1234"))
        val start = BattleClipSignals.observe(1000, true, listOf("３"), emptyList(), emptyList())
        assertEquals(3, start.centralCountdown)
        val result = BattleClipSignals.observe(5000, false, emptyList(), listOf("You Win!"), listOf("NEXT BATTLE"))
        assertTrue(result.resultText)
        assertTrue(result.nextBattleButton)
    }

    @Test fun damageAndWarningAreNotOutcomeAndCountdown() {
        val event = BattleClipSignals.observe(1000, true, listOf("3", "2", "Attack incoming!"),
            listOf("You win some, you lose some", "Attack incoming!"), listOf("next battle team"))
        assertEquals(null, event.centralCountdown)
        assertFalse(event.centralGo)
        assertFalse(event.resultText)
        assertFalse(event.nextBattleButton)
    }

    @Test fun doesNotTreatNumbersOutsideCountdownAsStart() {
        val event = BattleClipSignals.observe(1000, true, listOf("CP 123", "13", "43"),
            listOf("3"), listOf("GO"))
        assertEquals(null, event.centralCountdown)
        assertFalse(event.centralGo)
    }
}
