package com.example.pokemonivreader

/**
 * Optional connection to a confirmed evaluation-only control. A null connection
 * omits the setting rather than showing a switch that cannot affect evaluation.
 * This interface must never rewrite the observed BOX/IV/history status.
 */
internal data class BoxPurifiedEvaluationSetting(
    val isEnabled: () -> Boolean,
    val setEnabled: (Boolean) -> Unit,
)
