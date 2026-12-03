package com.example.pokemonivreader.overlayqueue

import android.content.SharedPreferences

/** The current row is navigation. Only a successful GO result completes a cleanup row. */
internal class CleanupProgress(private val prefs: SharedPreferences, key: String) {
    private val doneKey = "${key}_done"
    private val heldKey = "${key}_held"
    private val done = prefs.getStringSet(doneKey, emptySet()).orEmpty().toMutableSet()
    private val held = prefs.getStringSet(heldKey, emptySet()).orEmpty().toMutableSet()

    fun isComplete(index: Int) = index.toString() in done
    fun firstHeld() = held.mapNotNull(String::toIntOrNull).minOrNull()
    val heldCount get() = held.size

    fun hold(index: Int): Boolean {
        val key = index.toString()
        if (key in held) return true
        val updated = held + key
        if (!prefs.edit().putStringSet(heldKey, updated).commit()) return false
        held.add(key)
        return true
    }

    fun complete(index: Int): Boolean {
        val key = index.toString()
        if (!prefs.edit().putStringSet(doneKey, done + key).putStringSet(heldKey, held - key).commit()) return false
        done.add(key)
        held.remove(key)
        return true
    }
}
