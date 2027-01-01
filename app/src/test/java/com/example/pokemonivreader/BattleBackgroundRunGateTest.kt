package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattleBackgroundRunGateTest {
 @Test fun foregroundReservationAndDuplicateClaim() {
  val g=BattleBackgroundRunGate();assertTrue(g.reserve("job-a"));assertFalse(g.reserve("job-b"));assertFalse(g.claim("other"));assertTrue(g.claim("job-a"));assertFalse(g.claim("job-a"))
  assertEquals(BattleBackgroundRunGate.State.RUNNING,g.state)
 }
 @Test fun leavingUiDoesNotTransitionAndExplicitStopHoldsUntilCompletion() {
  val g=BattleBackgroundRunGate();g.reserve("job-a");g.claim("job-a")
  // No lifecycle-event transition; only explicit stop or service lifetime interrupt.
  assertFalse(g.stop("old-job"));assertTrue(g.stop("job-a"));assertEquals(BattleBackgroundRunGate.State.STOPPING,g.state);assertFalse(g.reserve("job-b"));assertFalse(g.stop("job-a"));assertFalse(g.finish("old-job"));assertTrue(g.finish("job-a"));assertTrue(g.reserve("job-b"))
 }
 @Test fun cancelledReservationCannotStartLate() {
  val g=BattleBackgroundRunGate();g.reserve("job-a");assertTrue(g.stop("job-a"));assertTrue(g.finish("job-a"));assertTrue(g.reserve("job-b"));assertFalse(g.claim("job-a"));assertFalse(g.finish("job-a"));assertTrue(g.claim("job-b"))
 }
}
