package com.example.pokemonivreader

/** Ephemeral, main-thread-only in the current BOX run. Internal record IDs are never transmitted. */
internal class BoxPurificationPreviewSession(private val limit: Int = 128) {
    data class Card(val title: String, val lines: List<String>)
    data class Snapshot(val cards: List<Card>, val limited: Boolean, val held: Int = 0)
    data class Evidence(val recordId: String, val measured: BoxPurificationPreviewPacket.Measured)
    data class TransferSnapshot(
        val generation: Long,
        val evidence: List<Evidence>,
        val held: Int,
        val limited: Boolean,
    )
    private data class Entry(val card: Card, val evidence: Evidence?)

    init { require(limit > 0) }

    private val cards = LinkedHashMap<String, Entry>()
    private var limited = false
    var generation: Long = 0L
        private set

    fun clear() {
        generation++
        cards.clear()
        limited = false
    }

    fun record(expectedGeneration: Long, id: String, card: Card) =
        record(expectedGeneration, id, card, null)

    private fun record(expectedGeneration: Long, id: String, card: Card, evidence: Evidence?) {
        if (expectedGeneration != generation || id.isBlank()) return
        cards.remove(id)
        cards[id] = Entry(card.copy(lines = card.lines.toList()), evidence)
        if (cards.size > limit) {
            cards.remove(cards.keys.first())
            limited = true
        }
    }

    fun recordProjection(
        expectedGeneration: Long, id: String, speciesName: String?, note: BoxPurificationPreview.Note,
        sourceSpeciesId: String? = null,
    ) {
        val title = listOfNotNull(note.title, speciesName?.takeIf { it.isNotBlank() }).joinToString("：")
        val cp = note.observedCp
        // Build a measured-data candidate only from a complete, provenance-verified projection.
        // A held note is visible locally but is never reconstructed into a packet.
        val evidence = if (
            sourceSpeciesId.isNullOrBlank() || note.unavailable != null || note.hypotheticalCp == null || cp == null
        ) null else Evidence(id, BoxPurificationPreviewPacket.Measured(
            sourceSpeciesId, cp, note.observedIv.toList(), note.evolution.map { it.target.speciesId },
        ))
        record(expectedGeneration, id, Card(title, note.formatDisplayLines()), evidence)
    }

    fun forget(id: String) { cards.remove(id) }

    fun snapshot(): Snapshot = Snapshot(
        cards.values.map { it.card }.asReversed(), limited, cards.values.count { it.evidence == null },
    )

    fun transferSnapshot(): TransferSnapshot = TransferSnapshot(
        generation, cards.values.mapNotNull { it.evidence }, cards.values.count { it.evidence == null }, limited,
    )
}
