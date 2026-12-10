package com.example.pokemonivreader.overlayqueue

import android.os.Handler
import android.os.SystemClock

/** Operates only on the open reader individual. The scanner independently checks its appraisal. */
internal class GoHoldWorkflow(
    handler: Handler,
    private val port: Port,
    val target: GoLearningTarget = GoLearningTarget.PENDING,
    private val expectedCp: Int? = null,
    private val searchHint: GoButtonTemplateStore.PendingSearchHint = GoButtonTemplateStore.PendingSearchHint(),
    private val onSearchLearned: (towardTop: Boolean?, scrolls: Int) -> Unit = { _, _ -> },
    private val remove: Boolean = false,
    private val done: (Result) -> Unit,
) {
    data class Observation(val scene: GoWorkflowPolicy.Scene, val row: GoWorkflowPolicy.Box? = null,
                           val selected: Boolean? = null)
    data class Result(val tagged: Boolean, val stage: Stage, val reason: Reason)
    interface Port {
        fun foreground(): Boolean
        fun appraisalVisible(after: Long): Boolean?
        fun closeAppraisal(result: (Boolean) -> Unit)
        fun scrollPicker(towardTop: Boolean, result: (Boolean) -> Unit) = result(false)
        fun nudgePicker(towardTop: Boolean, result: (Boolean) -> Unit) = scrollPicker(towardTop, result)
        fun observe(result: (Observation?) -> Unit)
        fun tap(box: GoWorkflowPolicy.Box, result: (Boolean) -> Unit): Boolean
        fun exitPicker(): Boolean
        fun event(stage: Stage, event: Event, success: Boolean) {}
    }

    enum class Stage { CLOSE_APPRAISAL, DETAIL, MENU, PICK, VERIFY, SAVE, RETURN, DONE }
    enum class Reason { VERIFIED, TIMEOUT, CHANGED, TAP_REJECTED, CANCELLED, CLOSE_REJECTED }
    enum class Event { CLOSE_APPRAISAL, OBSERVE, TAP, PICKER_BACK, DETAIL_NOT_READY,
        APPRAISAL_STILL_OPEN, IDENTITY_WAIT, MENU_NOT_FOUND, TAG_NOT_FOUND, CHECK_UNKNOWN, SAVE_WAIT, RETURN_WAIT,
        PICKER_SCROLL }
    var stage = Stage.CLOSE_APPRAISAL
        private set
    private val pump = GoInputPump(handler, ::poll)
    private var closed = false
    private var busy = false
    private var deadline = 0L
    private var detail: Pair<Int?, String?>? = null
    private var closeRequestedAt = 0L
    private var observation: Observation? = null
    private var observationAt = 0L
    private var lastWait: Pair<Stage, Event>? = null
    private val goalSelected: Boolean = !remove
    private val menuOpenRecovery = GoStepRecovery(settleFrames = 5, maxRetries = 1, failFastFrames = 5)
    private val tagOpenRecovery = GoStepRecovery(settleFrames = 5, maxRetries = 1, failFastFrames = 5)
    private val verifyRecovery = GoStepRecovery(settleFrames = 8, maxRetries = 1, failFastFrames = 6)
    private val returnRecovery = GoStepRecovery(settleFrames = 6, maxRetries = 1, failFastFrames = 6)
    private val foregroundGrace = GoForegroundGrace(10_000L)

    private fun isGoalReached(hasRibbon: Boolean): Boolean = if (remove) !hasRibbon else hasRibbon

    private var pickerMisses = 0
    private var unknownCheckMisses = 0
    private var firstScrolls = 0
    private var secondScrolls = 0
    private var firstDone = false
    private var secondDone = false
    private var pickerObserved = false
    private var lastSearchTowardTop: Boolean? = null
    private var lastDirectionScrolls = 0
    private var nextPickerObservationAt = 0L
    private var scrollBudgetStarted = false
    private var beforeScroll: List<Pair<String, Int>>? = null

    fun start() {
        if (!port.foreground()) { finish(Reason.CHANGED); return }
        deadline = SystemClock.elapsedRealtime() + 3_000L
        pump.wake()
    }

    fun cancel() = finish(Reason.CANCELLED)

    private fun finish(reason: Reason) {
        if (closed) return
        closed = true
        pump.close()
        val endedAt = stage
        stage = Stage.DONE
        if (reason == Reason.VERIFIED && pickerObserved) {
            onSearchLearned(lastSearchTowardTop, lastDirectionScrolls)
        }
        // Only dismiss a freshly observed, single-individual picker that this run opened.
        if (reason == Reason.TIMEOUT && endedAt in setOf(Stage.PICK, Stage.VERIFY, Stage.SAVE, Stage.RETURN) &&
            observation?.scene?.tagPickerCount == 1 && SystemClock.elapsedRealtime() - observationAt <= 1200 &&
            port.foreground()) {
            port.event(endedAt, Event.PICKER_BACK, port.exitPicker())
        }
        done(Result(reason == Reason.VERIFIED, endedAt, reason))
    }

    private fun poll() {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        if (!port.foreground()) {
            if (!foregroundGrace.allow(false, now)) { finish(Reason.CHANGED); return }
            deadline = maxOf(deadline, now + 5_000L)
            pump.schedule(450)
            return
        }
        foregroundGrace.allow(true, now)
        if (now >= deadline) { finish(Reason.TIMEOUT); return }
        pump.schedule(350)
        if (busy || SystemClock.elapsedRealtime() < nextPickerObservationAt) return
        if (stage == Stage.CLOSE_APPRAISAL) {
            if (port.appraisalVisible(0L) != true) {
                waitFor(Event.DETAIL_NOT_READY)
                return
            }
            closeRequestedAt = SystemClock.elapsedRealtime()
            busy = true
            port.closeAppraisal { completed ->
                busy = false
                if (closed) return@closeAppraisal
                port.event(stage, Event.CLOSE_APPRAISAL, completed)
                if (completed) next(Stage.DETAIL, 25_000L) else finish(Reason.CLOSE_REJECTED)
            }
            return
        }
        if (stage == Stage.DETAIL && port.appraisalVisible(closeRequestedAt) != false) {
            waitFor(Event.APPRAISAL_STILL_OPEN)
            return
        }
        busy = true
        port.observe { next ->
            busy = false
            if (closed) return@observe
            val observedNow = SystemClock.elapsedRealtime()
            if (!port.foreground()) {
                if (!foregroundGrace.allow(false, observedNow)) { finish(Reason.CHANGED); return@observe }
                pump.schedule(450)
                return@observe
            }
            foregroundGrace.allow(true, observedNow)
            observation = next
            observationAt = SystemClock.elapsedRealtime()
            if (next == null) waitFor(Event.OBSERVE)
            else if (stage != Stage.DETAIL || port.appraisalVisible(closeRequestedAt) == false) accept(next)
        }
    }

    private fun next(value: Stage, timeoutMs: Long = 15_000L, resetRecovery: Boolean = true) {
        stage = value
        deadline = SystemClock.elapsedRealtime() + timeoutMs
        lastWait = null
        if (resetRecovery) {
            menuOpenRecovery.reset()
            tagOpenRecovery.reset()
            verifyRecovery.reset()
            returnRecovery.reset()
        }
    }

    private fun waitFor(event: Event) {
        val key = stage to event
        if (lastWait != key) port.event(stage, event, false)
        lastWait = key
    }

    private fun tap(box: GoWorkflowPolicy.Box?, destination: Stage, resetRecovery: Boolean = true) {
        if (box == null || !port.foreground()) return
        busy = true
        val startedAt = stage
        if (!port.tap(box) { completed ->
                busy = false
                if (!closed) {
                    port.event(startedAt, Event.TAP, completed)
                    if (completed) next(destination, resetRecovery = resetRecovery)
                    else finish(Reason.TAP_REJECTED)
                }
            }) {
            busy = false
            port.event(startedAt, Event.TAP, false)
            finish(Reason.TAP_REJECTED)
        }
    }

    private fun accept(o: Observation) {
        val s = o.scene
        if (s.keyboard || (s.list && !s.tagList) || s.rename || s.searchSuggestions ||
            (s.tagList && s.tagPickerCount != null && s.tagPickerCount != 1)) {
            finish(Reason.CHANGED); return
        }
        val hasRibbon = s.detail && !s.tagList && s.lines.any {
            target.accepts(it.text) &&
                it.box.cy > s.height * .46f && it.box.cy < s.height * .68f
        }
        when (stage) {
            Stage.DETAIL -> if (s.detail && !s.tagList) {
                val identity = s.cp to GoWorkflowPolicy.nameOnDetail(s)
                val before = detail
                val knownCp = before?.first ?: expectedCp
                val knownName = before?.second
                val currentName = identity.second
                if (knownCp != null && s.cp != null && knownCp != s.cp) { finish(Reason.CHANGED); return }
                val compatible = before != null &&
                    (knownName == null || currentName == null ||
                        GoWorkflowPolicy.normalized(knownName) == GoWorkflowPolicy.normalized(currentName))
                detail = if (compatible) (knownCp ?: s.cp) to (knownName ?: currentName) else identity
                if (compatible) {
                    if (isGoalReached(hasRibbon)) finish(Reason.VERIFIED)
                    else if (s.menu != null) tap(s.menu, Stage.MENU) else waitFor(Event.MENU_NOT_FOUND)
                } else waitFor(Event.IDENTITY_WAIT)
            } else waitFor(Event.DETAIL_NOT_READY)
            Stage.MENU -> if (!s.tagList) {
                when {
                    s.tag != null -> tap(s.tag, Stage.PICK)
                    s.detail && s.menu != null -> when (menuOpenRecovery.observeUnresolved(canRetryNow = true)) {
                        GoStepRecovery.Decision.RETRY -> tap(s.menu, Stage.MENU, resetRecovery = false)
                        GoStepRecovery.Decision.FAIL_FAST -> finish(Reason.TIMEOUT)
                        GoStepRecovery.Decision.WAIT -> waitFor(Event.TAG_NOT_FOUND)
                    }
                    else -> waitFor(Event.TAG_NOT_FOUND)
                }
            }
            Stage.PICK -> {
                if (s.tagList && s.tagPickerCount == 1) pickerObserved = true
                when {
                    !s.tagList && s.tag != null -> when (tagOpenRecovery.observeUnresolved(canRetryNow = true)) {
                        GoStepRecovery.Decision.RETRY -> tap(s.tag, Stage.PICK, resetRecovery = false)
                        GoStepRecovery.Decision.FAIL_FAST -> finish(Reason.TIMEOUT)
                        GoStepRecovery.Decision.WAIT -> waitFor(Event.TAG_NOT_FOUND)
                    }
                    !s.tagList || s.tagPickerCount != 1 -> waitFor(Event.TAG_NOT_FOUND)
                    o.row == null -> {
                        unknownCheckMisses = 0
                        searchPicker(s)
                    }
                    o.selected == goalSelected -> {
                        unknownCheckMisses = 0
                        next(Stage.SAVE)
                    }
                    o.selected == !goalSelected -> {
                        unknownCheckMisses = 0
                        tap(o.row, Stage.VERIFY)
                    }
                    s.height > 0 && o.row.bottom > s.height * .72f && !(firstDone && secondDone) &&
                        ++unknownCheckMisses >= 2 -> {
                        unknownCheckMisses = 0
                        nudgePicker(towardTop = false)
                    }
                    else -> waitFor(Event.CHECK_UNKNOWN)
                }
            }
            Stage.VERIFY -> when {
                s.tagPickerCount == 1 && o.selected == goalSelected -> next(Stage.SAVE)
                s.tagList && s.tagPickerCount == 1 && o.row != null && o.selected == !goalSelected ->
                    when (verifyRecovery.observeUnresolved(canRetryNow = true)) {
                        GoStepRecovery.Decision.RETRY -> tap(o.row, Stage.VERIFY, resetRecovery = false)
                        GoStepRecovery.Decision.FAIL_FAST -> finish(Reason.TIMEOUT)
                        GoStepRecovery.Decision.WAIT -> waitFor(Event.CHECK_UNKNOWN)
                    }
                else -> waitFor(Event.CHECK_UNKNOWN)
            }
            Stage.SAVE -> if (s.tagPickerCount == 1 && o.selected == goalSelected && s.tagDone != null)
                tap(s.tagDone, Stage.RETURN) else waitFor(Event.SAVE_WAIT)
            Stage.RETURN -> if (s.detail && !s.tagList && isGoalReached(hasRibbon)) {
                val before = detail
                val name = GoWorkflowPolicy.nameOnDetail(s)
                if ((before?.first != null && s.cp == null) || (before?.second != null && name == null))
                    waitFor(Event.RETURN_WAIT)
                else if ((before?.first != null && s.cp != before.first) ||
                    (before?.second != null && name != null &&
                        GoWorkflowPolicy.normalized(name) != GoWorkflowPolicy.normalized(before.second!!))) finish(Reason.CHANGED)
                else finish(Reason.VERIFIED)
            } else if (s.tagList && s.tagPickerCount == 1 && o.selected == goalSelected && s.tagDone != null) {
                when (returnRecovery.observeUnresolved(canRetryNow = true)) {
                    GoStepRecovery.Decision.RETRY -> tap(s.tagDone, Stage.RETURN, resetRecovery = false)
                    GoStepRecovery.Decision.FAIL_FAST -> finish(Reason.TIMEOUT)
                    GoStepRecovery.Decision.WAIT -> waitFor(Event.RETURN_WAIT)
                }
            } else waitFor(Event.RETURN_WAIT)
            Stage.CLOSE_APPRAISAL, Stage.DONE -> Unit
        }
    }

    private fun maxScrollsFor(towardTop: Boolean): Int =
        if (towardTop) MAX_UP_SCROLLS else MAX_DOWN_SCROLLS

    private fun dispatchPickerSwipe(towardTop: Boolean, nudge: Boolean) {
        busy = true
        val callback: (Boolean) -> Unit = { completed ->
            busy = false
            if (!closed) {
                port.event(stage, Event.PICKER_SCROLL, completed)
                if (completed) {
                    if (!scrollBudgetStarted) {
                        scrollBudgetStarted = true
                        deadline = SystemClock.elapsedRealtime() + 45_000L
                    }
                    nextPickerObservationAt = SystemClock.elapsedRealtime() + 260L
                } else {
                    firstDone = true
                    secondDone = true
                }
            }
        }
        if (nudge) port.nudgePicker(towardTop, callback) else port.scrollPicker(towardTop, callback)
    }

    private fun nudgePicker(towardTop: Boolean) {
        waitFor(Event.CHECK_UNKNOWN)
        dispatchPickerSwipe(towardTop, nudge = true)
    }

    private fun searchPicker(scene: GoWorkflowPolicy.Scene) {
        waitFor(Event.TAG_NOT_FOUND)
        if (firstDone && secondDone) return
        val firstDir = searchHint.preferredTowardTop ?: true
        val secondDir = !firstDir
        val rows = scene.lines
            .filter { it.box.cy in (scene.height * .24f).toInt()..(scene.height * .78f).toInt() }
            .map { GoWorkflowPolicy.normalized(it.text) to it.box.cy / 12 }
            .distinct()
            .sortedWith(compareBy({ it.second }, { it.first }))
        if (rows.isEmpty() && ++pickerMisses < 2) return
        pickerMisses = 0
        if (rows.isNotEmpty() && rows == beforeScroll) {
            if (!firstDone && lastSearchTowardTop == firstDir) {
                firstDone = true
            } else {
                secondDone = true
                return
            }
        }
        val towardTop = when {
            !firstDone && firstScrolls < maxScrollsFor(firstDir) -> {
                firstScrolls++
                lastDirectionScrolls = firstScrolls
                firstDir
            }
            !firstDone -> {
                firstDone = true
                if (secondScrolls >= maxScrollsFor(secondDir)) {
                    secondDone = true
                    return
                }
                secondScrolls++
                lastDirectionScrolls = secondScrolls
                secondDir
            }
            !secondDone && secondScrolls < maxScrollsFor(secondDir) -> {
                secondScrolls++
                lastDirectionScrolls = secondScrolls
                secondDir
            }
            else -> {
                secondDone = true
                return
            }
        }
        lastSearchTowardTop = towardTop
        beforeScroll = rows
        dispatchPickerSwipe(towardTop, nudge = false)
    }

    companion object {
        const val SCANNER_TIMEOUT_MS = 140_000L
        private const val MAX_UP_SCROLLS = 4
        private const val MAX_DOWN_SCROLLS = 10
    }
}

/** Held individuals stay out of generated queries using #pending. */
internal object GoHoldSearch {
    const val TAG = "pending"
    const val LEGACY_TAG = "pending"

    fun exclude(query: String): String {
        val parts = query.split('&').map { it.trim() }
        val missing = listOf("!#$TAG").filterNot { filter -> parts.any { it.equals(filter, ignoreCase = true) } }
        return (listOf(query) + missing).joinToString("&")
    }
}
