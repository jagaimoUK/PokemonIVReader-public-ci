package com.example.pokemonivreader

/** Main-thread permission/session transition. A stopped projection cannot be reused. */
internal class BattleLiveCaptureLifecycle {
    enum class State { IDLE, STARTING, RECORDING, STOPPED }
    var state = State.IDLE
        private set

    fun begin(userConsented: Boolean, readerActive: Boolean): Boolean {
        if (state != State.IDLE) return false
        if (!userConsented || readerActive) {
            state = State.STOPPED
            return false
        }
        state = State.STARTING
        return true
    }

    fun ready(): Boolean {
        if (state != State.STARTING) return false
        state = State.RECORDING
        return true
    }

    fun stop(): Boolean {
        if (state == State.IDLE || state == State.STOPPED) return false
        state = State.STOPPED
        return true
    }
}
