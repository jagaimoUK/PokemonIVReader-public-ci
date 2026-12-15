package com.example.pokemonivreader

import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class BoxPurificationPreviewPacketTest {
    private val a = BoxPurificationPreviewPacket.Measured("wooper", 454, listOf(10,12,12), listOf("quagsire"))
    private val b = BoxPurificationPreviewPacket.Measured("wooper_paldean", 1500, listOf(13,14,15), listOf("clodsire"))
    private val nonce = ByteArray(16) { it.toByte() }
    private val issued = 1797340500000L

    private fun make(rows: List<BoxPurificationPreviewPacket.Measured>) =
        BoxPurificationPreviewPacket.fragment(rows, issued, nonce)
    private fun bytes(fragment: String) = Base64.getUrlDecoder().decode(fragment.substringAfter('=').substringBefore('&'))

    @Test fun deterministicPacketContainsOnlyMeasuredDataAndDistinctSequentialRows() {
        val fragment = make(listOf(a,a,b))
        assertTrue(fragment.matches(Regex("purify_preview=[A-Za-z0-9_-]+&purify_preview_sha256=[a-f0-9]{64}")))
        val raw = bytes(fragment)
        val expected = """{"schema":"pokemoniv-box-purification-preview-v1","nonce":"000102030405060708090a0b0c0d0e0f","issued_ms":1797340500000,"profile":"assume-tl25-or-higher-no-buddy-v1","rows":[{"row_id":0,"source_species":"wooper","actual_status":"shadow","actual_cp":454,"actual_ivs":[10,12,12],"source_kind":"box_shadow_badge","verified_evolution_targets":["quagsire"]},{"row_id":1,"source_species":"wooper","actual_status":"shadow","actual_cp":454,"actual_ivs":[10,12,12],"source_kind":"box_shadow_badge","verified_evolution_targets":["quagsire"]},{"row_id":2,"source_species":"wooper_paldean","actual_status":"shadow","actual_cp":1500,"actual_ivs":[13,14,15],"source_kind":"box_shadow_badge","verified_evolution_targets":["clodsire"]}]}"""
        assertEquals(expected, raw.toString(Charsets.UTF_8))
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
        assertEquals(expectedSha, fragment.substringAfter("&purify_preview_sha256="))
        assertFalse(fragment.contains("automation"))
        assertFalse(fragment.contains("ivdata"))
        assertFalse(fragment.contains("%"))
    }

    @Test fun rowTargetByteAndUnsafeInputsFailWithoutTruncation() {
        val exactly = make(List(24) { a })
        assertTrue(bytes(exactly).toString(Charsets.UTF_8).contains("\"row_id\":23"))
        listOf(
            emptyList(), List(25) { a }, listOf(a.copy(cp=9)), listOf(a.copy(iv=listOf(16,0,0))),
            listOf(a.copy(speciesId="wooper_shadow")), listOf(a.copy(speciesId="wooper-paldean")),
            listOf(a.copy(speciesId="wooper &automation")),
            listOf(a.copy(targets=listOf("quagsire","quagsire"))),
            listOf(a.copy(targets=List(9) { "evo_$it" })),
            List(24) { a.copy(targets=List(8) { "x".repeat(58)+"_$it" }) },
        ).forEach { rows ->
            assertTrue("input must be rejected without a shortened packet", runCatching { make(rows) }.isFailure)
        }
    }

    @Test fun onlyCurrentGenerationCanProduceEvidenceAndHeldRowsAreNotSent() {
        val s = BoxPurificationPreviewSession()
        val stats = EvolutionMath.Stats(75,66,146)
        val note = checkNotNull(BoxPurificationPreview.calculate(true,BoxPurificationPreview.ActualState.SHADOW,
            "box_shadow_badge", true, 454, listOf(10,12,12), stats,
            listOf(BoxPurificationPreview.Target("quagsire","ヌオー",EvolutionMath.Stats(152,143,216)))))
        val held = checkNotNull(BoxPurificationPreview.calculate(true,BoxPurificationPreview.ActualState.UNCONFIRMED,
            null, true, 454, listOf(10,12,12), stats))
        val generation = s.generation
        s.recordProjection(generation,"instance_a","ウパー",note,sourceSpeciesId="wooper")
        s.recordProjection(generation,"instance_b","ウパー",note,sourceSpeciesId="wooper")
        s.recordProjection(generation,"instance_held","ウパー",held,sourceSpeciesId="wooper")
        s.recordProjection(generation,"instance_noid","ウパー",note)
        val before = s.transferSnapshot()
        assertEquals(listOf(a,a),before.evidence.map { it.measured })
        assertEquals(2,before.held)
        assertFalse(bytes(make(before.evidence.map { it.measured })).toString(Charsets.UTF_8).contains("instance_"))
        s.forget("instance_b")
        assertNotEquals(before,s.transferSnapshot())
        s.clear()
        s.recordProjection(generation,"instance_late","ウパー",note,sourceSpeciesId="wooper")
        assertTrue(s.transferSnapshot().evidence.isEmpty())
    }
}
