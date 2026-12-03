package com.example.pokemonivreader.overlayqueue

import android.content.SharedPreferences

/** The current row is navigation. Only a successful GO result completes a cleanup row. */
internal class CleanupProgress(private val prefs: SharedPreferences, key: String) {
    private val doneKey = "${key}_done"
    private val heldKey = "${key}_held"
    private val done = prefs.getStringSet(doneKey, emptySet()).orEmpty().toMutableSet()
    private val held = prefs.getStringSet(heldKey, emptySet()).orEmpty().toMutableSet()

    fun isComplete(key: String) = key in done
    fun isHeld(key: String?) = key != null && key in held

    fun hold(key: String): Boolean {
        if (key in held) return true
        val updated = held + key
        if (!prefs.edit().putStringSet(heldKey, updated).commit()) return false
        held.add(key)
        return true
    }

    fun complete(key: String): Boolean {
        if (!prefs.edit().putStringSet(doneKey, done + key).putStringSet(heldKey, held - key).commit()) return false
        done.add(key)
        held.remove(key)
        return true
    }
}
