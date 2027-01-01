package com.example.pokemonivreader

/** Display selection only. No writes, no trainer identity or tournament effects. */
internal object BattleSaveSelection {
    data class Row(
        val id:String,val fromUs:Long,val toUs:Long,
        val kind:BattleTrainerSaveList.Kind,val duplicatePending:Boolean=false,
        val excluded:Boolean=false,
    ) {
        val eligible get()=!excluded&&kind!=BattleTrainerSaveList.Kind.RESULT_ONLY
    }
    fun eligible(rows:List<Row>):Set<String> {
        require(rows.map{it.id}.distinct().size==rows.size)
        require(rows.all{it.id.isNotBlank()&&it.fromUs>=0&&it.toUs>it.fromUs})
        return rows.filter{it.eligible}.map{it.id}.toSet()
    }
    fun reconcile(selected:Set<String>,rows:List<Row>):Set<String> = selected.intersect(eligible(rows))
    fun toggle(selected:Set<String>,id:String,rows:List<Row>):Set<String> {
        val current=reconcile(selected,rows)
        if(id !in eligible(rows))return current
        return if(id in current)current-id else current+id
    }
    fun all(rows:List<Row>):Set<String> = eligible(rows)
    fun targets(selected:Set<String>,rows:List<Row>):List<Row> {
        val allowed=reconcile(selected,rows)
        return rows.filter{it.id in allowed}.sortedWith(compareBy<Row>{it.fromUs}.thenBy{it.toUs})
    }
}
