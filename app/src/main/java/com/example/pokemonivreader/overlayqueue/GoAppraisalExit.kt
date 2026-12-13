package com.example.pokemonivreader.overlayqueue

/** Observe the result of one dismissal before using any control behind the appraisal. */
internal class GoAppraisalExit {
    private enum class State { IDLE, ACCEPTED, CONFIRMED, REJECTED }
    private var state = State.IDLE
    val awaitingConfirmation: Boolean get() = state == State.ACCEPTED

    fun request(box: GoWorkflowPolicy.Box, tap: (GoWorkflowPolicy.Box) -> Boolean): Boolean {
        if (state != State.IDLE) return state != State.REJECTED
        val accepted = tap(box)
        state = if (accepted) State.ACCEPTED else State.REJECTED
        return accepted
    }

    fun confirm(scene: GoWorkflowPolicy.Scene): Boolean {
        if (!awaitingConfirmation) return state == State.CONFIRMED
        if (scene.appraisalDismiss != null || scene.observedIvs != null || scene.keyboard ||
            scene.rename || scene.tagList || scene.searchSuggestions || scene.selectAll != null ||
            scene.bulkTag != null) return false
        val hasList = scene.list && !scene.detail
        val hasDetailControls = scene.detail && !scene.list && scene.menu != null
        if (!hasList && !hasDetailControls) return false
        state = State.CONFIRMED
        return true
    }

    fun reset() { state = State.IDLE }
}
