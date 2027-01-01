package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test

class BattleRecordingWakePolicyTest {
 @Test fun progressRenewsFiniteLeaseButTimerAloneDoesNot(){
  val p=BattleRecordingWakePolicy(0)
  assertEquals(BattleRecordingWakePolicy.Decision(BattleRecordingWakePolicy.Action.ACQUIRE,120_000),p.update(0,true,"start"))
  assertEquals(BattleRecordingWakePolicy.Action.NONE,p.update(106_000,true,"start").action)
  assertEquals(BattleRecordingWakePolicy.Action.NONE,p.update(125_000,true,"start").action)
  assertEquals(BattleRecordingWakePolicy.Action.ACQUIRE,p.update(126_000,true,"progress").action)
 }
 @Test fun manualPauseAndCancelReleaseAndResumeReacquires(){
  val p=BattleRecordingWakePolicy(0);p.update(0,true,"start")
  assertEquals(BattleRecordingWakePolicy.Action.RELEASE,p.update(1000,false,"start").action)
  assertEquals(BattleRecordingWakePolicy.Action.NONE,p.update(2000,false,"start").action)
  assertEquals(BattleRecordingWakePolicy.Action.ACQUIRE,p.update(3000,true,"start").action)
  assertEquals(BattleRecordingWakePolicy.Action.RELEASE,p.update(4000,false,"start").action)
 }
 @Test fun absoluteSixHourCapDoesNotAutoExtend(){
  val p=BattleRecordingWakePolicy(0);p.update(0,true,"start")
  val tail=p.update(BattleRecordingWakePolicy.MAX_RUN_MS-5000,true,"late-progress");assertEquals(5000L,tail.maxMs)
  assertEquals(BattleRecordingWakePolicy.Action.RELEASE,p.update(BattleRecordingWakePolicy.MAX_RUN_MS,true,"progress").action)
  assertEquals(BattleRecordingWakePolicy.Action.NONE,p.update(BattleRecordingWakePolicy.MAX_RUN_MS+5000,true,"progress").action)
 }
}
