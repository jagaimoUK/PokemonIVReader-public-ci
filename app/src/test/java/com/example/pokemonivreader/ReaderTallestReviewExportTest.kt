package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class ReaderTallestReviewExportTest {
    private val format = ReaderTallestReviewExport.FORMAT
    private val observed = ReaderTallestReviewExport.Observation("carvanha", 100, 1, 2, 3, "normal", true)
    private fun encode(vararg rows: ReaderTallestReviewExport.Observation) =
        ReaderTallestReviewExport.encode(format, rows.toList())

    @Test fun capabilityMustBeExplicitAndExact() {
        for (unsupported in listOf(null, "", "reader-iv-text-v1", format + "-future")) {
            assertNull(ReaderTallestReviewExport.encode(unsupported, listOf(observed)))
        }
        assertNotNull(encode(observed))
    }

    @Test fun onlyPositiveSightingsExportKnownScopeAndNothingElse() {
        val result = checkNotNull(encode(observed, observed.copy(cp = 1501, status = "purified"),
            observed.copy(status = "shadow"), observed.copy(cp = 999, observedTallest = false)))
        assertEquals(format, result.format)
        assertEquals(
            "# carvanha\n1,2,3 CP100 | carvanha | normal | TALLEST\n" +
                "1,2,3 CP1501 | carvanha | purified | TALLEST\n\n" +
                "# carvanha_shadow\n1,2,3 CP100 | carvanha_shadow | shadow | TALLEST",
            result.text,
        )
    }

    @Test fun malformedOrUncertainObservationsNeverExport() {
        assertNull(encode(observed.copy(sourceId = "carvanha\n# muk"),
            observed.copy(sourceId = "carvanha|normal"), observed.copy(sourceId = "carvanha_shadow"),
            observed.copy(cp = 0), observed.copy(d = 16), observed.copy(status = null),
            observed.copy(status = "unknown"), observed.copy(observedTallest = false)))
    }

    @Test fun rejectsOversizedSnapshotInsteadOfTruncating() {
        assertNull(ReaderTallestReviewExport.encode(format, List(12_000) { observed }))
    }

    @Test fun savedHistoryUsesPositiveMarkerAndNeverLeaksRawFieldsOrChangesLegacyPrompt() {
        val row = AutoIvRecords.Row(source = "キバニア", sourceId = "carvanha", cp = 100, a = 1, d = 2, h = 3,
            targets = emptyList(), uncertain = emptyList(), diagnostic = "diagnostic-placeholder",
            nameOcr = "raw-name-placeholder", recordId = "local-record-placeholder", heightOcr = "raw-height-placeholder",
            shadow = ShadowRecognizer.State.NORMAL_CONFIRMED, ready = true, tallest = true)
        assertEquals("# キバニア\n1,2,3 CP100 | carvanha | normal", AutoIvRecords.prompt(listOf(row)))
        assertNull(AutoIvRecords.tallestReviewFor(listOf(row), "reader-iv-text-v1"))
        val result = AutoIvRecords.tallestReviewFor(listOf(
            row, row.copy(cp = 200, tallest = false), row.copy(cp = 300, ready = false),
            row.copy(cp = 400, sourceId = ""), row.copy(cp = 500, shadow = ShadowRecognizer.State.NORMAL),
        ), format)
        assertEquals("# carvanha\n1,2,3 CP100 | carvanha | normal | TALLEST", result?.text)
    }
}
