package com.example.pokemonivreader
import com.example.pokemonivreader.BattleBoundaryCandidates.Observation
import org.junit.Assert.*
import org.junit.Test
class BattleReplayHintCollectorTest {
    @Test fun clockRequiresTwoConsistentObservationsAndStrictSyntax(){
        assertEquals(729,BattleClipSignals.clockMinute(listOf("12:09")))
        assertNull(BattleClipSignals.clockMinute(listOf("25:09")))
        assertNull(BattleClipSignals.clockMinute(listOf("12:09","12:10")))
        val h=BattleReplayHintCollector.capture(0,2000,listOf(Observation(0,clockMinuteOfDay=729),Observation(1000,clockMinuteOfDay=729)))
        assertEquals(729,h.minuteOfDay)
        val unknown=BattleReplayHintCollector.capture(0,2000,listOf(Observation(0,clockMinuteOfDay=729)))
        assertNull(unknown.minuteOfDay)
    }
    @Test fun minuteCollisionIsOnlyReviewAndCompactVisualHints(){
        val o=(0L..30_000L step 500).map{Observation(it,bothBattleHud=true,clockMinuteOfDay=500,visualHint=it)}
        val a=BattleReplayHintCollector.capture(0,30_000,o)
        val b=a.copy(startMs=30000,endMs=60000)
        assertEquals(12,a.anchors.size);assertEquals(1,BattleReplayHintCollector.sameClockReviewCount(listOf(a,b)))
        assertEquals(0,BattleReplayHintCollector.sameClockReviewCount(listOf(a,b.copy(minuteOfDay=null))))
    }
}
