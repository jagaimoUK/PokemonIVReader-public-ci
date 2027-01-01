package com.example.pokemonivreader

import java.text.Normalizer

/** Display-only candidate grouping; never creates tournament records or identifies a person. */
internal object BattleTrainerSaveList {
    enum class Kind { COMPLETE, PARTIAL, RESULT_ONLY }
    enum class Duplicate { KEEP, AMBIGUOUS, CONFIRMED_SKIP }
    enum class NameZone { VERIFIED_OPPONENT_TRAINER_INTRO, OTHER_OR_UNKNOWN }
    data class NameObservation(val text:String,val nativePtsUs:Long,val zone:NameZone,val verifiedFrame:Boolean)
    data class Candidate(val id:String,val sourceSha:String,val fromUs:Long,val toUs:Long,val kind:Kind,
        val names:List<NameObservation>,val duplicate:Duplicate=Duplicate.KEEP,val priorId:String?=null,
        val verifiedTrainerId:String?=null)
    data class Row(val id:String,val sourceSha:String,val fromUs:Long,val toUs:Long,val kind:Kind,val duplicatePending:Boolean,
        val displayName:String?,val identityVerified:Boolean)
    data class Group(val displayName:String,val sameDisplayNameOnly:Boolean,val unknown:Boolean,val rows:List<Row>) {
        val complete: Int get()=rows.count{it.kind==Kind.COMPLETE}
        val partial: Int get()=rows.count{it.kind==Kind.PARTIAL}
        val resultOnly: Int get()=rows.count{it.kind==Kind.RESULT_ONLY}
        val count: Int get()=complete+partial
        val duplicatePending: Int get()=rows.count{it.duplicatePending}
    }
    data class Exclusion(val candidateId:String,val retainedCandidateId:String)
    data class ListResult(val groups:List<Group>,val excluded:List<Exclusion>) {
        val count: Int get()=groups.sumOf{it.count}
        val totalRows: Int get()=groups.sumOf{it.rows.size}
    }
    private val hash=Regex("[a-f0-9]{64}")
    // Trim boundary whitespace only; no fuzzy/case-fold/transliteration guesses.
    private fun clean(s:String):String? {
        val name=Normalizer.normalize(s.trim(),Normalizer.Form.NFC)
        if(name.isEmpty() || name.length>64 || name.any{it.isISOControl()} ||
            name=="不明" || name=="トレーナー不明")return null
        return name
    }
    /** At least two distinct verified native frame observations in the opponent-trainer ROI.
     * Any conflicting accepted spelling leaves UNKNOWN rather than a guessed closest name. */
    private fun display(c:Candidate):String? {
        val trusted=c.names.filter{it.verifiedFrame&&it.zone==NameZone.VERIFIED_OPPONENT_TRAINER_INTRO&&it.nativePtsUs in c.fromUs until c.toUs}
        val valid=trusted.mapNotNull{obs->clean(obs.text)?.let{it to obs.nativePtsUs}}
        val names=valid.map{it.first}.distinct()
        if(names.size!=1 || valid.map{it.second}.distinct().size<2)return null
        // Same timestamp duplicated by decoder cannot provide independent corroboration.
        return names.single()
    }
    private data class Key(val sourceSha:String,val displayName:String?,val verifiedId:String?)
    /** Invocation must be per one original recording. confirmedSkip only from independently validated dedup gate. */
    fun build(candidates:List<Candidate>):ListResult {
        require(candidates.map{it.id}.distinct().size==candidates.size)
        require(candidates.map{it.sourceSha}.distinct().size<=1)
        val groups=linkedMapOf<Key,MutableList<Row>>()
        val retained=mutableMapOf<String,Candidate>()
        val excluded=mutableListOf<Exclusion>()
        val ordered=candidates.sortedWith(compareBy<Candidate>{it.fromUs}.thenBy{it.toUs})
        for(c in ordered) {
            require(c.id.isNotBlank() && hash.matches(c.sourceSha) && c.fromUs>=0 && c.toUs>c.fromUs)
            if(c.duplicate==Duplicate.CONFIRMED_SKIP) {
                val prior=retained[c.priorId]
                // No missing prior, forward reference, chained skip or cross-recording skip.
                require(prior!=null&&prior.sourceSha==c.sourceSha&&prior.fromUs<=c.fromUs)
                excluded+=Exclusion(c.id,prior.id)
                continue
            }
            val name=display(c)
            val id=c.verifiedTrainerId?.takeIf{name!=null&&it.isNotBlank()}
            // Same exact OCR display label is a presentation group only, unless upstream verified stable ID.
            // No-name rows share one UI section, not a trainer identity; each has independent candidate id.
            val key=Key(c.sourceSha,name,id)
            groups.getOrPut(key){mutableListOf()}+=Row(c.id,c.sourceSha,c.fromUs,c.toUs,c.kind,
                c.duplicate==Duplicate.AMBIGUOUS,name,id!=null)
            retained[c.id]=c
        }
        return ListResult(groups.map{(k,rows)->Group(k.displayName?:"トレーナー不明",
            k.displayName!=null&&k.verifiedId==null,k.displayName==null,rows.toList())},excluded.toList())
    }
}
