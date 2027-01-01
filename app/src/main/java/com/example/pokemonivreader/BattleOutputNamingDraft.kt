package com.example.pokemonivreader
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** Source-bound local choices, not a tournament identity or external metadata. */
internal data class BattleOutputNamingDraft(
    val date:String="",val hour:String="",val timeUnknown:Boolean=false,
    val mode:BattleOutputNameCandidate.Mode?=null,val tournament:String="",val tournamentUnknown:Boolean=false,
    val names:Map<String,String> = emptyMap(),val unknownNames:Set<String> = emptySet(),
) {
    data class Target(val id:String,val nameKey:String,val fromUs:Long,val toUs:Long,
                      val kind:BattleOutputNameCandidate.OutputKind,val partial:Boolean=false,
                      val verifiedName:String?=null,val alreadySaved:Boolean=false,
                      val priorApprovedName:BattleOutputNameCandidate.Result.Ready?=null) {
        init { require(id.isNotBlank()&&nameKey.isNotBlank()&&fromUs>=0&&toUs>fromUs) }
    }
    data class Preview(val target:Target,val result:BattleOutputNameCandidate.Result?) {
        val ready get()=result as? BattleOutputNameCandidate.Result.Ready
    }
    fun time():BattleOutputNameCandidate.TimeDecision {
        if(timeUnknown)return BattleOutputNameCandidate.TimeDecision.ExplicitUnknown
        val d=runCatching{LocalDate.parse(date,DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT))}.getOrNull()
        val h=hour.toIntOrNull()
        return if(d!=null&&d.year in 1900..2200&&h!=null&&h in 0..23)BattleOutputNameCandidate.TimeDecision.Known(d,h)
        else BattleOutputNameCandidate.TimeDecision.NeedsChoice
    }
    fun nameFor(t:Target):BattleOutputNameCandidate.Field {
        if(t.nameKey in unknownNames)return BattleOutputNameCandidate.Field.ExplicitUnknown
        val value=(if(names.containsKey(t.nameKey))names[t.nameKey] else t.verifiedName)?.takeIf{it.isNotBlank()}
        return value?.let{BattleOutputNameCandidate.Field.Known(it)} ?: BattleOutputNameCandidate.Field.NeedsChoice
    }
    fun preview(targets:List<Target>):List<Preview> {
        require(targets.map{it.id}.distinct().size==targets.size)
        return targets.map{t->
            if(t.alreadySaved)Preview(t,null)
            else if(t.priorApprovedName!=null)Preview(t,t.priorApprovedName)
            else Preview(t,BattleOutputNameCandidate.plan(BattleOutputNameCandidate.Request(time(),mode,
                if(tournamentUnknown)BattleOutputNameCandidate.Field.ExplicitUnknown
                else if(tournament.isNotBlank())BattleOutputNameCandidate.Field.Known(tournament) else BattleOutputNameCandidate.Field.NeedsChoice,
                listOf(BattleOutputNameCandidate.Match(t.id,nameFor(t))),t.kind,containsPartial=t.partial)))
        }
    }
    fun confirmed(targets:List<Target>):Map<String,BattleOutputNameCandidate.Result.Ready>? {
        val preview=preview(targets)
        if(preview.isEmpty()||preview.any{!it.target.alreadySaved&&it.ready==null})return null
        return preview.mapNotNull{p->p.ready?.let{p.target.id to it}}.toMap()
    }
    companion object {
        fun rangeId(fromUs:Long,toUs:Long)=if(fromUs%1000L==0L&&toUs%1000L==0L)"${fromUs/1000}:${toUs/1000}" else "us:$fromUs:$toUs"
    }
}
