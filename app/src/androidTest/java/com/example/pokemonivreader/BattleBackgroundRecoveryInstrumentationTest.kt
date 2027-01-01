package com.example.pokemonivreader

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.ContextWrapper
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic result only: does not open device media or modify existing checkpoints. */
@RunWith(AndroidJUnit4::class)
class BattleBackgroundRecoveryInstrumentationTest {
 @Test fun isolatedAtomicDescriptorPreservesPriorAndSupportsLongSource() {
  val base=InstrumentationRegistry.getInstrumentation().targetContext
  val dir=File(base.cacheDir,"bg-recovery-test-"+UUID.randomUUID()).apply{check(mkdir())}
  val isolated=object:ContextWrapper(base){override fun getNoBackupFilesDir():File=dir}
  try {
   val descriptor=BattleBackgroundRecovery.Record("00000000-0000-0000-0000-000000000000","SCAN","a".repeat(64),25L*60*60*1000,null,null,null)
   assertTrue(BattleBackgroundRecovery.write(isolated,descriptor));assertEquals(descriptor,BattleBackgroundRecovery.read(isolated))
   assertFalse(BattleBackgroundRecovery.write(isolated,descriptor.copy(sha="invalid")));assertEquals(descriptor,BattleBackgroundRecovery.read(isolated))
   val serialized=File(dir,"battle-background-work-v1.json").readText();assertFalse(serialized.contains("content://"));assertFalse(serialized.contains("token"))
   File(dir,"battle-background-work-v1.json").writeText("broken")
   assertNull(BattleBackgroundRecovery.read(isolated));assertTrue(BattleBackgroundRecovery.exists(isolated))
  }finally{dir.deleteRecursively()}
 }
 @Test fun exactPartialAndCompletePayloadRestoreAndWrongHashReject() {
  val raw=ByteArray(32){7};val sha=raw.joinToString(""){"%02x".format(it.toInt() and 255)}
  val asset=BattleRecordingReview.asset(ByteArray(16){8},raw)
  val review=BattleRecordingReview(asset,0,1_000_000,false,listOf(BattleRecordingPoint(0,0,BattleHudReading(1000,null,null,null)),BattleRecordingPoint(1,500_000,null)))
  val bytes=review.toJson().toByteArray(Charsets.UTF_8)
  val r=BattleBackgroundRecovery.Record("00000000-0000-0000-0000-000000000000","ANALYZE",sha,1000,0,1_000_000,null,state="complete",result=bytes)
  assertEquals(review,BattleBackgroundRecovery.restoreReview(r))
  val partial=BattlePartialReviewEnvelope.EndKind.REVIEWED_RANGE
  val p=r.copy(partial=partial.name,result=BattlePartialReviewEnvelope.wrap(review.toJson(),partial))
  assertEquals(review,BattleBackgroundRecovery.restoreReview(p))
  assertThrows(IllegalArgumentException::class.java){BattleBackgroundRecovery.restoreReview(r.copy(sha="a".repeat(64)))}
  assertThrows(IllegalArgumentException::class.java){BattleBackgroundRecovery.restoreReview(r.copy(toUs=900_000))}
 }
}
