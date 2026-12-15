package com.example.pokemonivreader

/** Ephemeral, main-thread-only text for the current BOX run. Never persisted/exported. */
internal class BoxPurificationPreviewSession(private val limit: Int = 128) {
    data class Card(val title: String, val lines: List<String>)
    data class Snapshot(val cards: List<Card>, val limited: Boolean)

    init { require(limit > 0) }

    private val cards = LinkedHashMap<String, Card>()
    private var limited = false
    var generation: Long = 0L
        private set

    fun clear() {
        generation++
        cards.clear()
        limited = false
    }

    fun record(expectedGeneration: Long, id: String, card: Card) {
        if (expectedGeneration != generation || id.isBlank()) return
        cards.remove(id)
        cards[id] = card.copy(lines = card.lines.toList())
        if (cards.size > limit) {
            cards.remove(cards.keys.first())
            limited = true
        }
    }

    fun recordProjection(expectedGeneration: Long, id: String, speciesName: String?, note: BoxPurificationPreview.Note) {
        val title = listOfNotNull(note.title, speciesName?.takeIf { it.isNotBlank() }).joinToString("：")
        record(expectedGeneration, id, Card(title, note.formatDisplayLines()))
    }

    fun forget(id: String) { cards.remove(id) }

    fun snapshot(): Snapshot = Snapshot(cards.values.toList().asReversed(), limited)
}
