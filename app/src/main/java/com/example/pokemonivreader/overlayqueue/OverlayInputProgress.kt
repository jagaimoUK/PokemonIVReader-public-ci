package com.example.pokemonivreader.overlayqueue

/** Called only after the complete observed workflow succeeds, including manual identity checks. */
internal object OverlayInputProgress {
    fun record(store: OverlayQueueStore, flow: OverlayQueueFlow, session: Long, id: Long, search: Boolean, checks: GoIndividualChecks? = null): Boolean {
        if (store.currentSessionId != session) return false
        val item = store.item(id, session) ?: return false
        store.setCopied(id, search, true)
        if (checks == null) store.setWorkflowVerified(id, search, true)
        else store.recordPresetCompletion(id, search, checks)
        flow.markReview(id, search, true)
        val complete = store.workflowCompleted(id, true) &&
            (item.nickname.isBlank() || store.workflowCompleted(id, false))
        if (complete) flow.advance(id, complete = true)
        return true
    }
}


