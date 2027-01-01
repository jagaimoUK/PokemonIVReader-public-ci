package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test
class BattlePartialReviewEnvelopeTest {
    private val inner = """{"schema":"battle_video_review_v2","stream":{"boundary":"manual"},"events":[],"windows":[],"engine":null}"""
    @Test fun enclosingSchemaDistinctAndInnerByteStable(){
        val s=BattlePartialReviewEnvelope.wrap(inner,BattlePartialReviewEnvelope.EndKind.RESULT_OBSERVED).decodeToString()
        assertTrue(s.startsWith("""{"schema":"battle_video_partial_review_v1","""))
        assertTrue(s.endsWith(""""observation":$inner}"""))
        assertTrue(s.contains(""""complete_match":false"""))
        assertTrue(s.contains(""""start_exact_us":null,"end_exact_us":null"""))
        assertTrue(s.contains(""""own_team_order":[null,null,null],"opponent_team_order":[null,null,null],"outcome":null"""))
    }
    @Test fun manipulatedRangeDoesNotClaimObservedStartOrResult(){
        val s=BattlePartialReviewEnvelope.wrap(inner,BattlePartialReviewEnvelope.EndKind.REVIEWED_RANGE).decodeToString()
        assertTrue(s.contains(""""start_observed":false,"end_observed":false"""))
        assertTrue(s.contains(""""start_kind":"reviewed_range","end_kind":"reviewed_range""""))
    }
    @Test fun sizeLimitRetained(){
        val tooBig="{"+" ".repeat(240_000)+"}"
        assertThrows(IllegalArgumentException::class.java){BattlePartialReviewEnvelope.wrap(tooBig,BattlePartialReviewEnvelope.EndKind.LAST_HUD)}
    }
}
