package com.example.pokemonivreader

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Name planning only. Does not concatenate media, generate match identities,
 * write files, change metadata, or bypass an existing save receipt.
 */
internal object BattleOutputNameCandidate {
    private val jst=ZoneId.of("Asia/Tokyo")
    private val dayFormat=DateTimeFormatter.ofPattern("uuuuMMdd")
    private const val MAX_FINAL_UTF8=220
    private const val MAX_COMPONENT_UTF8=180
    private val forbidden= setOf('/'.code,'\\'.code,':'.code,'*'.code,'?'.code,'"'.code,'<'.code,'>'.code,'|'.code,
        0xff0f,0xff3c,0x2215,0x2044,0xff1a,0xff1f,0xff0a,0xff02,0xff1c,0xff1e,0xff5c)
    enum class TimeEvidenceKind {
        VERIFIED_ORIGINAL_SAVE, ORIGINAL_FILENAME_SUGGESTION, MEDIASTORE_ADDED_SUGGESTION,
        MODIFIED_SUGGESTION, CAPTURE_START_SUGGESTION, CLOUD_CREATED_SUGGESTION, CURRENT_TIME_NOT_ALLOWED
    }
    data class TimeEvidence(val instant:Instant,val kind:TimeEvidenceKind)
    sealed interface TimeDecision {
        data class Known(val day:LocalDate,val hour:Int):TimeDecision{
            init{require(day.year in 1900..2200 && hour in 0..23)}
        }
        data object ExplicitUnknown:TimeDecision
        data object NeedsChoice:TimeDecision
    }
    /** Only an independently established source-save timestamp can become
     * automatic. Current clock and copied-row DATE_ADDED are never proof. */
    fun sourceTime(evidence:List<TimeEvidence>,confirmed:TimeDecision?=null):TimeDecision {
        if(confirmed!=null && confirmed!=TimeDecision.NeedsChoice)return confirmed
        val verified=evidence.filter{it.kind==TimeEvidenceKind.VERIFIED_ORIGINAL_SAVE}.mapNotNull{
            runCatching{val t=it.instant.atZone(jst);TimeDecision.Known(t.toLocalDate(),t.hour)}.getOrNull()
        }.distinct()
        return verified.singleOrNull() ?: TimeDecision.NeedsChoice
    }
    /** The familiar original screen-YYYYMMDD-HHMMSS file name is only a
     * timestamp suggestion. It might record capture start or have been copied. */
    fun suggestScreenFilename(displayName:String):TimeEvidence? {
        val m=Regex("^screen-([0-9]{8})-([0-9]{6})(?:\\.mp4)?$",RegexOption.IGNORE_CASE).matchEntire(displayName)?:return null
        return runCatching {
            val fmt=DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withResolverStyle(java.time.format.ResolverStyle.STRICT)
            val local=java.time.LocalDateTime.parse(m.groupValues[1]+m.groupValues[2],fmt)
            require(local.year in 1900..2200)
            TimeEvidence(local.atZone(jst).toInstant(),TimeEvidenceKind.ORIGINAL_FILENAME_SUGGESTION)
        }.getOrNull()
    }
    private fun suggestInstant(instant:Instant,kind:TimeEvidenceKind):TimeEvidence? =
        runCatching { require(instant.atZone(jst).year in 1900..2200);TimeEvidence(instant,kind) }.getOrNull()
    // Android DATE_TAKEN is milliseconds, DATE_ADDED is seconds; neither
    // column proves the original recording's save event after copy/import.
    fun mediaStoreDateTaken(epochMillis:Long):TimeEvidence? =
        if(epochMillis<=0) null else suggestInstant(Instant.ofEpochMilli(epochMillis),TimeEvidenceKind.CAPTURE_START_SUGGESTION)
    fun mediaStoreDateAdded(epochSeconds:Long):TimeEvidence? =
        if(epochSeconds<=0) null else runCatching { suggestInstant(Instant.ofEpochSecond(epochSeconds),TimeEvidenceKind.MEDIASTORE_ADDED_SUGGESTION) }.getOrNull()
    fun driveCreatedTime(instant:Instant):TimeEvidence? =
        suggestInstant(instant,TimeEvidenceKind.CLOUD_CREATED_SUGGESTION)
    enum class Mode { TOURNAMENT, SCRIM, GBL, UNCLASSIFIED }
    sealed interface Field {
        data class Known(val text:String):Field
        data object ExplicitUnknown:Field
        data object NeedsChoice:Field
    }
    /** Group key enters only from independently verified identity or explicit
     * user grouping. A shared OCR display string is not a trainer identity. */
    data class Match(val id:String,val opponent:Field,val confirmedGroupKey:String?=null) {
        init{require(id.isNotBlank() && (confirmedGroupKey==null || confirmedGroupKey.isNotBlank()))}
    }
    enum class OutputKind(val extension:String) { VIDEO("mp4"), REVIEW("json"), PARTIAL_REVIEW("json") }
    data class Request(
        val sourceTime:TimeDecision,val mode:Mode?,val tournament:Field=Field.NeedsChoice,
        val matches:List<Match>,val output:OutputKind,
        // True only when a real single output contains these actual matches and
        // user has explicitly chosen to include every name in one filename.
        val allowMixedNamedBundle:Boolean=false,
        val containsPartial:Boolean=false,
    ){
        init{require(matches.isNotEmpty()&&matches.map{it.id}.distinct().size==matches.size)}
    }
    data class Component(val original:String,val safe:String,val changed:Boolean)
    sealed interface Result {
        data class Ready(val stem:String,val extension:String,val changedComponents:List<Component>):Result
        data class NeedsChoice(val reason:String):Result
        data class SplitRequired(val groups:List<List<String>>):Result
    }
    private fun clean(raw:String):Component? {
        // NFC preserves case and existing script. Replace unsafe code points;
        // never silently truncate or normalize a trainer into another identity.
        val n=Normalizer.normalize(raw,Normalizer.Form.NFC)
        val out=StringBuilder()
        n.codePoints().forEach{cp->
            val type=Character.getType(cp)
            val unsafe=cp in forbidden || Character.isISOControl(cp) ||
                type==Character.FORMAT.toInt() || type==Character.SURROGATE.toInt() ||
                (cp and 0xffff) in 0xfffe..0xffff || cp in 0xfdd0..0xfdef
            if(unsafe)out.append('_')
            else if(Character.isWhitespace(cp)||Character.isSpaceChar(cp))out.append(' ')
            else out.appendCodePoint(cp)
        }
        val safe=out.toString().replace(Regex(" +")," ").trim().trim('.',' ').trim()
        if(safe.isEmpty() || safe.all{it=='_'||it=='.'||it==' '})return null
        if(safe.toByteArray(Charsets.UTF_8).size>MAX_COMPONENT_UTF8)return null
        return Component(raw,safe,raw!=safe)
    }
    private fun timeText(t:TimeDecision)=when(t){
        is TimeDecision.Known -> t.day.format(dayFormat)+"_"+String.format(Locale.ROOT,"%02d時",t.hour)
        TimeDecision.ExplicitUnknown -> "保存日時未確認"
        TimeDecision.NeedsChoice -> null
    }
    private fun groups(matches:List<Match>):List<List<Match>> {
        // Unknown/unverified groups never coalesce just by display name.
        return matches.groupBy {
            if(it.confirmedGroupKey==null) "row:"+it.id else "group:"+it.confirmedGroupKey
        }.values.toList()
    }
    fun plan(r:Request):Result {
        val time=timeText(r.sourceTime) ?: return Result.NeedsChoice("元録画の保存日時を確認")
        val mode=r.mode ?: return Result.NeedsChoice("大会・scrim・gbl・未分類を選択")
        val changed=mutableListOf<Component>()
        fun field(f:Field,unknown:String):String? =when(f){
            is Field.Known -> clean(f.text)?.also{if(it.changed)changed+=it}?.safe
            Field.ExplicitUnknown -> unknown
            Field.NeedsChoice -> null
        }
        val contest=when(mode){
            Mode.TOURNAMENT -> field(r.tournament,"大会名未確認") ?: return Result.NeedsChoice("大会名を確認または明示未確認")
            Mode.SCRIM -> "scrim"
            Mode.GBL -> "gbl"
            Mode.UNCLASSIFIED -> "未分類"
        }
        val components=mutableListOf(time,contest)
        val multi=r.matches.size>1
        if(mode==Mode.GBL && multi){
            // Only for an actual single multi-match file, not the batch count.
            components+="${r.matches.size}試合"
        }else{
            val buckets=groups(r.matches)
            if(multi&&buckets.size>1&&!r.allowMixedNamedBundle)
                return Result.SplitRequired(buckets.map{g->g.map{it.id}})
            val names=mutableListOf<String>()
            for(bucket in buckets){
                // A verified/manual group with inconsistent names requires
                // a correction, not silently choosing one observed label.
                val rawFields=bucket.map{it.opponent}.distinct()
                if(rawFields.size!=1)return Result.NeedsChoice("同一グループの相手名を確認")
                val name=field(rawFields.single(),"相手未確認")
                    ?: return Result.NeedsChoice("相手名を確認または明示未確認")
                names+=name
            }
            components+=names.joinToString("＋") // every group's name retained
            if(multi)components+="${r.matches.size}試合"
        }
        if(r.output==OutputKind.PARTIAL_REVIEW||r.containsPartial)components+="部分"
        if(r.output!=OutputKind.VIDEO)components+="分析"
        val stem=components.joinToString("_")
        // Preserve the 128-bit suffix and staging room. Refuse length instead
        // of silently shortening required tournament/opponent labels.
        if((stem+"~"+UUID(0,0).toString()+"."+r.output.extension).toByteArray(Charsets.UTF_8).size>MAX_FINAL_UTF8)
            return Result.NeedsChoice("ファイル名が長すぎます。名前を省略せず別出力、または本人指定の短い表記を選択")
        return Result.Ready(stem,r.output.extension,changed.toList())
    }
    data class Allocated(val finalName:String,val pendingName:String?)
    fun allocate(ready:Result.Ready,nonce:UUID,previewApproved:Boolean):Allocated {
        require(previewApproved) { "Confirm the naming preview before allocating" }
        val name=ready.stem+"~"+nonce.toString()+"."+ready.extension
        require(isGeneratedName(name,ready.extension))
        return Allocated(name,if(ready.extension=="json")name.removeSuffix(".json")+".pending.json" else null)
    }
    fun isGeneratedName(name:String,extension:String):Boolean {
        if(extension !in setOf("mp4","json") || name.toByteArray(Charsets.UTF_8).size>MAX_FINAL_UTF8 ||
            name.startsWith('.')||!name.endsWith(".$extension")||name.contains('\n')||name.contains('\r'))return false
        val match=Regex("^(.+)~([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.$extension$").matchEntire(name)?:return false
        val stem=match.groupValues[1]
        // Shape validation in addition to exact local receipt/parent/bytes
        // proof; this alone never authorizes opening an arbitrary file.
        val prefix=Regex("^([0-9]{8})_([01][0-9]|2[0-3])時_.+").matchEntire(stem)
        val validTime=stem.startsWith("保存日時未確認_")||prefix?.let{
            runCatching { LocalDate.parse(it.groupValues[1],dayFormat.withResolverStyle(java.time.format.ResolverStyle.STRICT)) }.getOrNull()?.year?.let{y->y in 1900..2200}==true
        }==true
        return validTime && stem.codePoints().noneMatch{cp->cp in forbidden||Character.isISOControl(cp)||
            Character.getType(cp)==Character.FORMAT.toInt()||Character.getType(cp)==Character.SURROGATE.toInt()||
            (cp and 0xffff) in 0xfffe..0xffff||cp in 0xfdd0..0xfdef}
    }
    // Preserve old UUID receipt compatibility; only an internal exact
    // receipt plus provider/parent/content readback may use this validator.
    fun isReviewReceiptName(name:String):Boolean =
        name.matches(Regex("GO-battle-(?:partial-)?review-[0-9a-f-]{36}\\.json")) || isGeneratedName(name,"json")
    fun approvedReady(value:Allocated,extension:String):Result.Ready? =
        if(!isGeneratedName(value.finalName,extension))null else
            Result.Ready(value.finalName.substringBeforeLast('~'),extension,emptyList())
    fun samePreview(value:Allocated,ready:Result.Ready):Boolean =
        approvedReady(value,ready.extension)?.stem==ready.stem
    /** Simulation of an in-process reservation. Actual provider creation and
     * durable intent must be performed by the existing exporter. */
    internal class Reservation {
        private val pending=mutableSetOf<String>()
        private fun collisionKey(name:String)=Normalizer.normalize(name,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        @Synchronized fun claim(ready:Result.Ready,knownNames:Set<String>,previewApproved:Boolean,nonce:()->UUID):Allocated? {
            val occupied=knownNames.map(::collisionKey).toSet()
            repeat(4){
                val proposed=allocate(ready,nonce(),previewApproved)
                val keys=listOfNotNull(proposed.finalName,proposed.pendingName).map(::collisionKey)
                if(keys.none{it in pending||it in occupied}){
                    pending.addAll(keys);return proposed
                }
            }
            return null // no unsafe overwrite or blind repeat
        }
    }
}
