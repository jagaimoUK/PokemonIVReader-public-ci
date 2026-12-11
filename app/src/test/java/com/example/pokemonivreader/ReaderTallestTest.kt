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
}
