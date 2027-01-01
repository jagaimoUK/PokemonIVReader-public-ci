package com.example.pokemonivreader

/** Pure pre-save decision, scoped to candidates of one authorized original recording. Never deletes. */
internal object BattleReplayDedup {
    enum class ClockKind { ORIGINAL_CAPTURE, REPLAY_OUTER_UI, UNKNOWN }
    data class Clock(val minuteOfDay:Int,val day:Long?,val kind:ClockKind) {
        init { require(minuteOfDay in 0..1439) }
    }
    /** visual is SHA256 of an independently canonicalized ROI frame, not pHash or name alone.
     * state is an independently measured normalized combat-state signature (HP/team/charge etc.).
     * Provenance and capture coverage must be verified by the future extractor. */
    data class Anchor(val relativeUs:Long,val visual:String,val state:String)
    data class Candidate(val id:String,val sourceSha:String,val sourceVerified:Boolean,val fromUs:Long,val toUs:Long,
        val clock:Clock?,val completeBounds:Boolean,val fingerprintVerified:Boolean,val anchors:List<Anchor>)
    enum class Action { KEEP, KEEP_AMBIGUOUS, SKIP_DUPLICATE }
    data class Decision(val id:String,val action:Action,val priorId:String?,val reason:String)
    private fun sha(s:String)=s.matches(Regex("[a-f0-9]{64}"))
    private fun trusted(c:Clock?)=c?.takeIf{it.kind==ClockKind.ORIGINAL_CAPTURE&&it.day!=null}
    private fun conflict(a:Clock?,b:Clock?):Boolean {
        val x=trusted(a);val y=trusted(b)
        return x!=null&&y!=null&&(x.day!=y.day||x.minuteOfDay!=y.minuteOfDay)
    }
    private fun robust(c:Candidate):Boolean {
        if(!c.sourceVerified||!c.completeBounds||!c.fingerprintVerified||c.anchors.size<8)return false
        val span=c.toUs-c.fromUs
        val a=c.anchors
        // Conservative starting threshold; not calibrated on real device recordings.
        return span>=20_000_000L && a.first().relativeUs<=2_000_000L &&
            span-a.last().relativeUs<=2_000_000L && a.last().relativeUs-a.first().relativeUs>=16_000_000L &&
            a.map{it.visual}.distinct().size>=6 &&
            a.zipWithNext().count{(x,y)->x.state!=y.state}>=3
    }
    private data class Content(val visual:List<String>,val state:List<String>)
    private fun content(c:Candidate)=Content(c.anchors.map{it.visual},c.anchors.map{it.state})
    private fun strong(a:Candidate,b:Candidate):Boolean {
        if(!robust(a)||!robust(b)||conflict(a.clock,b.clock))return false
        if(kotlin.math.abs((a.toUs-a.fromUs)-(b.toUs-b.fromUs))>500_000L)return false
        return content(a)==content(b)&&a.anchors.zip(b.anchors).all{(x,y)->kotlin.math.abs(x.relativeUs-y.relativeUs)<=250_000L}
    }
    /** Candidates are all collected before calling; order is original source PTS, not wall-clock HH:mm.
     * A skipped result is never a representative, and never authorizes deleting any file. */
    fun decide(input:List<Candidate>):List<Decision> {
        require(input.map{it.id}.distinct().size==input.size)
        require(input.map{it.sourceSha}.distinct().size<=1){"One original recording per decision"}
        input.forEach{c->
            require(c.id.isNotBlank()&&sha(c.sourceSha)&&c.fromUs>=0&&c.toUs>c.fromUs&&c.anchors.size<=64)
            require(c.anchors.all{it.relativeUs in 0 until c.toUs-c.fromUs&&sha(it.visual)&&sha(it.state)})
            require(c.anchors.zipWithNext().all{(a,b)->a.relativeUs<b.relativeUs})
        }
        val intervals=mutableMapOf<Pair<Long,Long>,Candidate>()
        val fingerprints=mutableMapOf<Content,Candidate>()
        val minute=mutableMapOf<Int,Candidate>()
        val visualFirst=mutableMapOf<String,Candidate>()
        val retained=mutableMapOf<String,Candidate>()
        val out=mutableListOf<Decision>()
        // Track maximum prior end for any possible overlapping interval; not enough for duplicate proof.
        var latestEnd:Candidate?=null
        for(c in input.sortedWith(compareBy<Candidate>{it.fromUs}.thenBy{it.toUs}.thenBy{it.id})) {
            val exact=intervals[c.fromUs to c.toUs]
            val fingerprint=if(robust(c))fingerprints[content(c)]else null
            if(c.sourceVerified&&exact?.sourceVerified==true) {
                out+=Decision(c.id,Action.SKIP_DUPLICATE,exact.id,"same verified source and exact half-open interval")
                continue
            }
            if(fingerprint!=null&&fingerprint.toUs<=c.fromUs&&strong(fingerprint,c)) {
                out+=Decision(c.id,Action.SKIP_DUPLICATE,fingerprint.id,"same verified independent frame+state sequence and temporal coverage")
                continue
            }
            val visualMatches=c.anchors.mapNotNull{visualFirst[it.visual]}.groupingBy{it.id}.eachCount()
            val visualPriorId=visualMatches.entries.firstOrNull{it.value>=3}?.key
            val minutePrior=c.clock?.let{minute[it.minuteOfDay]}
            val overlaps=latestEnd?.takeIf{it.toUs>c.fromUs}
            val ambiguous=fingerprint ?: overlaps ?: minutePrior ?: visualPriorId?.let{id->retained[id]}
            if(ambiguous!=null)out+=Decision(c.id,Action.KEEP_AMBIGUOUS,ambiguous.id,"possible overlap/clock/content match, insufficient proof or conflicting evidence")
            else out+=Decision(c.id,Action.KEEP,null,"no verified duplicate evidence")
            retained[c.id]=c
            if(c.sourceVerified)intervals.putIfAbsent(c.fromUs to c.toUs,c)
            if(robust(c))fingerprints.putIfAbsent(content(c),c)
            c.clock?.let{minute.putIfAbsent(it.minuteOfDay,c)}
            c.anchors.forEach{visualFirst.putIfAbsent(it.visual,c)}
            if(latestEnd==null||c.toUs>latestEnd.toUs)latestEnd=c
        }
        return out
    }
}
