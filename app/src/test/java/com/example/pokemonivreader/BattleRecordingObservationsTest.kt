package com.example.pokemonivreader

import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleRecordingObservationsTest {
    @Test fun detectsBarsAndGaugeEdgesWithoutInventingValues() {
        val image = IntArray(360 * 800) { 0x262626 }
        fun bar(start: Int, top: Int, fill: Int) {
            for (y in top + 1 until top + 9) for (x in start until start + 98) {
                image[y * 360 + x] = if (y in top + 3..top + 6 && x - start < fill) 0x30CB81 else 0x626262
            }
        }
        fun button(cx: Int, split: Int) {
            for (y in -28..28) for (x in -28..28) if (x * x + y * y <= 28 * 28) {
                image[(716 + y) * 360 + cx + x] = if (y >= split) 0xB1B1B1 else 0x666666
            }
        }
        assertEquals(BattleHudReading(null, null, null, null), BattleRecordingHud.measure(image))
        bar(31, 401, 78)
        bar(242, 242, 49)
        button(111, 6)
        button(248, -8)
        val read = BattleRecordingHud.measure(image)
        assertEquals(796, read.ownHp)
        assertEquals(500, read.opponentHp)
        assertTrue(requireNotNull(read.leftGauge) in 385..435)
        assertTrue(requireNotNull(read.rightGauge) in 620..680)
        bar(31, 460, 33)
        val ambiguous = BattleRecordingHud.measure(image)
        assertNull(ambiguous.ownHp)
        assertEquals(read.leftGauge, ambiguous.leftGauge)
    }

    @Test fun webPayloadKeepsMeasuredPtsAndNulls() {
        val raw = MessageDigest.getInstance("SHA-256").digest("synthetic MP4".toByteArray(Charsets.UTF_8))
        val asset = BattleRecordingReview.asset(ByteArray(16) { 1 }, raw)
        assertEquals("01010101010101010101010101010101e3713c5eb9cd06b420a7792641286653", asset)
        val start = 712_345L
        val end = 3_654_321L
        val points = listOf(
            BattleRecordingPoint(18, 736_751L, BattleHudReading(910, 837, 387, null)),
            BattleRecordingPoint(35, 1_241_120L, BattleHudReading(910, 730, null, null)),
            BattleRecordingPoint(52, 1_755_442L, null),
            BattleRecordingPoint(68, 2_220_901L, BattleHudReading(null, null, null, null)),
        )
        val review = BattleRecordingReview(asset, start, end, true, points)
        val json = JSONObject(review.toJson())
        assertEquals("battle_video_review_v2", json.getString("schema"))
        assertEquals(end, json.getJSONObject("stream").getLong("end_us"))
        assertEquals("auto", json.getJSONObject("stream").getString("boundary"))
        assertEquals(0, json.getJSONArray("events").length())
        assertEquals(0, json.getJSONArray("windows").length())
        assertEquals(start, json.getJSONArray("clock").getLong(3))
        val rows = json.getJSONArray("points")
        val first = rows.getJSONArray(0)
        assertEquals(18, first.getInt(0))
        assertEquals(736_751L, first.getLong(1))
        assertEquals(24_406L, first.getLong(2))
        assertEquals(387, first.getInt(5))
        assertTrue(first.isNull(6))
        assertEquals("gap", rows.getJSONArray(2).getString(7))
        assertEquals("partial", rows.getJSONArray(3).getString(7))
        assertEquals(listOf(points[0], points[1], points[3]), review.scenes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFrameOnExclusiveBoundary() {
        BattleRecordingReview("a".repeat(64), 0, 1_500_000, false,
            listOf(BattleRecordingPoint(12, 1_500_000, null)))
    }
}
