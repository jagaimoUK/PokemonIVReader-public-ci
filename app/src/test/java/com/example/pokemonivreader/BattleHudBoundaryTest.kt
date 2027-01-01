package com.example.pokemonivreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BattleHudBoundaryTest {
    private val pixels = IntArray(360 * 800) { 0x262626 }
    private fun bar(n: Int, color: Int = 0xe83032, trail: Int = 0) {
        for (y in 1..8) for (x in 0..97) {
            pixels[(400 + y) * 360 + 31 + x] = when {
                y !in 3..6 -> 0x626262
                x < n -> color
                x < n + trail -> 0xe83032
                else -> 0x626262
            }
        }
    }
    private fun button(cx: Int, cy: Int, tone: Int, lower: Int = tone) {
        for (y in -28..28) for (x in -28..28) if (x*x + y*y <= 784) {
            pixels[(cy + y) * 360 + cx + x] = if (y >= 6) lower else tone
        }
    }
    private fun read() = BattleRecordingHud.measure(pixels)

    @Test fun emptyFrameIsDifferentFromMissingOrObscured() {
        assertNull(read().ownHp)
        for (n in 0..4) {
            bar(n)
            assertEquals(n * 10 + if (n >= 3) 1 else 0, read().ownHp)
        }
        bar(98, 0x30CB81)
        assertEquals(1000, read().ownHp)
        bar(0)
        for (y in 403..406) for (x in 42..48) pixels[y*360+x] = 0xffffff
        assertNull(read().ownHp)
    }

    @Test fun ignoresDamageTailAndRejectsDetachedIcon() {
        bar(49, 0x30CB81, 19)
        assertEquals(500, read().ownHp)
        bar(49, 0x30CB81)
        for (y in 403..406) for (x in 92..98) pixels[y*360+x] = 0xe83032
        assertNull(read().ownHp)
    }

    @Test fun translucentTrackNeedsBothRailsAndUprights() {
        fun frame(fill: Int) {
            for (x in 0..103) for (y in 0..10) {
                pixels[(420 + y) * 360 + 36 + x] = when {
                    x == 0 || x == 103 || y == 0 || y == 10 -> 0xf2f2f2
                    x in 3 until (3 + fill) && y in 2..8 -> 0xed2323
                    else -> 0x172444
                }
            }
        }
        frame(0)
        assertEquals(0, read().ownHp)
        frame(2)
        assertEquals(21, read().ownHp)
        for (x in 36..139) pixels[430 * 360 + x] = 0x172444
        assertNull(read().ownHp)
    }

    @Test fun uniformGaugeEndpointsRemainUnknownEvenWithHpEvidence() {
        bar(2)
        button(111, 716, 0x666666)
        button(248, 716, 0xb1b1b1)
        assertEquals(BattleHudReading(20, null, null, null), read())
        button(111, 716, 0x2286ac)
        button(248, 716, 0xe7be33)
        assertEquals(BattleHudReading(20, null, null, null), read())
    }

    @Test fun circlesAloneCannotEstablishBattleHud() {
        button(111, 716, 0x666666, 0xb1b1b1)
        button(248, 716, 0x666666, 0xb1b1b1)
        assertEquals(BattleHudReading(null, null, null, null), read())
        pixels.fill(0x262626)
        button(182, 712, 0x666666, 0xb1b1b1)
        assertNull(read().leftGauge)
        bar(2)
        val single = read()
        assertEquals(20, single.ownHp)
        assertNull(single.opponentHp)
        assertEquals(393, single.leftGauge)
        assertNull(single.rightGauge)
    }

    @Test fun buttonRadiusAndBottomInsetFollowWidthAcrossLayouts() {
        for (height in listOf(2250, 2400, 2580)) {
            fun row(y: Int) = BattleRecordingHud.sourceRow(y, 1080, height)
            assertEquals(height - 252, row(716))
            assertEquals(168, row(744) - row(688))
            assertEquals(height / 2, row(400))
        }
    }

    @Test fun inconsistentRedRunIsNotAllRemainingHp() {
        bar(4, 0xb80810, 9)
        assertNull(read().ownHp)
    }
}
