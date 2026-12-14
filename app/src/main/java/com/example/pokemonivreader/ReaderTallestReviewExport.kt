package com.example.pokemonivreader

/** A versioned advisory representation, not identity, a search expression, or tag permission. */
internal object ReaderTallestReviewExport {
    const val FORMAT = "reader-iv-text-v1:tallest-advisory"
    const val MAX_BYTES = 384_000

    data class Observation(
        val sourceId: String, val cp: Int, val a: Int, val d: Int, val h: Int,
        val status: String?, val observedTallest: Boolean,
    )
    data class Payload(val format: String, val text: String)

    private val sourcePattern = Regex("[a-z][a-z0-9]*(?:_[a-z0-9]+)*")
    private val supportedStatuses = setOf("normal", "shadow", "purified")

    /** Requires the receiver's exact opt-in capability; ordinary v1 never calls this. */
    fun encode(receiverCapability: String?, rows: List<Observation>): Payload? {
        if (receiverCapability != FORMAT) return null
        val groups = rows.asSequence().filter {
            it.observedTallest && it.cp in 1..10000 &&
                it.a in 0..15 && it.d in 0..15 && it.h in 0..15 &&
                it.status != null && it.status in supportedStatuses &&
                it.sourceId.length <= 80 && sourcePattern.matches(it.sourceId) &&
                !it.sourceId.endsWith("_shadow")
        }.groupBy { if (it.status == "shadow") it.sourceId + "_shadow" else it.sourceId }
        if (groups.isEmpty()) return null
        val text = IvSelectionText.prompt(groups.map { (source, sightings) ->
            IvSelectionText.Group(listOf(source), sightings.map {
                val iv = listOf(it.a, it.d, it.h).joinToString(",")
                IvSelectionText.individual(iv, it.cp, source, it.status) + " | TALLEST"
            })
        })
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        return Payload(FORMAT, text)
    }
}
