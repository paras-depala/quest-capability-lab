package dev.quest.assistant

import org.json.JSONArray

/** Runs only after an explicit spoken series request misses exact catalogue lookup.
 * Search fragments retrieve candidates. Only the full title can select one. */
internal object SpokenSeries {
    data class Candidate(val id:String,val name:String)
    data class Pick(val winner:Candidate?=null,val ambiguous:Boolean=false)
    private val generic=setOf("with","from","this","that","what","into","show","series","anime","please","watch","play","about","episode","season","movie","the")
    private val restricted=Regex("""\b(?:not|never|cancel|instead|except|without|then|don t|season|episode|part|volume|version|remake)\b""")
    private val qualifier=Regex("""\b(?:[0-9]+|[ivx]+|one|two|three|four|five|six|seven|eight|nine|ten|us|uk|new|original|first|last|next)\b""")
    private fun anchors(words:String)=words.split(' ').filter{it.length>=4&&it !in generic&&it.all(Char::isLetter)}.distinct()
    fun searches(title:String):List<String>{
        val words=MediaRules.normalized(title)
        if(!EpisodeTool.validTitle(title)||restricted.containsMatchIn(words)||words.replace(" ","").length<9)return emptyList()
        val keys=anchors(words)
        if(keys.isEmpty())return emptyList()
        return listOf(keys.last(),keys.first()).distinct().filter{it!=words}
    }

    private fun distance(a:String,b:String):Int{
        val row=IntArray(b.length+1){it}
        for(i in a.indices){
            var diagonal=row[0]
            row[0]=i+1
            for(j in b.indices){
                val old=row[j+1]
                row[j+1]=minOf(old+1,row[j]+1,diagonal+if(a[i]==b[j])0 else 1)
                diagonal=old
            }
        }
        return row.last()
    }

    fun choose(title:String,rows:List<Candidate>):Pick{
        val input=MediaRules.normalized(title)
        val compact=input.replace(" ","")
        if(searches(title).isEmpty())return Pick()
        val ranked=rows.distinct().mapNotNull{row->
            if(!StremioEpisodeRules.validId(row.id)||!EpisodeTool.validTitle(row.name))return@mapNotNull null
            val other=MediaRules.normalized(row.name).replace(" ","")
            val length=maxOf(compact.length,other.length)
            if(minOf(compact.length,other.length)*100<length*70)return@mapNotNull null
            row to (100-distance(compact,other)*100/length)
        }.sortedByDescending{it.second}
        val (best,score)=ranked.firstOrNull()?:return Pick()
        val name=MediaRules.normalized(best.name)
        if(score < (if(compact.length>=18)80 else 89))return Pick()
        if(ranked.drop(1).any{score-it.second<9})return Pick(ambiguous=true)
        fun tags(s:String)=qualifier.findAll(s).map{it.value}.toList()
        if(tags(input)!=tags(name)||restricted.containsMatchIn(name))return Pick()
        if(input.startsWith("$name ")||name.startsWith("$input ")||input.endsWith(" $name")||name.endsWith(" $input"))return Pick()
        if(anchors(input).intersect(anchors(name).toSet()).isEmpty())return Pick()
        return Pick(best)
    }

    fun candidates(rows:JSONArray):List<Candidate>{
        require(rows.length()<=100)
        return (0 until rows.length()).mapNotNull{i->
            val row=rows.optJSONObject(i)?:return@mapNotNull null
            val id=row.optString("id")
            val name=row.optString("name").trim()
            if(row.optString("type")=="series"&&StremioEpisodeRules.validId(id)&&EpisodeTool.validTitle(name))
                Candidate(id,name) else null
        }
    }
}
