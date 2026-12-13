package com.example.pokemonivreader.overlayqueue

/** Lets screen-capture based workflows and Web handoffs hide the floating reader/BOX overlays cleanly. */
internal object ReaderOverlayVisibility {
    @Volatile private var pauser: (() -> (() -> Unit)?)? = null
    @Volatile private var webHider: (() -> Unit)? = null

    fun register(handler: (() -> (() -> Unit)?)?) {
        pauser = handler
    }

    fun registerWebHider(handler: (() -> Unit)?) {
        webHider = handler
    }

    fun pause(): () -> Unit = pauser?.invoke() ?: {}

    /** Hide floating reader/BOX overlays when moving to Web selection or search overlay without stopping MediaProjection. */
    fun hideForWebSelection() {
        webHider?.invoke()
    }
}
