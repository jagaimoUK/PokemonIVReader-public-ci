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
        recentBottomOkConfirmed: Boolean = false,
    ): Boolean {
        if (!gameForeground || imeVisible == null) return false
        if (imeVisible) return exactEditor || matchingInputConnection
        return exactEditor || (searchResults && (visualSearchHeader || recentBottomOkConfirmed))
    }

    /** A frame between a confirmed submit and its results can show neither editor nor list. */
    fun canAwaitWindowRebind(
        scene: GoWorkflowPolicy.Scene?,
        awaitingBottomOkResults: Boolean,
        confirmedThisFrame: Boolean = false,
    ): Boolean {
        if (scene == null || scene.detail || scene.rename || scene.tagList) return false
        // Search suggestions may still be painted in the first frame confirming
        // the native OK. Only await; never rebind or act on that frame.
        return scene.list || (awaitingBottomOkResults && !scene.keyboard &&
            (!scene.searchSuggestions || confirmedThisFrame) &&
            scene.selectAll == null && scene.bulkTag == null && scene.selectedCount == null)
    }
}

/** The verified native OK can change the captured pixels while leaving the same results in view. */
internal class GoPrevConfirmedSearch(private val submittedResults: GoWorkflowPolicy.Scene) {
    private var confirmationFrameUsed = false
    private var windowFrameUsed = false

    fun canRefreshSignature(
        scene: GoWorkflowPolicy.Scene,
        confirmationFrame: Boolean,
        windowCapture: Boolean,
    ): Boolean {
        val eligible = if (windowCapture) !windowFrameUsed else confirmationFrame && !confirmationFrameUsed && !windowFrameUsed
        if (!eligible) return false
        confirmationFrameUsed = true
        if (windowCapture) windowFrameUsed = true
        val same = submittedResults.cards.isNotEmpty() &&
            submittedResults.visualCount == scene.visualCount &&
            GoWorkflowPolicy.sameResults(submittedResults, scene, compareLabels = false) &&
            submittedResults.cards.zip(scene.cards).all { (before, after) ->
                val beforeLabel = GoWorkflowPolicy.normalized(before.label)
                val afterLabel = GoWorkflowPolicy.normalized(after.label)
                if (beforeLabel.isNotEmpty() && afterLabel.isNotEmpty()) beforeLabel == afterLabel
                else before.cp != null
            }
        if (!same) windowFrameUsed = true
        return same
    }
}

/**
 * Re-anchor the search header at most once after a verified native GO OK:
 * the two already-required, distinct closed frames must show the same full,
 * nonempty list. Neither the old IME header nor a lone visual card proves scope.
 */
internal class GoSendConfirmedSearch {
    private data class Frame(val scene: GoWorkflowPolicy.Scene, val signature: List<Int>, val at: Long)
    private var pending: Frame? = null
    private var finished = false
    private var allowedFrame: Frame? = null

    fun onPendingClear(observation: GoSendWorkflow.Observation?) {
        if (!finished && pending == null) pending = frame(observation) ?: run { finished = true; null }
    }

    fun onConfirmed(observation: GoSendWorkflow.Observation?) {
        if (finished) return
        finished = true
        val before = pending ?: return
        val after = frame(observation) ?: return
        if (after.at <= before.at ||
            !GoCleanupScreen.sameSearchSignature(before.signature, after.signature) ||
            !GoWorkflowPolicy.sameResults(before.scene, after.scene, allowUnknownCount = true)) return
        allowedFrame = after
    }

    fun takeVerifiedFrame(observation: GoSendWorkflow.Observation?): Boolean {
        val good = allowedFrame
        allowedFrame = null
        return good != null && frame(observation) == good
    }

    private fun frame(o: GoSendWorkflow.Observation?): Frame? {
        val scene = o?.scene ?: return null
        val signature = o.searchSignature ?: return null
        val count = scene.count ?: o.singlePageCount ?: return null
        if (o.capturedAt <= 0L || !scene.list || scene.keyboard || scene.detail || scene.rename ||
            scene.searchSuggestions || scene.tagList || scene.selectAll != null || scene.bulkTag != null ||
            scene.selectedCount != null || scene.width <= 0 || scene.height <= 0 || o.emptyResults ||
            o.allSelected || o.bottomConfirm != null || o.firstActionableCard == null ||
            count <= 0 || count != o.visibleCardCount || count != scene.cards.size ||
            (o.singlePageCount != null && o.singlePageCount != count)) return null
        val identities = scene.cards.map { card ->
            val cp = card.cp?.takeIf { it > 0 } ?: return null
            val label = GoWorkflowPolicy.normalized(card.label)
            if (label.isEmpty()) return null
            cp to label
        }
        if (identities.toSet().size != count) return null
        return Frame(scene, signature, o.capturedAt)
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
        confirmedPrevRefresh: Boolean = false,
        confirmedSendRefresh: Boolean = false,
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
        if (confirmedPrevRefresh) {
            return Decision(true, currentSignature, true, true, "confirmed_native_ok")
        }
        if (previousSignature == null) {
            return Decision(true, currentSignature, true, false, "first_signature")
        }
        if (GoCleanupScreen.sameSearchSignature(previousSignature, currentSignature)) {
            return Decision(true, previousSignature, true, false, "signature_matched")
        }
        if (confirmedSendRefresh && searchConfirmed) {
            return Decision(true, currentSignature, true, true, "confirmed_native_ok_same_results")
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
