package com.example.pokemonivreader

/** Main-thread confined state shared between UI and service; no framework dependencies. */
internal class BattleBackgroundRunGate {
    enum class State { IDLE, RESERVED, RUNNING, STOPPING }
    var state = State.IDLE
        private set
    var id: String? = null
        private set
    fun reserve(value: String): Boolean {
        if (state != State.IDLE || value.isBlank()) return false
        id = value; state = State.RESERVED; return true
    }
    fun claim(value: String): Boolean {
        if (id != value || state != State.RESERVED) return false
        state = State.RUNNING; return true
    }
    fun stop(value: String): Boolean {
        if (value != id || state !in listOf(State.RESERVED, State.RUNNING)) return false
        state = State.STOPPING; return true
    }
    fun finish(value: String): Boolean {
        if (value != id || state == State.IDLE) return false
        id = null; state = State.IDLE; return true
    }
}
