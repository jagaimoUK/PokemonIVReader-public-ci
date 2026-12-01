package com.example.pokemonivreader.overlayqueue

internal object GoIndividualCapturePolicy {
    data class Window(val id: Int, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    fun enabled(requested: Boolean, sdk: Int) = requested && sdk >= 34

    /** Each route owns its own failure handling. A verified run never invokes legacy capture. */
    fun route(pilot: Boolean, goOnly: () -> Unit, legacy: () -> Unit) {
        if (pilot) goOnly() else legacy()
    }

    fun gameWindow(owned: List<Window>, displayWidth: Int, displayHeight: Int): Window? {
        if (displayWidth <= 0 || displayHeight <= 0) return null
        return owned.singleOrNull { it.width < it.height &&
            it.width >= displayWidth * .85f && it.height >= displayHeight * .72f }
    }
}
