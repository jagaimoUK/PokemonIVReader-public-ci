package com.example.pokemonivreader

import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

/**
 * Opt-in isolated emulator/test application only. Copy the approved synthetic
 * fixture into app/src/androidTest/assets/battle-long-hud-synthetic.mp4 before
 * assembling. Never run against a user's regular installation or real recordings.
 */
@RunWith(AndroidJUnit4::class)
class BattleLongRecordingInstrumentationTest {
    @Test fun nativeLongPortraitSourceAndP0Windows()=runBlocking<Unit> {
        val ins=InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("longFixture")=="true" && Build.VERSION.SDK_INT>=29)
        val context=ins.targetContext;val resolver=context.contentResolver
        val original=ins.context.assets.open("battle-long-hud-synthetic.mp4").use{it.readBytes()}
        fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
        assertEquals("f0b06f9f4de79f14237383735b93acc022481e5ad9b2cf2f67506f8bb1beb0a8",sha(original))
        val input=checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),ContentValues().apply{
            put(MediaStore.Video.Media.DISPLAY_NAME,"LongFixture-"+java.util.UUID.randomUUID()+".mp4")
            put(MediaStore.Video.Media.MIME_TYPE,"video/mp4")
            put(MediaStore.Video.Media.IS_PENDING,1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(input)).use{it.write(original)}
            val info=BattleClipExporter.inspect(context,input)
            assertTrue(info.durationUs in 2_519_000_000L..2_521_000_000L)
            val before=SystemClock.elapsedRealtime()
            // This interval is past the signed Int32 microsecond boundary.
            val start=2_154_000_000L;val end=start+3_000_000L
            val review=withTimeout(120_000){BattleRecordingAnalyzer.analyze(context,input,info,start,end,false){}}
            assertEquals((0L..5L).map{start+it*500_000L},review.points.map{it.ptsUs})
            assertEquals((4308..4313).toList(),review.points.map{it.frame})
            assertTrue(review.toJson().contains("2154000000"))
            val salt=review.asset.take(32).chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            assertEquals(BattleRecordingReview.asset(salt,MessageDigest.getInstance("SHA-256").digest(original)),review.asset)
            val plan=BattleClipExporter.boundaries(context,input,info,start,end)
            val clip=BattleClipExporter.export(context,input,info,plan)
            try{
                assertNotEquals(input,clip)
                assertTrue(BattleClipExporter.inspect(context,clip).durationUs>0)
                assertArrayEquals(original,requireNotNull(resolver.openInputStream(input)).use{it.readBytes()})
            }finally{resolver.delete(clip,null,null)}
            val p0=withTimeout(240_000) {BattleClipScanner.scanWindow(context,input,info.durationUs/1000,
                BattleScanWindowPlanner.ScanWindow(2_145_000,2_240_000)){}}
            // No false complete A start merged with B result. Confirm expected
            // partial coverage; the test must fail if the fixture is unreadable.
            val full=BattleBoundaryCandidates.infer(p0.observations)
            assertFalse(full.any{it.startMs in 2_145_000L..2_180_000L && it.endMs>=2_220_000L})
            val partial=BattleBoundaryCandidates.reviewCandidates(p0.observations,full)
            assertTrue(partial.isNotEmpty() || full.isNotEmpty())
            android.util.Log.i("BattleLongFixture","actual_elapsed_ms="+(SystemClock.elapsedRealtime()-before))
        }finally{resolver.delete(input,null,null)}
    }
}
