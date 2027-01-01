package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test
class BattleScanEtaTest {
    @Test fun unknownUntilMeasuredThenLongEstimate(){
        val e=BattleScanEta()
        assertNull(e.remainingSeconds(86_400_000))
        e.record(360_000,30_000)
        assertEquals(7170L,e.remainingSeconds(86_040_000))
        assertEquals(7160L,e.remainingSeconds(86_040_000,10_000))
        assertEquals(0L,e.remainingSeconds(0))
    }
    @Test fun invalidSamplesAndElapsedOverEstimateNeverClaimZero(){
        val e=BattleScanEta()
        e.record(0,10);e.record(10,0)
        assertNull(e.remainingSeconds(1000))
        e.record(1000,500)
        assertEquals(1L,e.remainingSeconds(1000,5000))
    }
}
