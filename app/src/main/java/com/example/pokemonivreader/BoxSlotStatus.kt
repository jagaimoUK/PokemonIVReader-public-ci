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

        fun withEarlier(earlier: Observation?): Observation =
            if (earlier?.cp == cp) copy(evidence = evidence + earlier.evidence) else this
    }

    companion object {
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
