package com.example.pokemonivreader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BattleRecordingImportControlTest {
    @Test fun newSelectionCommitsOnlyAfterInspection() = runBlocking {
        var current = "old"
        assertFalse(replaceRecordingAfterInspection<String>(
            inspect = { error("unreadable") },
            commit = { current = it },
            reject = { assertEquals("old", current) },
        ))
        assertEquals("old", current)
        assertTrue(replaceRecordingAfterInspection(
            inspect = { assertEquals("old", current); "new" },
            commit = { current = it },
            reject = { fail() },
        ))
        assertEquals("new", current)
    }
    @Test fun canceledSelectionDoesNotCommitOrRejectOldState() = runBlocking {
        var touched = false
        try {
            replaceRecordingAfterInspection<String>(
                inspect = { throw CancellationException() },
                commit = { touched = true },
                reject = { touched = true },
            )
            fail()
        } catch (_: CancellationException) {}
        assertFalse(touched)
    }
    @Test fun requestedAndKeyframeWidenedRangeReuseReceipt() {
        val ledger = BattleClipSaveLedger<String>()
        val first = BattleClipPlan(1, 9, 0, 10)
        val otherRequest = BattleClipPlan(2, 8, 0, 10)
        ledger.record(first, "new-MediaStore-row")
        assertEquals("new-MediaStore-row", ledger.find(otherRequest))
        ledger.record(otherRequest, "new-MediaStore-row")
        assertEquals("new-MediaStore-row", ledger.findRequested(2, 8))
        assertNull(ledger.find(BattleClipPlan(11, 19, 10, 20)))
        ledger.clear()
        assertNull(ledger.find(first))
    }
    @Test fun sameRequestedRangeWithChangedEncodedBoundariesIsUncertain() {
        val ledger = BattleClipSaveLedger<String>()
        ledger.record(BattleClipPlan(2, 8, 0, 10), "first")
        assertThrows(BattleClipPublishUncertain::class.java) {
            ledger.find(BattleClipPlan(2, 8, 1, 10))
        }
    }
    @Test fun distinctMatchesSharingOneOversizedGopAreNotCountedTwice() {
        val ledger = BattleClipSaveLedger<String>()
        ledger.record(BattleClipPlan(1, 4, 0, 10), "first")
        assertThrows(BattleClipBoundaryConflict::class.java) {
            ledger.find(BattleClipPlan(6, 9, 0, 10))
        }
    }
    @Test fun ambiguousPublicationBlocksSameActualRange() {
        val ledger = BattleClipSaveLedger<String>()
        val first = BattleClipPlan(1, 9, 0, 10)
        ledger.markUncertain(first)
        assertTrue(ledger.uncertainRequested(1, 9))
        assertTrue(ledger.uncertain(BattleClipPlan(2, 8, 0, 10)))
        assertFalse(ledger.uncertain(BattleClipPlan(11, 19, 10, 20)))
    }
    @Test fun exactAnalysisAndFolderReceiptCannotBeReplaced() {
        val ledger = BattleReviewSaveLedger<Pair<String, String>>()
        val key = "review-a" to "directory-one"
        ledger.record(key, "first.json")
        assertEquals("first.json", ledger.find(key))
        assertNull(ledger.find("review-a" to "directory-two"))
        assertThrows(IllegalArgumentException::class.java) { ledger.record(key, "second.json") }
        val uncertain = "review-b" to "directory-one"
        ledger.markUncertain(uncertain)
        assertTrue(ledger.uncertain(uncertain))
        assertThrows(IllegalArgumentException::class.java) { ledger.record(uncertain, "new.json") }
    }
}
