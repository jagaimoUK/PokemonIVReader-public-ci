package com.example.pokemonivreader

import org.junit.Assert.*
import org.junit.Test

class SystemToastPolicyTest {
    private class Fake(var mode: ToastMode? = ToastMode.ALLOW) : SystemToastAccess, ToastJournal {
        var saved: ToastReceipt? = null
        var savedOk = true
        var writeOk = true
        var external: ToastMode? = null
        var writes = 0
        override fun read(user: Int) = mode
        override fun compareAndSet(user: Int, before: ToastMode, after: ToastMode): Boolean {
            writes++
            external?.let { mode = it }
            if (!writeOk || mode != before) return false
            mode = after
            return true
        }
        override fun get() = saved
        override fun put(receipt: ToastReceipt) { check(savedOk); saved = receipt }
        override fun clear() { saved = null }
    }
    private fun Fake.run(action: ToastAction, user: Int = 0) = SystemToastPolicy(this, this).perform(user, action)

    @Test fun parserAcceptsObservedFormatAndAbsentOverride() {
        assertEquals(ToastMode.ALLOW, parseToastMode("TOAST_WINDOW: allow; time=+989ms ago (running)"))
        assertEquals(ToastMode.IGNORE, parseToastMode("TOAST_WINDOW: ignore"))
        assertEquals(ToastMode.DEFAULT, parseToastMode("No operations.\n"))
        assertNull(parseToastMode("ERROR: invalid package"))
        assertNull(parseToastMode("TOAST_WINDOW: strange"))
        assertNull(parseToastMode("TOAST_WINDOW: allow\nTOAST_WINDOW: ignore"))
        assertNull(parseToastMode("Uid mode: TOAST_WINDOW: allow\nTOAST_WINDOW: ignore"))
    }
    @Test fun suppressionIsExplicitAndOriginalSurvivesNewPolicyInstance() {
        val state = Fake(ToastMode.DEFAULT)
        assertEquals(ToastMode.DEFAULT, state.run(ToastAction.READ).mode)
        assertEquals(0, state.writes)
        assertEquals(ToastMode.IGNORE, state.run(ToastAction.SUPPRESS).mode)
        assertEquals(ToastReceipt(0, ToastMode.DEFAULT), state.saved)
        state.run(ToastAction.SUPPRESS)
        assertEquals(1, state.writes)
        assertEquals(ToastMode.DEFAULT, state.run(ToastAction.RESTORE).mode)
        assertNull(state.saved)
    }
    @Test fun preexistingIgnoreDoesNotInventOriginalAndCanExplicitlyAllow() {
        val state = Fake(ToastMode.IGNORE)
        state.run(ToastAction.SUPPRESS)
        state.run(ToastAction.RESTORE)
        assertEquals(0, state.writes)
        assertNull(state.saved)
        assertEquals(ToastMode.ALLOW, state.run(ToastAction.ALLOW).mode)
        state.mode = ToastMode.DENY
        assertEquals(ToastMode.DENY, state.run(ToastAction.ALLOW).mode)
        assertEquals(1, state.writes)
    }
    @Test fun noModeAndJournalFailureCannotChangeDevice() {
        val state = Fake(null)
        state.run(ToastAction.SUPPRESS)
        assertEquals(0, state.writes)
        state.mode = ToastMode.ALLOW
        state.savedOk = false
        assertThrows(IllegalStateException::class.java) { state.run(ToastAction.SUPPRESS) }
        assertEquals(0, state.writes)
    }
    @Test fun conflictAndWrongUserNeverOverwrite() {
        val state = Fake(ToastMode.IGNORE).apply { saved = ToastReceipt(0, ToastMode.ALLOW) }
        state.run(ToastAction.RESTORE, 10)
        assertEquals(0, state.writes)
        state.mode = ToastMode.DENY
        state.run(ToastAction.RESTORE)
        assertEquals(0, state.writes)
        assertEquals(ToastReceipt(0, ToastMode.ALLOW), state.saved)
    }
    @Test fun failingRestoreAndRebootRetainJournal() {
        val state = Fake()
        state.run(ToastAction.SUPPRESS)
        state.writeOk = false
        assertEquals(ToastMode.IGNORE, state.run(ToastAction.RESTORE).mode)
        assertNotNull(state.saved)
        state.mode = ToastMode.ALLOW // Device restored independently.
        state.run(ToastAction.RESTORE)
        assertNull(state.saved)
    }
    @Test fun compareAtWriteRejectsChangedMode() {
        val state = Fake().apply { external = ToastMode.DENY }
        assertEquals(ToastMode.DENY, state.run(ToastAction.SUPPRESS).mode)
        assertEquals(ToastReceipt(0, ToastMode.ALLOW), state.saved)
    }
}
