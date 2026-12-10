package com.example.pokemonivreader.overlayqueue

/**
 * Shared bounded-retry and fail-fast state tracker for GO automation stages.
 *
 * Distinguishes:
 * - Idempotent / verifiable actions (maxRetries = 1): wait [settleFrames] observation(s) after the
 *   action, retry at most once if [canRetryNow] is true, then fail fast after [failFastFrames]
 *   unresolved observations instead of hanging until the 30s stage timeout.
 * - Non-retriable toggles (maxRetries = 0, e.g. favorite star): never re-tap, and fail fast after
 *   [failFastFrames] unresolved observations.
 */
internal class GoStepRecovery(
    private val settleFrames: Int = 1,
    private val maxRetries: Int = 1,
    private val failFastFrames: Int = 2,
) {
    enum class Decision { WAIT, RETRY, FAIL_FAST }

    private var retriesUsed = 0
    private var unresolved = 0

    val retryCount get() = retriesUsed

    fun reset() {
        retriesUsed = 0
        unresolved = 0
    }

    fun noteActionSent() {
        unresolved = 0
    }

    fun observeUnresolved(canRetryNow: Boolean): Decision {
        unresolved++
        if (retriesUsed < maxRetries) {
            if (unresolved <= settleFrames) return Decision.WAIT
            if (canRetryNow) {
                retriesUsed++
                unresolved = 0
                return Decision.RETRY
            }
            return if (unresolved >= settleFrames + failFastFrames) Decision.FAIL_FAST else Decision.WAIT
        }
        return if (unresolved >= failFastFrames) Decision.FAIL_FAST else Decision.WAIT
    }
}

/**
 * Shared foreground grace window for GO workflows so transient system UI
 * (volume slider, bottom toasts/snackbars, brief PiP/YouTube focus) pauses work
 * instead of aborting on the first unfocused frame.
 */
internal class GoForegroundGrace(private val graceMs: Long = 10_000L) {
    private var lostSince: Long? = null

    fun reset() {
        lostSince = null
    }

    fun allow(foreground: Boolean, nowMs: Long): Boolean {
        if (foreground) {
            lostSince = null
            return true
        }
        val since = lostSince ?: nowMs.also { lostSince = it }
        return nowMs - since < graceMs
    }
}
