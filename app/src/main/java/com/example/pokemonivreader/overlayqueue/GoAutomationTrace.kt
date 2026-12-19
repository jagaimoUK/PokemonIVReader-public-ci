package com.example.pokemonivreader.overlayqueue

import com.example.pokemonivreader.DiagnosticUpload

/** In-memory observations for one run. Callers supply fixed codes and derived evidence only. */
internal class GoAutomationTrace(
    val operation: String,
    private val startedAt: Long,
    private val expectedCp: Int? = null,
) {
    val operationId: String = java.util.UUID.randomUUID().toString()
    val startedWallTime: Long = System.currentTimeMillis()

    private data class Entry(val firstMs: Long, val detail: String, val event: String, val phase: String,
        var lastMs: Long, var repeats: Int = 1)
    private val observations = LinkedHashMap<String, Entry>()
    private val actions = LinkedHashMap<String, Entry>()
    private var omitted = 0

    @Synchronized
    fun add(now: Long, phase: String, event: String, evidence: String = "") {
        val elapsed = (now - startedAt).coerceAtLeast(0)
        val detail = listOf(phase, event, evidence).filter { it.isNotEmpty() }.joinToString(" ")
        val retained = event in RETAINED_EVENTS
        val log = if (retained) actions else observations
        val previous = log[detail]
        if (previous != null) {
            previous.lastMs = maxOf(previous.lastMs, elapsed)
            previous.repeats++
            return
        }
        if (log.size >= 24) {
            log.remove(log.keys.first())
            omitted++
        }
        log[detail] = Entry(elapsed, detail, event, phase, elapsed)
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

    @Synchronized
    fun uploadEventCountOmitted(): Int = omitted

    @Synchronized
    fun uploadEvents(): List<DiagnosticUpload.Event> =
        (observations.values + actions.values).sortedBy { it.firstMs }.map {
            DiagnosticUpload.Event(it.event,it.phase,it.firstMs,it.repeats)
        }

    fun report(): String = report(windowOnly = false)

    @Synchronized
    fun report(windowOnly: Boolean): String = buildString {
        val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.ROOT)
            .format(java.util.Date(startedWallTime))
        appendLine("operation=$operation id=$operationId started=$timestamp omittedEvents=$omitted")
        (observations.values + actions.values).filter { !windowOnly || it.event in WINDOW_EVENTS }
            .sortedBy { it.firstMs }.forEach { entry ->
                append("+${entry.firstMs}ms ${entry.detail}")
                if (entry.repeats > 1) append(" (x${entry.repeats}, last=+${entry.lastMs}ms)")
                appendLine()
            }
    }.trimEnd()

    private companion object {
        val WINDOW_EVENTS = setOf("CAPTURE_MODE", "CAPTURED", "CAPTURE_FAILED", "CAPTURE_TIMEOUT",
            "FRAME_REJECTED", "OBSERVED", "SEARCH_SUBMIT", "SEARCH_BOTTOM_OK", "SEARCH_CONFIRM_BLOCKED",
            "IME_ACTION", "IME_VISUAL_SKIPPED", "WINDOW_PILOT_END", "RUN_END",
            "WRITE_INPUT_CONNECTION", "WRITE_ACCESSIBILITY_NODE", "NAME_IME_OK", "NAME_IME_DISMISS",
            "NAME_IME_BLOCKED", "NAME_OK_BLOCKED", "TAP_BLOCKED", "NAME_OK_NODE", "NAME_OK_TOUCH", "NAME_SAVED",
            "APPRAISAL_ACTION", "APPRAISAL_OBSERVED", "GO_EXIT_TAP")
        val RETAINED_EVENTS = setOf("PENCIL_DETECTION", "NAME_OK_NODE", "NAME_OK_TOUCH", "NAME_OK_GESTURE", "NAME_OK_BLOCKED",
            "NAME_SAVED", "NAME_EDIT_RECOVERY", "CAPTURE_MODE", "SEARCH_SUBMIT", "SEARCH_BOTTOM_OK",
            "NAME_IME_OK", "NAME_IME_DISMISS", "NAME_IME_BLOCKED", "WRITE_INPUT_CONNECTION", "WRITE_ACCESSIBILITY_NODE",
            "CAPTURE_FAILED", "WINDOW_PILOT_END", "RUN_END", "APPRAISAL_ACTION", "GO_EXIT_TAP")
    }
}
