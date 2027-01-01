package com.example.pokemonivreader

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Private, versioned descriptor: never writes URI/name/token; user reselects original after OS death. */
internal object BattleBackgroundRecovery {
    data class Record(val id:String,val mode:String,val sha:String,val durationMs:Long,val fromUs:Long?,val toUs:Long?,val partial:String?,val detected:Boolean=false,val state:String="running", val result:ByteArray?=null,val exportMayHaveOccurred:Boolean=false)
    private const val MAX_BYTES=512*1024
    private const val ANALYSIS_VERSION=1
    private fun file(context:Context)=AtomicFile(File(context.noBackupFilesDir,"battle-background-work-v1.json"))
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun valid(r:Record):Boolean = r.id.matches(Regex("[a-f0-9-]{36}")) && r.mode in listOf("SCAN","ANALYZE") && r.sha.matches(Regex("[a-f0-9]{64}")) && r.durationMs in 1L..(Long.MAX_VALUE/1000L-1L) && r.state in listOf("running","complete") &&
        (if(r.mode=="SCAN") r.fromUs==null&&r.toUs==null&&r.partial==null&&r.result==null&&!r.detected&&!r.exportMayHaveOccurred else r.fromUs!=null&&r.toUs!=null&&r.fromUs>=0&&r.fromUs<r.toUs&&r.toUs<=r.durationMs*1000L+999L&&
            (r.partial==null||BattlePartialReviewEnvelope.EndKind.entries.any{it.name==r.partial})&&!(r.detected&&r.partial!=null)&&((r.state=="complete")== (r.result!=null))&&(r.result?.size?:0)<=240_000&&(!r.exportMayHaveOccurred||r.state=="complete"))
    fun read(context:Context):Record?=try{
        val bytes=file(context).openRead().use{input->val out=java.io.ByteArrayOutputStream();val b=ByteArray(8192);while(true){val n=input.read(b);if(n<0)break;require(out.size()+n<=MAX_BYTES);out.write(b,0,n)};out.toByteArray()}
        val j=JSONObject(bytes.toString(Charsets.UTF_8));require(j.getInt("version")==1&&j.getInt("detector_version")==BattleScanCheckpoint.DETECTOR_VERSION&&j.getInt("analysis_version")==ANALYSIS_VERSION)
        val result=if(j.isNull("result"))null else Base64.decode(j.getString("result"),Base64.NO_WRAP)
        require(if(result==null)j.isNull("result_sha256") else digest(result)==j.getString("result_sha256"))
        val r=Record(j.getString("id"),j.getString("mode"),j.getString("source_sha256"),j.getLong("duration_ms"),if(j.isNull("from_us"))null else j.getLong("from_us"),if(j.isNull("to_us"))null else j.getLong("to_us"),if(j.isNull("partial"))null else j.getString("partial"),j.getBoolean("detected"),j.getString("state"),result,j.getBoolean("export_may_have_occurred"))
        r.takeIf(::valid)
    }catch(_:Exception){null}
    fun write(context:Context,r:Record):Boolean {
        if(!valid(r))return false
        val atomic=file(context);var out:java.io.FileOutputStream?=null
        return try{
            val j=JSONObject().apply{put("version",1);put("detector_version",BattleScanCheckpoint.DETECTOR_VERSION);put("analysis_version",ANALYSIS_VERSION);put("id",r.id);put("mode",r.mode);put("source_sha256",r.sha);put("duration_ms",r.durationMs);put("from_us",r.fromUs?:JSONObject.NULL);put("to_us",r.toUs?:JSONObject.NULL);put("partial",r.partial?:JSONObject.NULL);put("detected",r.detected);put("export_may_have_occurred",r.exportMayHaveOccurred);put("state",r.state);put("result",r.result?.let{Base64.encodeToString(it,Base64.NO_WRAP)}?:JSONObject.NULL);put("result_sha256",r.result?.let(::digest)?:JSONObject.NULL)}
            val bytes=j.toString().toByteArray(Charsets.UTF_8);require(bytes.size<=MAX_BYTES)
            out=atomic.startWrite();out.write(bytes);atomic.finishWrite(out);true
        }catch(_:Exception){out?.let{runCatching{atomic.failWrite(it)}};false}
    }
    fun assetMatches(asset:String,sha:String):Boolean = try {
        fun hex(s:String)=s.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
        BattleRecordingReview.asset(hex(asset.take(32)),hex(sha))==asset
    }catch(_:Exception){false}
    fun exists(context:Context)=file(context).baseFile.exists() || File(context.noBackupFilesDir,"battle-background-work-v1.json.bak").exists()
    fun clear(context:Context){file(context).delete()}
    fun restoreReview(r:Record):BattleRecordingReview {
        require(r.state=="complete"&&r.mode=="ANALYZE")
        val exact=JSONObject(checkNotNull(r.result).toString(Charsets.UTF_8))
        val partial=r.partial!=null
        val doc=if(partial){require(exact.getString("schema")=="battle_video_partial_review_v1");exact.getJSONObject("observation")}else exact
        require(doc.getString("schema")=="battle_video_review_v2")
        val clock=doc.getJSONArray("clock");require(clock.getInt(0)==1&&clock.getInt(1)==1_000_000)
        val start=clock.getLong(3);val stream=doc.getJSONObject("stream");val end=stream.getLong("end_us")
        require(start==r.fromUs&&end==r.toUs&&(stream.getString("boundary")=="auto")==r.detected)
        val pts=doc.getJSONArray("points");val points=(0 until pts.length()).map { i ->
            val p=pts.getJSONArray(i);require(p.length()==8)
            fun v(k:Int):Int?=if(p.isNull(k))null else p.getInt(k)
            val quality=p.getString(7);require(quality in listOf("gap","partial","ok"))
            require(p.getLong(1)==clock.getLong(2)+start+p.getLong(2))
            BattleRecordingPoint(p.getInt(0),start+p.getLong(2),if(quality=="gap")null else BattleHudReading(v(3),v(4),v(5),v(6)))
        }
        val restored=BattleRecordingReview(doc.getString("asset"),start,end,stream.getString("boundary")=="auto",points,clock.getLong(2))
        require(assetMatches(restored.asset,r.sha))
        // Exact local serialization must match, including the partial outer envelope.
        val inner=restored.toJson();val bytes=if(!partial)inner.toByteArray(Charsets.UTF_8) else BattlePartialReviewEnvelope.wrap(inner,BattlePartialReviewEnvelope.EndKind.valueOf(checkNotNull(r.partial)))
        require(bytes.contentEquals(checkNotNull(r.result)));return restored
    }
}
