package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class ReaderTallestTest {
    @Test fun acceptsMarkerNotSizeOrNumber() {
        listOf("0.88m\nTALLEST", "ＴＡＬＬＥＳＴ", "T A L L E S T", "1.03m\n一番背が高い",
            "背が １ 番高い").forEach { assertTrue(it, ReaderTallest.hasMarker(it)) }
        listOf("", "0.72m\nHEIGHT", "0.88m\nXXL", "notTallest", "tallest2",
            "HEIGHT\nTALLEST", "TAWEST", "HEAVIEST").forEach { assertFalse(it, ReaderTallest.hasMarker(it)) }
    }

    @Test fun searchUsesExactDexAndCpButOnlyIvBuckets() {
        assertEquals("154&cp733&0attack&2defense&4hp&!shadow&!#tallest",
            ReaderTallest.candidateSearch(154, 733, 0, 8, 15, false, emptyList()))
        assertEquals("20&cp533&1attack&3defense&4hp&shadow&alola&!#tallest",
            ReaderTallest.candidateSearch(20, 533, 5, 14, 15, true, listOf("alola")))
        assertEquals("#tallest", ReaderTallest.TAGGED)
    }

    @Test fun rejectsUnverifiedScopeOrValues() {
        assertNull(ReaderTallest.candidateSearch(0, 733, 0, 8, 15, false, emptyList()))
        assertNull(ReaderTallest.candidateSearch(154, 0, 0, 8, 15, false, emptyList()))
        assertNull(ReaderTallest.candidateSearch(154, 733, 0, 8, 16, false, emptyList()))
        assertNull(ReaderTallest.candidateSearch(154, 733, 0, 8, 15, false, listOf("#keep")))
        assertNull(ReaderTallest.candidateSearch(154, 733, 0, 8, 15, false, listOf("alola", "!alola")))
    }

    @Test fun preservesHeightEvidenceAcrossTransferAndCleanup() {
        assertEquals("1,2,3 CP1501 | stunky | | tallest",
            IvSelectionText.individual("1,2,3", 1501, "stunky", tallest = true))
        assertEquals("1,2,3 CP1500 | stunky", IvSelectionText.individual("1,2,3", 1500, "stunky"))
        assertEquals(true, ReaderTallest.heightStatus("1.2m\nTALLEST"))
        assertEquals(false, ReaderTallest.heightStatus("0.7m\nHEIGHT"))
        assertNull(ReaderTallest.heightStatus("HEIGHT\nTALLEST"))
        assertNull(ReaderTallest.heightStatus("0.7m\nXXL"))
        assertNull(ReaderTallest.protectCleanup("434&cp1501", setOf(1501)))
        assertEquals("434&cp1500", ReaderTallest.protectCleanup("434&cp1500", setOf(1501)))
        assertEquals("434,435&cp-2500&!cp1501", ReaderTallest.protectCleanup("434,435&cp-2500", setOf(1501)))
        assertNull(ReaderTallest.protectCleanup("434&cp-2500", setOf(0)))
    }

    @Test fun oldSearchKeepsFormAndExcludesTheNewCp() {
        val current = ReaderTallest.candidateSearch(20, 1501, 1, 2, 3, false, listOf("alola"), "purified")!!
        val previous = ReaderTallest.previousSearch(current, 1501)
        assertEquals("20&purified&alola&#tallest&!cp1501", previous)
        assertTrue(ReaderTallest.isPreviousSearch(previous))
        assertFalse(ReaderTallest.isPreviousSearch("+20&alola&#tallest&!cp1501"))
        assertFalse(ReaderTallest.isPreviousSearch("20&#tallest"))
    }

    @Test fun previousTagIsTouchedOnlyAfterConfirmedNewTag() {
        val steps = mutableListOf<Pair<String, Boolean>>()
        val outcomes = mutableListOf<Boolean>()
        var pending: ((Boolean, String) -> Unit)? = null
        fun apply(target: String, selected: Boolean, result: (Boolean, String) -> Unit): Boolean {
            steps += target to selected
            pending = result
            return true
        }
        fun start() = ReaderTallest.replaceTag("new", listOf("old"), ::apply) { ok, _ -> outcomes += ok }
        start()
        assertEquals(listOf("new" to true), steps)
        pending!!(false, "unverified")
        assertEquals(listOf("new" to true), steps)
        start()
        pending!!(true, "confirmed")
        assertEquals(listOf("new" to true, "new" to true, "old" to false), steps)
        pending!!(true, "confirmed")
        assertEquals(listOf(false, true), outcomes)
    }
}
