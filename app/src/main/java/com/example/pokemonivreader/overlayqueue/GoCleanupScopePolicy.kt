package com.example.pokemonivreader.overlayqueue

/** Window IDs are not stable across IME transitions. Require fresh on-screen evidence. */
internal object GoCleanupScopePolicy {
    fun canRebind(
        imeVisible: Boolean?,
        gameForeground: Boolean,
        exactEditor: Boolean,
        matchingInputConnection: Boolean,
        searchResults: Boolean,
        visualSearchHeader: Boolean,
    ): Boolean {
        if (!gameForeground || imeVisible == null) return false
        if (imeVisible) return exactEditor || matchingInputConnection
        return exactEditor || (searchResults && visualSearchHeader)
    }
}

/** Coordinates search-bar verification without letting minor visual drift forge a screen switch. */
internal object GoCleanupSearchGuard {
    data class Decision(
        val active: Boolean,
        val updatedSignature: List<Int>?,
        val confirmSearch: Boolean,
        val signatureChanged: Boolean,
        val reason: String,
    )

    fun evaluate(
        scopeValid: Boolean,
        resultsList: Boolean,
        keyboardClosed: Boolean,
        headerMatchesQuery: Boolean,
        searchConfirmed: Boolean,
        emptyConfirmed: Boolean,
        sceneCountPresent: Boolean,
        previousSignature: List<Int>?,
        currentSignature: List<Int>?,
    ): Decision {
        if (!scopeValid || !resultsList || !keyboardClosed) {
            return Decision(false, previousSignature, false, false, "scope_or_screen_unready")
        }
        if (headerMatchesQuery) {
            return Decision(
                active = true,
                updatedSignature = currentSignature ?: previousSignature,
                confirmSearch = true,
                signatureChanged = false,
                reason = "verified_header_or_node",
            )
        }
        if (currentSignature == null) {
            return if (sceneCountPresent) {
                Decision(true, previousSignature, true, false, "visible_count_without_clear_marker")
            } else {
                Decision(false, previousSignature, false, false, "missing_search_signature")
            }
        }
        if (previousSignature == null) {
            return Decision(true, currentSignature, true, false, "first_signature")
        }
        if (GoCleanupScreen.sameSearchSignature(previousSignature, currentSignature)) {
            return Decision(true, previousSignature, true, false, "signature_matched")
        }
        if (emptyConfirmed && searchConfirmed) {
            return Decision(
                active = true,
                updatedSignature = currentSignature,
                confirmSearch = true,
                signatureChanged = true,
                reason = "signature_changed_empty_confirmed",
            )
        }
        return Decision(
            active = false,
            updatedSignature = previousSignature,
            confirmSearch = false,
            signatureChanged = true,
            reason = "signature_changed_nonempty",
        )
    }
}
