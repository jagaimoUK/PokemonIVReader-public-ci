package com.example.pokemonivreader

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Owner-only checkpoint: never store a URI, file name, OCR text or credentials. */
internal object BattleScanCheckpointDisk {
    data class Identity(val dev:Long,val ino:Long,val size:Long,val sec:Long,val nano:Long,val offset:Long,val length:Long)
    data class Binding(val source:BattleScanCheckpoint.Source,val identity:Identity)
    private const val MAX_BYTES=2*1024*1024
    private fun file(context:Context)=AtomicFile(File(context.noBackupFilesDir,"battle-boundary-checkpoint-v5.bin"))
    private fun identity(asset:android.content.res.AssetFileDescriptor):Identity? {
        val stat=Os.fstat(asset.fileDescriptor)
        val length=asset.length
        if(!OsConstants.S_ISREG(stat.st_mode)||length<=0||asset.startOffset !in 0..(stat.st_size-length))return null
        return Identity(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtim.tv_sec,stat.st_mtim.tv_nsec,asset.startOffset,length)
    }
    suspend fun bind(context:Context,uri:Uri,durationMs:Long,progress:suspend(Int)->Unit):Binding? {
        try {
            if(uri.scheme!="content")return null
            val binding=context.contentResolver.openAssetFileDescriptor(uri,"r")?.use { asset ->
                val first=identity(asset)?:return null
                val digest=MessageDigest.getInstance("SHA-256")
                val bytes=ByteArray(128*1024)
                var done=0L;var last=-1
                while(done<first.length){
                    currentCoroutineContext().ensureActive()
                    val n=Os.pread(asset.fileDescriptor,bytes,0,minOf(bytes.size.toLong(),first.length-done).toInt(),first.offset+done)
                    if(n<=0)return null
                    digest.update(bytes,0,n);done+=n
                    val percent=((done.toDouble()/first.length)*100).toInt()
                    if(percent!=last){last=percent;progress(percent)}
                }
                if(identity(asset)!=first)return null
                val hash=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
                Binding(BattleScanCheckpoint.Source(hash,durationMs),first)
            }?:return null
            return binding.takeIf{matches(context,uri,it)}
        } catch(e:CancellationException){throw e}
        catch(_:Exception){return null}
    }
    fun matches(context:Context,uri:Uri,binding:Binding):Boolean =
        try{context.contentResolver.openAssetFileDescriptor(uri,"r")?.use{identity(it)==binding.identity}==true}
        catch(_:Exception){false}

    fun load(context:Context,binding:Binding):BattleScanCheckpoint.State? = try {
        val atomic=file(context)
        atomic.openRead().use{input->
            val chunks=java.io.ByteArrayOutputStream()
            val b=ByteArray(8192)
            while(true){val n=input.read(b);if(n<0)break;if(chunks.size()+n>MAX_BYTES)return null;chunks.write(b,0,n)}
            BattleScanCheckpoint.decode(chunks.toByteArray(),binding.source)
        }
    } catch(_:Exception){null}
    /** AtomicFile preserves the old committed checkpoint if this write fails. */
    fun save(context:Context,binding:Binding,state:BattleScanCheckpoint.State):Boolean {
        val atomic=file(context)
        var out:java.io.FileOutputStream?=null
        return try{
            val bytes=BattleScanCheckpoint.encode(binding.source,state)
            out=atomic.startWrite()
            out.write(bytes)
            atomic.finishWrite(out)
            true
        }catch(_:Exception){
            out?.let{runCatching{atomic.failWrite(it)}}
            false
        }
    }
}
