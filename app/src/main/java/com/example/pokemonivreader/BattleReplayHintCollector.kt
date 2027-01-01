package com.example.pokemonivreader

/** Unverified data collection for a future replay gate. Never returns SKIP. */
internal object BattleReplayHintCollector {
    data class Anchor(val offsetMs:Long,val visualHint:Long)
    data class Hint(val startMs:Long,val endMs:Long,val minuteOfDay:Int?,val anchors:List<Anchor>)
    fun capture(start:Long,end:Long,observations:List<BattleBoundaryCandidates.Observation>):Hint {
        val inside=observations.filter{it.timeMs in start until end}
        val clocks=inside.filter{it.timeMs-start<=8_000L}.mapNotNull{it.clockMinuteOfDay}
        val minute=clocks.distinct().singleOrNull()?.takeIf{clocks.size>=2}
        val frames=inside.filter{it.visualHint!=null && (it.bothBattleHud||it.reviewHud)}
        // Preserve no more than 12 ordered coarse image hints across this range.
        val sample=if(frames.size<=12)frames else (0..11).map{frames[it*(frames.size-1)/11]}
        return Hint(start,end,minute,sample.map{Anchor(it.timeMs-start,it.visualHint!!)})
    }
    fun sameClockReviewCount(hints:List<Hint>):Int =
        hints.filter{it.minuteOfDay!=null}.groupBy{it.minuteOfDay}.values.sumOf{(it.size-1).coerceAtLeast(0)}
}
