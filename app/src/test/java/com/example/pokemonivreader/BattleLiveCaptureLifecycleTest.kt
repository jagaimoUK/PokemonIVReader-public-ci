package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class BattleLiveCaptureLifecycleTest {
    private class FakeSource {
        var permissionReads = 0
        var revoked = 0
        val life = BattleLiveCaptureLifecycle()
        fun accept(granted: Boolean, readerActive: Boolean): Boolean {
            if (!life.begin(granted, readerActive)) return false
            permissionReads++
            return true
        }
        fun interrupt() { if (life.stop()) revoked++ }
    }

    @Test fun missingConsentOrRunningReaderCannotConsumeProjection() {
        for ((granted, reader) in listOf(false to false, true to true)) {
            val fake = FakeSource()
            assertFalse(fake.accept(granted, reader))
            assertEquals(0, fake.permissionReads)
            assertFalse(fake.life.ready())
        }
    }

    @Test fun explicitStopAndOsRevocationAreIdempotentAndCannotReuseConsent() {
        for (started in listOf(false, true)) {
            val fake = FakeSource()
            assertTrue(fake.accept(true, false))
            if (started) assertTrue(fake.life.ready())
            assertFalse(fake.accept(true, false))
            fake.interrupt()
            fake.interrupt()
            assertEquals(1, fake.revoked)
            assertFalse(fake.life.ready())
            assertFalse(fake.accept(true, false))
            assertEquals(1, fake.permissionReads)
        }
    }
}
