package com.example.pokemonivreader
import org.junit.Assert.*
import org.junit.Test
import com.example.pokemonivreader.BattleClipTransportPlan.Source
import com.example.pokemonivreader.BattleClipTransportPlan.Gop
import com.example.pokemonivreader.BattleClipTransportPlan.Range
import com.example.pokemonivreader.BattleClipTransportPlan.Measured

class BattleClipTransportPlanTest {
    private val clip = BattleClipPlan.resolve(1100,2800,4000,1000,3000)
    private val s=Source("synthetic-match","a".repeat(64),clip,true,40,80)
    private val g=(0 until 4).map{i->Gop(Range(1000L+500*i,1500L+500*i),40,10,20,true,true)}
    private fun plan()=BattleClipTransportPlan.plan(s,g,10,100)
    @Test fun scoreAndContext() {
        val p=plan()
        assertEquals(clip,p.source.clip)
        assertEquals(listOf(Range(1000,2000),Range(2000,3000)),p.parts.map{it.media})
        assertEquals(listOf(Range(1100,2000),Range(2000,2800)),p.parts.map{it.score})
        assertTrue(p.parts.all{it.matchId==s.matchId&&it.parentSha==s.parentSha&&it.estimatedBytes==90L})
        assertEquals(40L,p.parts.sumOf{it.videoCount})
        assertEquals(80L,p.parts.sumOf{it.audioCount})
        val q=BattleClipTransportPlan.plan(s.copy(clip=BattleClipPlan(1500,2500,1000,3000)),g,10,50)
        assertEquals(listOf(null,Range(1500,2000),Range(2000,2500),null),q.parts.map{it.score})
    }
    @Test fun incompleteIndexRefused() {
        for (bad in listOf(g.dropLast(1),g.reversed(),g.mapIndexed{i,x->if(i==1)x.copy(complete=false)else x},g.mapIndexed{i,x->if(i==1)x.copy(sync=false)else x})) {
            assertThrows(IllegalArgumentException::class.java){BattleClipTransportPlan.plan(s,bad,10,100)}
        }
        assertThrows(IllegalArgumentException::class.java){BattleClipTransportPlan.plan(s.copy(indexComplete=false),g,10,100)}
        assertThrows(IllegalArgumentException::class.java){BattleClipTransportPlan.plan(s.copy(audioCount=81),g,10,100)}
    }
    @Test fun capAndGopRefusal() {
        assertThrows(IllegalArgumentException::class.java){BattleClipTransportPlan.plan(s,g,11,50)}
        assertThrows(IllegalArgumentException::class.java){BattleClipTransportPlan.plan(s,g,10,BattleClipTransportPlan.MAX_BYTES+1)}
        assertEquals(4,BattleClipTransportPlan.plan(s,g,10,50).parts.size)
    }
    @Test fun measuredCompleteAndUnique() {
        val p=plan()
        val m=p.parts.map{Measured(it.index,it.matchId,it.parentSha,(it.index+1).toString().repeat(64),99,true)}
        BattleClipTransportPlan.validateMeasured(p,m)
        for (bad in listOf(m.dropLast(1),m.reversed(),listOf(m[0],m[0]),listOf(m[0].copy(actualBytes=101),m[1]),listOf(m[0].copy(packetCoverageVerified=false),m[1]),listOf(m[0].copy(parentSha="b".repeat(64)),m[1]),listOf(m[0].copy(matchId="other"),m[1]))) {
            assertThrows(IllegalArgumentException::class.java){BattleClipTransportPlan.validateMeasured(p,bad)}
        }
    }
}
