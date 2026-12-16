package dev.quest.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MovieAndInterruptionTest {
    @Test fun pauseAfterSustainedInputWithoutLosingTheRestOfTheQuestion(){
        val gate=QuietEndpoint(40,7,adaptive=true)
        repeat(6){gate.accept(true);assertFalse(gate.sustained)}
        gate.accept(true)
        assertTrue(gate.sustained)
        repeat(160){assertEquals(QuietEndpoint.Event.CONTINUE,gate.accept(true))}
        repeat(39){gate.accept(false)}
        assertEquals(QuietEndpoint.Event.COMPLETE,gate.accept(false))
        assertFalse(gate.sustained)
        repeat(3){gate.accept(true)}
        repeat(39){gate.accept(false)}
        assertEquals(QuietEndpoint.Event.DROP,gate.accept(false))
    }

    @Test fun conversationalInterruptsAreDistinctFromWorkingAndEcho(){
        val reply="Here is the short answer to your question."
        assertTrue(VoiceTurnRouter.echo("the short answer",reply))
        assertFalse(VoiceTurnRouter.echo("How far is the moon",reply))
        val phrase=QuietTranscript("How far is the moon",.92f,.03f)
        assertTrue(VoiceTurnRouter.route(phrase,false,false,true) is VoiceTurn.Prompt)
        assertTrue(VoiceTurnRouter.route(phrase,false,true,true) is VoiceTurn.Ignored)
        assertTrue(VoiceTurnRouter.route(phrase.copy(text="stop"),false,true,true) is VoiceTurn.Control)
        assertTrue(VoiceTurnRouter.route(phrase.copy(text="Play the movie Sintel"),false,false,true) is VoiceTurn.Media)
    }

    @Test fun localMoviePreservesTvAndOtherPlayers(){
        val movie=requireNotNull(MediaRules.parse("Play the film Night of the Living Dead (1968) on Stremio 2D"))
        assertEquals("night of the living dead",movie.query)
        assertEquals(EpisodeSelection.Movie(1968),movie.episode)
        assertTrue(movie.stremio2DOnly)
        assertEquals(MediaApp.NETFLIX,MediaRules.parse("Play the movie Sintel on Netflix")?.app)
        assertEquals(EpisodeSelection.EarliestUnwatched,MediaRules.parse("Play Overlord on Stremio")?.episode)
        assertTrue(MediaRules.parse("Play Overlord season one episode one")?.episode is EpisodeSelection.Exact)
        assertNull(MovieTool.local("Play the movie Sintel and then play Alien"))
    }

    @Test fun modelCannotGuessTheTitleOrYearOrTakeOverQuestions(){
        fun call(year:Any)=JSONObject().put("type","function_call").put("name",MovieTool.NAME)
            .put("call_id","movie_1").put("arguments",JSONObject().put("title","Sintel").put("year",year).toString())
        val text="I wanna watch Sintel"
        assertEquals(DeviceAction(MovieTool.NAME,"Sintel",spoken=true),MovieTool.parse(call(JSONObject.NULL),text,true))
        assertNull(MovieTool.parse(call(2010),text,true))
        assertNull(MovieTool.parse(call(JSONObject.NULL),"Play Sintel 2010",true))
        assertEquals(2010,MovieTool.parse(call(2010),"Could you put on Sintel 2010 please",true)?.year)
        for(p in listOf("What is Sintel about","Play Alien","Do not play Sintel","Play Sintel on Netflix",
            "Play Sintel tomorrow","Play Sintel season one episode one","Play Sintel and play Alien",
            "Where can I watch Sintel","Play Sintel on my TV","If I say play Sintel")){
            assertNull(p,MovieTool.parse(call(JSONObject.NULL),p,false))
        }
        assertFalse(DeviceTools.definitions(false).toString().contains(MovieTool.NAME))
        assertNull(DeviceTools.bridgeAction(MovieTool.NAME,"Sintel"))
    }

    @Test fun remakesRequireYearAndMetadataMustAgree(){
        fun row(id:String,year:Int)=JSONObject().put("id",id).put("type","movie").put("name","Example").put("releaseInfo",year.toString())
        val old=row("tt1234567",1968)
        val new=row("tt7654321",1990)
        val rows=JSONArray().put(old).put(new)
        fun resolve(year:Int?,meta:JSONObject)=StremioCatalog.resolveMovie("Example",year,rows,{false}){JSONObject().put("meta",meta)}
        assertEquals(StremioCatalog.Match.Ambiguous,resolve(null,old))
        assertEquals(StremioCatalog.Match.Missing,resolve(2010,old))
        assertEquals(StremioCatalog.Match.Unavailable,resolve(1968,new))
        val film=(resolve(1968,old) as StremioCatalog.Match.Found).series
        assertNull(film.startingSeason(null))
        val pilot=StremioEpisode(EpisodeNumber(1,1),"Pilot")
        val series=StremioSeries("tt1234567","Example",listOf(pilot))
        assertEquals(1,series.startingSeason(null))
        assertEquals(2,series.startingSeason(pilot.copy(number=EpisodeNumber(2,1))))
        assertTrue(StremioPlayer.matchesMovie(listOf("Example"),film))
        assertTrue(StremioPlayer.matchesMovie(listOf("Example (1968)"),film))
        assertFalse(StremioPlayer.matchesMovie(listOf("Example (1990)"),film))
        assertFalse(StremioPlayer.matchesMovie(listOf("Example","S01E01"),film))
    }

    @Test fun movieUsesOneIdAndPrefersResolutionThenSeeds(){
        val host="https://torrentio.strem.fun/"
        fun stream(id:Char,label:String)=JSONObject().put("infoHash",id.toString().repeat(40)).put("title",label)
        val rows=JSONArray().put(stream('a',"720p 90 seeds")).put(stream('b',"1080p 3 seeds"))
            .put(stream('c',"1080p 10 seeds")).put(stream('d',"S01E01 4K 25 seeds"))
        val result=StremioBackground.resolve(listOf(host+"manifest.json"),"tt1234567",null,{false}){
            assertEquals(host+"stream/movie/tt1234567.json",it)
            JSONObject().put("streams",rows)
        }
        val choice=requireNotNull(result.choice)
        assertEquals(10,choice.rank.seeds)
        assertTrue(choice.uri.endsWith("/movie/tt1234567/tt1234567"))
    }

    @Test fun onlyVerifiedMoviesStaySilent(){
        val check=StremioPlaybackCheck("com.stremio.twod",null,EpisodeSelection.Movie())
        val result=MediaOutcome("playing",MediaEvidence.PLAYER_CONTROL,moviePlaying=true)
        check.directDispatched=true
        check.movieConfirmed=true
        check.playbackObserved=true
        check.stopAt="playback-observed"
        assertEquals("unverified",MovieTool.outcome(check,result).status)
        check.clockAdvanced=true
        assertEquals("observed",MovieTool.outcome(check,result).status)
        assertTrue(result.episodePlaying)
        assertNull(result.episode)
        assertEquals("movie",check.json().getString("request_kind"))
    }
}
