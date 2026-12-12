package com.example.pokemonivreader

/** BOX image evidence is advisory and separate from the appraisal result. */
internal enum class BoxSlotStatus(val label: String) {
    NORMAL("通常"),
    SHADOW("シャドウ"),
    PURIFIED("リトレーン済み"),
    UNKNOWN("判定不能");

    data class Observation(val cp: Int, val evidence: Set<BoxSlotStatus>) {
        val hint: BoxSlotStatus
            get() = evidence.singleOrNull() ?: UNKNOWN

        fun appraisalMarkers(expectedCp: Int?): Set<ShadowRecognizer.State> {
            if (cp != expectedCp) return emptySet()
            return buildSet {
                if (SHADOW in evidence) add(ShadowRecognizer.State.SHADOW)
                if (PURIFIED in evidence) add(ShadowRecognizer.State.PURIFIED)
            }
        }

        fun withEarlier(earlier: Observation?): Observation =
            if (earlier?.cp == cp) copy(evidence = evidence + earlier.evidence) else this
    }

    companion object {
        fun forReverseCapture(observed: Observation?, cps: List<Int?>, index: Int): Observation? {
            val expected = cps.getOrNull(index) ?: return null
            // CP is used only to reject ambiguous sequences, never to look up a different slot.
            return observed?.takeIf { it.cp == expected && cps.count { cp -> cp == expected } == 1 }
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
