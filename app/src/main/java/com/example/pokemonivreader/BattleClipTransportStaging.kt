package com.example.pokemonivreader

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Private evidence staging, never a product save or upload. Native clock remains unverified. */
internal object BattleClipTransportStaging {
    data class Track(val mime: String, val count: Long, val digest: String)
    data class Tracks(val video: Track, val audio: Track?)
    interface Media {
        suspend fun sourceSha(): String
        suspend fun expected(part: BattleClipTransportPlan.Part): Tracks
        suspend fun mux(part: BattleClipTransportPlan.Part, target: File)
        suspend fun inspect(target: File): Tracks
    }
    data class Pending(val directory: File, val receipt: File) {
        val nativeClockVerified: Boolean get() = false
        val eligibleForFormalResult: Boolean get() = false
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    private suspend fun hash(file: File): String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { data ->
            val block=ByteArray(1024*1024)
            while(true) {
                currentCoroutineContext().ensureActive()
                val n=data.read(block)
                if(n<0)break
                digest.update(block,0,n)
            }
        }
        return hex(digest.digest())
    }
    private fun validate(p: BattleClipTransportPlan.Plan) {
        require(p.parts.isNotEmpty() && p.cap in 1..BattleClipTransportPlan.MAX_BYTES && p.source.indexComplete)
        val s=p.source
        val clip=s.clip
        val score=BattleClipTransportPlan.Range(clip.requestedStartUs,clip.requestedEndUs)
        require(score.from>=clip.startUs && score.to<=clip.endUs)
        var cursor=clip.startUs
        var video=0L
        var audio=0L
        p.parts.forEachIndexed { index, part ->
            require(part.index==index && part.matchId==s.matchId && part.parentSha==s.parentSha)
            require(part.media.from==cursor && part.media.to<=clip.endUs && part.score==part.media.intersection(score))
            require(part.estimatedBytes in 1..p.cap && part.videoCount>0 && part.audioCount>=0)
            video=Math.addExact(video,part.videoCount)
            audio=Math.addExact(audio,part.audioCount)
            cursor=part.media.to
        }
        require(cursor==clip.endUs && video==s.videoCount && audio==s.audioCount)
    }
    /** Use an app-private root; no MediaStore or existing user output. Atomic same-directory rename is last. */
    suspend fun stage(root: File, plan: BattleClipTransportPlan.Plan, backend: Media): Pending {
        validate(plan)
        require(backend.sourceSha()==plan.source.parentSha)
        require(root.isDirectory || root.mkdirs())
        val id=UUID.randomUUID().toString()
        val partial=File(root,".pending-$id")
        val sealed=File(root,"native-pending-$id")
        check(partial.mkdir())
        var committed=false
        try {
            val measured=mutableListOf<BattleClipTransportPlan.Measured>()
            val evidence=mutableListOf<String>()
            for(part in plan.parts) {
                currentCoroutineContext().ensureActive()
                val target=File(partial,"part-%04d.mp4".format(part.index))
                check(!target.exists())
                val source=backend.expected(part)
                require(source.video.count==part.videoCount && (source.audio?.count?:0)==part.audioCount)
                backend.mux(part,target)
                require(target.isFile && target.length() in 1..plan.cap)
                val readBack=backend.inspect(target)
                require(readBack==source) { "Sample bytes or normalized microsecond clock mismatch" }
                val digest=hash(target)
                measured += BattleClipTransportPlan.Measured(part.index,part.matchId,part.parentSha,digest,target.length(),true)
                val score=part.score?.let{"${it.from},${it.to}"}?:"context"
                evidence += listOf(part.index, target.name, target.length(), digest,
                    "${part.media.from},${part.media.to}", score, source.video.mime,source.video.count,source.video.digest,
                    source.audio?.mime?:"none", source.audio?.count?:0,source.audio?.digest?:"none").joinToString("\t")
            }
            BattleClipTransportPlan.validateMeasured(plan,measured)
            // Protect against source changes and accidental child changes while staging.
            require(backend.sourceSha()==plan.source.parentSha)
            for(m in measured) {
                val f=File(partial,"part-%04d.mp4".format(m.index))
                require(f.length()==m.actualBytes && hash(f)==m.childSha)
            }
            val text=buildString {
                append("transport-staging-v1\nstate=NATIVE_CLOCK_PENDING\neligibleForFormalResult=false\n")
                append("matchIdUtf8Hex=").append(hex(plan.source.matchId.toByteArray(Charsets.UTF_8))).append('\n')
                append("parentSha=").append(plan.source.parentSha).append('\n')
                append("cap=").append(plan.cap).append('\n')
                append("parts=").append(evidence.size).append('\n')
                evidence.forEach{append(it).append('\n')}
            }
            val receipt=File(partial,"native-pending-receipt.tsv")
            FileOutputStream(receipt).use{it.write(text.toByteArray(Charsets.UTF_8));it.fd.sync()}
            currentCoroutineContext().ensureActive()
            check(!sealed.exists() && partial.renameTo(sealed))
            committed=true
            return Pending(sealed,File(sealed,receipt.name))
        } finally {
            if(!committed) partial.deleteRecursively()
        }
    }
}
