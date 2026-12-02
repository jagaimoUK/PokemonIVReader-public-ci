package com.example.pokemonivreader.overlayqueue

internal enum class GoIndividualChecks(val label: String) {
    NONE("なし"), RELAXED("ゆるめ"), STRICT("厳しめ");

    fun eligibleCp(observed: Int?, expected: Int?): Boolean = when (this) {
        NONE -> true
        RELAXED -> observed == null || observed == expected
        STRICT -> observed != null && observed == expected
    }

    fun needsIvs(candidates: Int): Boolean = this == STRICT || (this == RELAXED && candidates > 1)

    fun acceptsSavedName(observed: String?, matches: Boolean): Boolean = when (this) {
        NONE -> true
        RELAXED -> observed == null || matches
        STRICT -> matches
    }

    companion object {
        fun fromPreference(value: String?): GoIndividualChecks =
            entries.firstOrNull { it.name == value } ?: RELAXED
    }
}
