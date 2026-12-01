package com.example.pokemonivreader.overlayqueue

/** In-memory observations for one run. Callers supply fixed codes and derived evidence only. */
internal class GoAutomationTrace(
    val operation: String,
    private val startedAt: Long,
    private val expectedCp: Int? = null,
) {
    private data class Entry(val firstMs: Long, val detail: String, var lastMs: Long, var repeats: Int = 1)
    private val entries = ArrayDeque<Entry>()
    private val nameSaveActions = ArrayDeque<Entry>()
    private val nameSaveObservations = mutableMapOf<String, Entry>()
    private var omitted = 0

    fun add(now: Long, phase: String, event: String, evidence: String = "") {
        val elapsed = (now - startedAt).coerceAtLeast(0)
        val detail = listOf(phase, event, evidence).filter { it.isNotEmpty() }.joinToString(" ")
        // An unchanged dialog can fill the recent log before the user stops.
        val action = event in RETAINED_EVENTS
        val log = if (action) nameSaveActions else entries
        val nameSaveObservation = phase == "SAVE" && event in NAME_SAVE_OBSERVATIONS
        val previous = if (nameSaveObservation) nameSaveObservations[event]?.takeIf { it in log } else log.lastOrNull()
        if (previous?.detail == detail) {
            previous.lastMs = elapsed
            previous.repeats++
            return
        }
        val capacity = if (action) 12 else 24
        if (log.size == capacity) {
            log.removeFirst()
            omitted++
        }
        val entry = Entry(elapsed, detail, elapsed)
        log.addLast(entry)
        if (nameSaveObservation) nameSaveObservations[event] = entry
    }

    fun observe(now: Long, phase: String, scene: GoWorkflowPolicy.Scene, capture: String) {
        val cp = expectedCp?.let { expected ->
            " matchingCards=${scene.cards.count { it.cp == expected }}" +
                " detailCpMatch=${scene.cp?.let { it == expected } ?: "unknown"}"
        }.orEmpty()
        add(now, phase, "OBSERVED", capture +
            " list=${scene.list} detail=${scene.detail} rename=${scene.rename} ime=${scene.keyboard}" +
            " results=${scene.count ?: "unknown"} cards=${scene.cards.size} hpBars=${scene.visualCount}" +
            " suggestions=${scene.searchSuggestions} selected=${scene.selectedCount ?: "unknown"}" +
            " close=${scene.close != null} ok=${scene.ok != null} tag=${scene.tag != null}" +
            " tagList=${scene.tagList} selectAll=${scene.selectAll != null} bulkTag=${scene.bulkTag != null}" +
            " prev=${scene.prev != null} prevChecked=${scene.prevSelected ?: "unknown"} done=${scene.tagDone != null}" + cp)
    }

    fun report(): String = buildString {
        appendLine("operation=$operation omittedEvents=$omitted")
        (entries + nameSaveActions).sortedBy { it.firstMs }.forEach { entry ->
            append("+${entry.firstMs}ms ${entry.detail}")
            if (entry.repeats > 1) append(" (x${entry.repeats}, last=+${entry.lastMs}ms)")
            appendLine()
        }
    }.trimEnd()

    private companion object {
        val RETAINED_EVENTS = setOf("PENCIL_DETECTION", "NAME_OK_NODE", "NAME_OK_TOUCH", "NAME_OK_GESTURE", "NAME_SAVED", "NAME_EDIT_RECOVERY",
            "CAPTURE_MODE", "SEARCH_SUBMIT", "SEARCH_BOTTOM_OK", "NAME_IME_OK", "NAME_IME_DISMISS",
            "WRITE_INPUT_CONNECTION", "WRITE_ACCESSIBILITY_NODE")
        val NAME_SAVE_OBSERVATIONS = setOf("OBSERVED", "BUTTON_RECOGNITION", "NAME_SAVE_EVIDENCE")
    }
}
