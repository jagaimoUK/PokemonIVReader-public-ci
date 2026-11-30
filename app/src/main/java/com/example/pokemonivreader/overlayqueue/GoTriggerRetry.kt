package com.example.pokemonivreader.overlayqueue

/** A submitted gesture is only an attempt. The actual editor is the completion signal. */
internal class GoTriggerRetry {
    private var attempts = 0
    private var triedNode = false
    private var inFlight = false
    private var nextAt = 0L
    fun tryNode(now: Long, click: () -> Boolean): Boolean {
        if (triedNode || inFlight || now < nextAt) return false
        triedNode = true
        val accepted = click()
        if (accepted) nextAt = now + RETRY_INTERVAL_MS
        return accepted
    }

    fun begin(now: Long, keyboardVisible: Boolean): Boolean {
        if (keyboardVisible || inFlight || attempts >= 4 || now < nextAt) return false
        attempts++; inFlight = true
        return true
    }
    fun complete(now: Long) { inFlight = false; nextAt = now + RETRY_INTERVAL_MS }

    private companion object {
        const val RETRY_INTERVAL_MS = 450L
    }
}
