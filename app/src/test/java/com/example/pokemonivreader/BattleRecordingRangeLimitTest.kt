package com.example.pokemonivreader
class BattleRecordingRangeLimitTest {
    @org.junit.Test fun longSourceShortSelectedRangeIsAllowedWithoutChangingOriginalFrameIndex() {
        val duration=2_043_000_000L
        val start=1_800_000_000L
        val end=start+60_000_000L
        requireAnalysisRange(start,end,duration)
        // 34 minute source at 30fps, under the existing native 180k frame bound.
        val pts=LongArray(61_290){ 13_333L + it*33_333L }
        val clock=BattleRecordingClock(pts,start,end,duration)
        org.junit.Assert.assertTrue(clock.samples.isNotEmpty())
        org.junit.Assert.assertTrue(clock.samples.first().frame > 50_000)
        org.junit.Assert.assertEquals(13_333L,clock.originUs)
        org.junit.Assert.assertTrue(clock.samples.all { it.rawUs-clock.originUs in start until end })
    }
    @org.junit.Test fun longSelectedRangeOrInvalidBoundaryStillRejected() {
        org.junit.Assert.assertThrows(RecordingInputError::class.java){requireAnalysisRange(0,1_201_000_000L,2_043_000_000)}
        org.junit.Assert.assertThrows(RecordingInputError::class.java){requireAnalysisRange(0,2_044_000_000L,2_043_000_000)}
        org.junit.Assert.assertThrows(RecordingInputError::class.java){requireAnalysisRange(10,10,2_043_000_000)}
    }
}
