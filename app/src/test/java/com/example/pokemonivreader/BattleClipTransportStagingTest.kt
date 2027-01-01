package com.example.pokemonivreader

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import com.example.pokemonivreader.BattleClipTransportPlan.Source
import com.example.pokemonivreader.BattleClipTransportPlan.Gop
import com.example.pokemonivreader.BattleClipTransportPlan.Range

class BattleClipTransportStagingTest {
    val sha="a".repeat(64)
    private val source=Source("synthetic",sha,BattleClipPlan(1,19,0,20),true,4,4)
    private val plan=BattleClipTransportPlan.plan(source,listOf(Gop(Range(0,10),40,2,2,true,true),Gop(Range(10,20),40,2,2,true,true)),10,50)
    private class Fake(val sha:String,val failure:String=""):BattleClipTransportStaging.Media{
        var reads=0
        var i=0
        val tr=BattleClipTransportStaging.Tracks(BattleClipTransportStaging.Track("video/mock",2,"v"),BattleClipTransportStaging.Track("audio/mock",2,"a"))
        override suspend fun sourceSha():String {reads++;return if(failure=="source"&&reads>1)"b".repeat(64) else sha}
        override suspend fun expected(part:BattleClipTransportPlan.Part)=tr
        override suspend fun mux(part:BattleClipTransportPlan.Part,target:File) {
            i++
            target.writeBytes(ByteArray(if(failure=="cap")51 else 4){i.toByte()})
            if(failure=="fail"&&i==2)error("injected")
            if(failure=="cancel"&&i==2)throw CancellationException("injected")
        }
        override suspend fun inspect(target:File)=if(failure=="payload"&&i==2)tr.copy(video=tr.video.copy(digest="different")) else tr
    }
    @Test fun nativePendingOnlyAndReceiptLast()=runBlocking {
        val root=Files.createTempDirectory("transport-staging-test").toFile()
        try {
            val r=BattleClipTransportStaging.stage(root,plan,Fake(sha))
            assertFalse(r.eligibleForFormalResult);assertFalse(r.nativeClockVerified)
            assertEquals(listOf(r.directory.name),root.list()!!.toList())
            assertTrue(r.receipt.readText().contains("NATIVE_CLOCK_PENDING"))
            assertEquals(3,r.directory.list()!!.size)
        } finally {root.deleteRecursively()}
    }
    @Test fun failureLeavesNothingVisibleAndProtectsExisting()=runBlocking {
        for(failure in listOf("fail","cancel","cap","payload","source")) {
            val root=Files.createTempDirectory("transport-staging-test").toFile()
            try {
                val existing=File(root,"existing");existing.writeText("unchanged")
                try { BattleClipTransportStaging.stage(root,plan,Fake(sha,failure));fail(failure) }
                catch(e:Exception) { assertEquals(failure,listOf("existing"),root.list()!!.toList());assertEquals("unchanged",existing.readText()) }
            } finally {root.deleteRecursively()}
        }
    }
}
