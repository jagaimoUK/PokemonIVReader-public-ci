package com.example.pokemonivreader

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Android media adapter. Only app-private staged files; normal MediaStore export is unchanged. */
internal class BattleClipTransportMedia(
    private val context: Context, private val source: Uri, private val rotation: Int,
) : BattleClipTransportStaging.Media {
    init { require(source.scheme=="content");require(rotation in listOf(0,90,180,270)) }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private suspend fun <T> extractor(file:File?, block:suspend (MediaExtractor)->T):T {
        val e=MediaExtractor()
        try {
            if(file==null)e.setDataSource(context,source,emptyMap()) else e.setDataSource(file.absolutePath)
            return block(e)
        } finally { e.release() }
    }
    private data class Format(val video:MediaFormat,val audio:MediaFormat?)
    private fun formats(e:MediaExtractor):Format {
        val v=mutableListOf<MediaFormat>();val a=mutableListOf<MediaFormat>()
        for(i in 0 until e.trackCount) {
            val f=e.getTrackFormat(i);val mime=requireNotNull(f.getString(MediaFormat.KEY_MIME))
            when {mime.startsWith("video/")->v+=f;mime.startsWith("audio/")->a+=f;else->error("Unsupported track")}
        }
        require(v.size==1 && a.size<=1)
        return Format(v.single(),a.singleOrNull())
    }
    override suspend fun sourceSha():String {
        val md=MessageDigest.getInstance("SHA-256")
        requireNotNull(context.contentResolver.openInputStream(source)).use{stream->
            val b=ByteArray(1024*1024)
            while(true){currentCoroutineContext().ensureActive();val n=stream.read(b);if(n<0)break;md.update(b,0,n)}
        }
        return hex(md.digest())
    }
    private suspend fun scan(file:File?, part:BattleClipTransportPlan.Part?, video:Boolean,
        output:((ByteBuffer,MediaCodec.BufferInfo)->Unit)?=null):BattleClipTransportStaging.Track =
        extractor(file) { input ->
            val prefix=if(video)"video/" else "audio/"
            val idx=(0 until input.trackCount).single{input.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix)==true}
            val mime=requireNotNull(input.getTrackFormat(idx).getString(MediaFormat.KEY_MIME))
            input.selectTrack(idx)
            val start=part?.media?.from?:0L
            val end=part?.media?.to?:Long.MAX_VALUE
            if(part!=null)input.seekTo(start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val digest=MessageDigest.getInstance("SHA-256")
            var data=ByteBuffer.allocateDirect(256*1024)
            var previous=-1L
            var count=0L
            while(input.sampleTrackIndex!=-1) {
                currentCoroutineContext().ensureActive()
                val time=input.sampleTime;val flags=input.sampleFlags
                require(time>=0)
                if(time>=end)break
                if(time>=start) {
                    // Out-of-order PTS (B-frame/open-GOP risk) is unsupported, never guessed.
                    require(time>previous)
                    val sync=flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0
                    if(video && count==0L)require(sync && time==start)
                    require(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                    val size=input.sampleSize
                    require(size in 1..(32L*1024*1024))
                    if(data.capacity()<size)data=ByteBuffer.allocateDirect(size.toInt())
                    data.clear()
                    val read=input.readSampleData(data,0)
                    require(read.toLong()==size)
                    data.position(0);data.limit(read)
                    val pts=time-start
                    val key=if(video&&sync)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    val header=ByteBuffer.allocate(16).putLong(pts).putInt(read).putInt(key).array()
                    digest.update(header);digest.update(data.duplicate())
                    if(output!=null) {
                        val info=MediaCodec.BufferInfo()
                        info.set(0,read,pts,key)
                        output(data,info)
                    }
                    previous=time
                    count++
                }
                if(!input.advance())break
            }
            require(count>0)
            BattleClipTransportStaging.Track(mime,count,hex(digest.digest()))
        }
    override suspend fun expected(part:BattleClipTransportPlan.Part):BattleClipTransportStaging.Tracks {
        val f=extractor(null){formats(it)}
        return BattleClipTransportStaging.Tracks(scan(null,part,true),f.audio?.let{scan(null,part,false)})
    }
    override suspend fun mux(part:BattleClipTransportPlan.Part,target:File) {
        require(!target.exists())
        val f=extractor(null){formats(it)}
        val mux=MediaMuxer(target.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            mux.setOrientationHint(rotation)
            val v=mux.addTrack(f.video)
            val a=f.audio?.let{mux.addTrack(it)}
            mux.start()
            scan(null,part,true){data,info->mux.writeSampleData(v,data,info)}
            if(a!=null)scan(null,part,false){data,info->mux.writeSampleData(a,data,info)}
            mux.stop()
        } finally {mux.release()}
    }
    override suspend fun inspect(target:File):BattleClipTransportStaging.Tracks {
        val f=extractor(target){formats(it)}
        return BattleClipTransportStaging.Tracks(scan(target,null,true),f.audio?.let{scan(target,null,false)})
    }
}

/** Future explicit internal transfer entry. Never called by the current "別保存" path. */
internal suspend fun stageRecordingTransport(
    context:Context, source:Uri, info:BattleClipSource, plan:BattleClipTransportPlan.Plan,
):BattleClipTransportStaging.Pending = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    require(plan.source.clip.endUs<=info.durationUs)
    require((plan.source.audioCount>0)==info.hasAudio)
    BattleClipTransportStaging.stage(File(context.filesDir,"recording-transport"),
        plan,BattleClipTransportMedia(context,source,info.rotation))
}
