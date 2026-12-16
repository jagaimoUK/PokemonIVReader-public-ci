package com.example.pokemonivreader

/** BOX image evidence is advisory and separate from the appraisal result. */
internal enum class BoxSlotStatus(val label: String) {
    NORMAL("通常"),
    SHADOW("シャドウ"),
    PURIFIED("リトレーン済み"),
    UNKNOWN("判定不能");

    data class Observation(
        val cp: Int, val evidence: Set<BoxSlotStatus>,
        val manualStatus: BoxSlotStatus? = null,
    ) {
        val hint: BoxSlotStatus
            get() = manualStatus ?: evidence.singleOrNull() ?: UNKNOWN

        fun badge(): ShadowRecognizer.BoxEvidence? =
            when {
                manualStatus == NORMAL -> ShadowRecognizer.BoxEvidence.MANUAL_NORMAL
                manualStatus == SHADOW -> ShadowRecognizer.BoxEvidence.SHADOW
                manualStatus == PURIFIED -> ShadowRecognizer.BoxEvidence.PURIFIED
                SHADOW in evidence && PURIFIED in evidence -> ShadowRecognizer.BoxEvidence.CONFLICT
                SHADOW in evidence -> ShadowRecognizer.BoxEvidence.SHADOW
                PURIFIED in evidence -> ShadowRecognizer.BoxEvidence.PURIFIED
                else -> null
            }

        fun withEarlier(earlier: Observation?): Observation =
            when {
                earlier?.cp != cp -> this
                manualStatus != null -> this
                earlier.manualStatus != null -> earlier
                else -> copy(evidence = evidence + earlier.evidence)
            }
    }

    companion object {
        fun forReverseCapture(
            observations: Map<Int, Observation>,
            cps: List<Int?>,
            index: Int,
            positionVerified: Boolean = true,
            reopenedBadgeCps: Set<Int> = emptySet(),
            freshBadgeSlots: Map<Int, Int> = emptyMap(),
        ): ShadowRecognizer.BoxEvidence? {
            val expected = cps.getOrNull(index) ?: return null
            if (observations.isEmpty()) return null
            if (expected in reopenedBadgeCps && freshBadgeSlots[index] != expected)
                return ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT
            if (!positionVerified) {
                // CP can flag that a fixed-mode guess is unsafe. It cannot identify a slot.
                return ShadowRecognizer.BoxEvidence.AMBIGUOUS_SLOT.takeIf {
                    observations.any { (slot, observed) ->
                        observed.cp == expected && cps.getOrNull(slot) == expected && observed.badge() != null
                    }
                }
            }
            return observations[index]?.takeIf { it.cp == expected }?.badge()
        }
        /** One new badge cannot clear a stored contradiction or replace a manual status. */
        fun savedStatusRefresh(cp: Int, earlier: Observation?, observed: Observation?): BoxSlotStatus? {
            val status = observed?.takeIf { it.cp == cp }?.hint
            if (status != SHADOW && status != PURIFIED) return null
            if (earlier?.manualStatus != null || earlier?.badge() == ShadowRecognizer.BoxEvidence.CONFLICT) return null
            val oldStatus = earlier?.hint
            return status.takeUnless { (oldStatus == SHADOW || oldStatus == PURIFIED) && oldStatus != status }
        }

        /** CP layout cannot distinguish swapped members of a reopened duplicate group. */
        fun duplicateBadgeCps(cps: List<Int?>, slots: Map<Int, Observation>): Set<Int> {
            val counts = cps.filterNotNull().groupingBy { it }.eachCount()
            return checkpointEvidence(cps, slots).values.mapNotNullTo(mutableSetOf()) {
                it.cp.takeIf { cp -> (counts[cp] ?: 0) > 1 }
            }
        }

        fun checkpointEvidence(cps: List<Int?>, slots: Map<Int, Observation>): Map<Int, Observation> =
            slots.filter { (index, observed) ->
                cps.getOrNull(index) == observed.cp && observed.badge() != null
            }

        /**
         * Display-only badge symbol for the BOX minimap. Kept strictly separate from
         * [forReverseCapture] entity trust so UI continuity never inflates saved IV trust.
         */
        fun displayBadge(
            collectedCps: List<Int?>,
            index: Int,
            excludedSlots: Set<Int>,
            savedHistoryStatuses: Map<Int, BoxSlotStatus>,
            slotStatuses: Map<Int, Observation>,
            unverifiedStatusSlots: Set<Int>,
        ): String? {
            val cp = collectedCps.getOrNull(index) ?: return null
            if (index in excludedSlots) return null
            if (index in savedHistoryStatuses) return when (savedHistoryStatuses[index]) {
                SHADOW -> "🔥"
                PURIFIED -> "✦"
                else -> null
            }
            val badge = slotStatuses[index]?.takeIf { it.cp == cp }?.badge()
            if (index in unverifiedStatusSlots) return null
            return when (badge) {
                ShadowRecognizer.BoxEvidence.SHADOW -> "🔥"
                ShadowRecognizer.BoxEvidence.PURIFIED -> "✦"
                else -> null
            }
        }

        // A detector supplies positive evidence for this card only. A missing
        // marker is insufficient evidence for NORMAL.
        fun observe(
            rows: List<BoxGridCpReader.BoxRow>,
            detect: (BoxGridCpReader.Slot) -> Set<BoxSlotStatus>,
        ): Map<BoxGridCpReader.Slot, Observation> = buildMap {
            rows.forEachIndexed { row, value ->
                value.cps.forEachIndexed { column, cp ->
                    if (cp != null) {
                        val slot = BoxGridCpReader.Slot(row, column)
                        put(slot, Observation(cp, detect(slot) - UNKNOWN))
                    }
                }
            }
        }
    }
}
