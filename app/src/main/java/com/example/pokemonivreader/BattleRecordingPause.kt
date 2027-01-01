package com.example.pokemonivreader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** One analysis run. The worker acknowledges a pause only after releasing its decoder. */
internal class BattleRecordingPause {
    enum class State { RUNNING, PAUSING, PAUSED }

    private val status = MutableStateFlow(State.RUNNING)
    val state = status.asStateFlow()
    val requested: Boolean get() = status.value != State.RUNNING

    fun pause() {
        status.compareAndSet(State.RUNNING, State.PAUSING)
    }

    fun resume() {
        status.value = State.RUNNING
    }

    suspend fun awaitRunning() {
        status.compareAndSet(State.PAUSING, State.PAUSED)
        status.first { it == State.RUNNING }
    }
}
