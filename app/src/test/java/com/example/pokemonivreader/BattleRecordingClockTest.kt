package com.example.pokemonivreader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleRecordingClockTest {
    @Test fun ratioIsNeverTakenFromPreview() {
        val input = BattleClipSource(1, false, 0, .3f)
        assertEquals(.48f, input.previewRatio)
        assertThrows(RecordingInputError::class.java) { input.checkAnalysisLayout() }
        input.copy(displayRatio = .45f).checkAnalysisLayout()
    }

    @Test fun nonzeroPtsAndReorderedInputKeepRawAndPlaybackClocks() {
        val times = longArrayOf(70000, 370000, 170000, 270000, 470000, 670000, 570000, 770000)
        val clock = BattleRecordingClock(times, 10_000, 700_000, 800_000)
        assertEquals(listOf(1, 6), clock.samples.map { it.frame })
        val points = clock.samples.map { BattleRecordingPoint(it.frame, it.rawUs - clock.originUs, null) }
        val review = BattleRecordingReview("a".repeat(64), 10_000, 700_000, false, points, clock.originUs)
        val json = JSONObject(review.toJson())
        assertEquals(70_000, json.getJSONArray("clock").getInt(2))
        val row = json.getJSONArray("points").getJSONArray(1)
        assertEquals(670_000, row.getInt(1))
        assertEquals(590_000, row.getInt(2))
        assertEquals(600_000L, review.scenes.last().ptsUs)
        assertThrows(RecordingInputError::class.java) { BattleRecordingClock(longArrayOf(1,1), 0, 2, 2) }
        assertThrows(RecordingInputError::class.java) { BattleRecordingClock(longArrayOf(-1,0), 0, 2, 2) }
    }

    @Test fun decoderRejectsConsumedOrUnsubmittedPtsAndStopsAtReorderedTail() {
        val input = longArrayOf(0, 600000, 200000, 500000, 900000, 700000, 800000)
        val clock = BattleRecordingClock(input, 0, 550000, 1000000)
        val pass = clock.DecodeWindow(0)
        pass.submit(0)
        pass.receive(0)
        assertThrows(RecordingInputError::class.java) { pass.receive(0) }
        assertThrows(RecordingInputError::class.java) { pass.receive(500000) }
        pass.submit(600000)
        pass.submit(200000)
        pass.submit(500000)
        assertTrue(pass.finished)
        pass.receive(200000)
        pass.receive(500000)
        pass.receive(600000)
        assertThrows(RecordingInputError::class.java) { pass.receive(500000) }
        assertThrows(RecordingInputError::class.java) { clock.DecodeWindow(900000) }
        assertThrows(RecordingInputError::class.java) { clock.DecodeWindow(-1) }
    }

    @Test fun lostLastOutputCannotFeedTheRestOfATwentyMinuteRecording() {
        val clock = BattleRecordingClock(LongArray(120000) { it * 10000L }, 0, 600000, 1200000000)
        val pass = clock.DecodeWindow(0)
        for (i in 0..50) {
            pass.submit(i * 10000L)
            if (i < 50) pass.receive(i * 10000L)
        }
        assertTrue(pass.finished)
        assertThrows(RecordingInputError::class.java) { pass.submit(510000) }
        val resumed = clock.DecodeWindow(400000)
        resumed.submit(400000)
        assertThrows(RecordingInputError::class.java) { resumed.submit(420000) }
    }

    @Test fun gapAndTwentyMinuteSelection() {
        val clock = BattleRecordingClock(LongArray(144000) { it * 1_000_000L / 120 }, 0, 1_200_000_000, 1_200_000_000)
        assertEquals(2400, clock.samples.size)
        assertTrue(clock.samples.none { it.gap })
        assertTrue(BattleRecordingClock(longArrayOf(0, 200000, 500000), 0, 600000, 600000).samples.last().gap)
    }

    @Test fun rejectsInvalidValuesAndOrdersAndEnforcesBothWebLimits() {
        fun document(rows: List<BattleRecordingPoint>) =
            BattleRecordingReview("b".repeat(64), 0, 86_400_000_000L, false, rows)
        val p = BattleRecordingPoint(0, 0, BattleHudReading(0, null, 1000, null))
        for (rows in listOf(emptyList(), listOf(p.copy(frame = -1)), listOf(p.copy(ptsUs = -1)),
            listOf(p, p.copy(frame = 1)), listOf(p, p.copy(ptsUs = 1)),
            listOf(p.copy(reading = BattleHudReading(-1, null, null, null))),
            listOf(p.copy(reading = BattleHudReading(null, null, 1001, null))))) {
            assertThrows(IllegalArgumentException::class.java) { document(rows) }
        }
        val rows = List(4096) { p.copy(frame = it, ptsUs = it.toLong()) }
        assertEquals(4096, JSONObject(document(rows).toJson()).getJSONArray("points").length())
        assertThrows(IllegalArgumentException::class.java) { document(rows + p.copy(frame = 4096, ptsUs = 4096)) }
        val huge = rows.map { it.copy(frame = it.frame + 1_000_000, ptsUs = 80_000_000_000L + it.ptsUs) }
        assertThrows(IllegalArgumentException::class.java) { document(huge).toJson() }
    }

    @Test fun changesDoNotBridgeUnknownOrLongGaps() {
        val points = listOf(1000, 901, 801, null, 600, 0, 500).mapIndexed { i, hp ->
            BattleRecordingPoint(i, i * 500_000L + if (i >= 5) 300_000 else 0, BattleHudReading(hp,null,null,null))
        }
        assertEquals(listOf(0, 2, 6), BattleRecordingReview("a".repeat(64), 0, 4_000_000, false, points).scenes.map { it.frame })
    }
}
