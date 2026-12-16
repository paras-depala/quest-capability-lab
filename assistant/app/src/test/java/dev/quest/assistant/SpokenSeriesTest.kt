package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpokenSeriesTest {
    private val heard="with storia wanden sword"
    private val title="Wistoria: Wand and Sword"
    private val id="tt31889371"
    private val other="tt11111111"
    private val episode=EpisodeNumber(1,1)
    private fun row(key:String=id,name:String=title,type:String="series")=
        JSONObject().put("id",key).put("name",name).put("type",type)
    private fun metadata(key:String)=JSONObject().put("meta",row(key).put("videos",
        JSONArray().put(JSONObject().put("id","$key:1:1").put("season",1).put("episode",1))))

    @Test fun splitAndJoinedWordsFindOneConfirmedSeries(){
        val request=requireNotNull(MediaRules.parse("Play $heard season one episode one on Stremio 2D"))
        assertEquals(EpisodeSelection.Exact(episode),request.episode)
        val queries=mutableListOf<String>()
        val found=StremioCatalog.resolveSpoken(request.query,episode,{false},{q->
            queries.add(q)
            when(q){
                "sword"->JSONArray().put(row(other,"Sword Art Online")).put(row()).put(row()).put(row(other,title,"movie"))
                title->JSONArray().put(row())
                else->JSONArray()
            }
        },::metadata) as StremioCatalog.Match.Found
        assertEquals(listOf("sword","storia",title),queries)
        assertEquals(id,found.series.id)
        assertNotNull(StremioEpisodeRules.exact(found.series.episodes,episode))
        assertNull(StremioEpisodeRules.exact(found.series.episodes,EpisodeNumber(1,2)))
    }
    @Test fun rejectsShortLooseOrChangedQualifiers(){
        fun match(a:String,b:String)=SpokenSeries.choose(a,listOf(SpokenSeries.Candidate(id,b))).winner
        assertNotNull(match("breaking bed","Breaking Bad"))
        assertNotNull(match("attack on titen","Attack on Titan"))
        assertNull(match("lost","Last"))
        assertNull(match("not Breaking Bad","Breaking Bad"))
        assertNull(match("The Dragon Wars 2","The Dragon Wars 3"))
        assertNull(match("The Dragon Wars","The Dragon Wars II"))
        assertNull(match("dragon sword","Wistoria: Wand and Sword"))
        assertNull(match("star quest voyage","Star Quest Voyage A"))
        assertNull(match("the dragon quest","The Dragon Quest UK"))
    }
    @Test fun closeCompetitorAndRemakeStopBeforeMetadata(){
        val rivals=listOf(SpokenSeries.Candidate(id,"Breaking Bad"),SpokenSeries.Candidate(other,"Breaking Bud"))
        assertTrue(SpokenSeries.choose("breaking bed",rivals).ambiguous)
        val match=StremioCatalog.resolveSpoken(heard,episode,{false},{q->
            JSONArray().put(row()).also{if(q==title)it.put(row(other))}
        }){error("remake was ambiguous")}
        assertEquals(StremioCatalog.Match.Ambiguous,match)
    }
    @Test fun cancellationIdentityChangesAndUntrustedResultsFailClosed(){
        var calls=0
        assertEquals(StremioCatalog.Match.Unavailable,
            StremioCatalog.resolveSpoken(heard,episode,{calls>0},{calls++;JSONArray().put(row())}){error("cancelled")})
        assertEquals(1,calls)
        assertEquals(StremioCatalog.Match.Unavailable,
            StremioCatalog.resolveSpoken(heard,episode,{false},{q->JSONArray().put(row(if(q==title)other else id))}){error("changed")})
        assertEquals(StremioCatalog.Match.Unavailable,
            StremioCatalog.resolveSpoken(heard,episode,{false},{JSONArray().put(row())}){metadata(other)})
        assertEquals(StremioCatalog.Match.Missing,
            StremioCatalog.resolveSpoken(heard,episode,{false},{JSONArray().put(row("../bad")).put(row(id,title,"movie"))}){error("unsafe")})
    }
}
