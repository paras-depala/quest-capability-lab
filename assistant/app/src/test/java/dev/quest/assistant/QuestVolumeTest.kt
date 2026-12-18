package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class QuestVolumeTest {
    private var state=QuestVolume.State(8,0,15,false,route=setOf(7))
    private val levels=mutableListOf<Int>()
    private val flags=mutableListOf<Boolean>()
    private var hidden=8
    private var ignore=false

    @Test fun onlyVerifiedWritesCanBeQuietInSmartMode(){
        var changes=0
        fun request(change:LevelChange,accept:Boolean)=QuestVolume.run(change,{state},
            {if(accept)state=state.copy(level=it)},{},{changes++})
        request(LevelChange.Read,true)
        request(LevelChange.Adjust(null,true),false)
        assertEquals(0,changes)
        request(LevelChange.Adjust(null,true),true)
        assertEquals(1,changes)
    }

    private fun adjustMute(mute:Boolean){
        flags.add(mute)
        if(!ignore){
            if(mute)hidden=state.level
            state=state.copy(level=if(mute)0 else hidden,muted=mute)
        }
    }

    private fun run(change:LevelChange,read:()->QuestVolume.State?={state})=
        QuestVolume.run(change,read,{value->
            levels.add(value)
            if(!ignore)state=state.copy(level=value)
        },::adjustMute)

    @Test fun queryAndSetUseObservedRoundedIndex(){
        assertEquals("Media volume is 53 percent.",run(LevelChange.Read))
        assertEquals("Media volume is 33 percent.",run(LevelChange.Set(30)))
        assertEquals("Media volume is 33 percent.",run(LevelChange.Set(33)))
        assertEquals(listOf(5),levels)
        assertTrue(flags.isEmpty())
    }

    @Test fun nudgesAreOneStepAndRelativePercentMeansPoints(){
        run(LevelChange.Adjust(null,false))
        run(LevelChange.Adjust(null,true))
        run(LevelChange.Adjust(20,false))
        run(LevelChange.Adjust(100,true))
        run(LevelChange.Adjust(null,true))
        assertEquals(listOf(7,8,5,15),levels)
        run(LevelChange.Adjust(100,false))
        assertEquals(listOf(true),flags)
        assertTrue(state.muted)
    }

    @Test fun respectsUserMuteUntilExplicitUnmute(){
        assertEquals("Media muted.",run(LevelChange.Set(0)))
        run(LevelChange.Mute(true))
        run(LevelChange.Adjust(null,true))
        run(LevelChange.Set(80))
        assertEquals("Media muted.",run(LevelChange.Read))
        assertTrue(levels.isEmpty())
        assertEquals(listOf(true),flags)
        assertEquals("Media volume is 53 percent.",run(LevelChange.Mute(false)))
        run(LevelChange.Mute(false))
        assertEquals(listOf(true,false),flags)
        assertTrue(levels.isEmpty())
    }

    @Test fun directionalTargetsNeverMoveTheOppositeWay(){
        assertEquals("Media volume is 53 percent.",run(LevelChange.Set(80,up=false)))
        assertEquals("Media volume is 53 percent.",run(LevelChange.Set(20,up=true)))
        run(LevelChange.Set(0,up=true))
        assertTrue(flags.isEmpty()&&levels.isEmpty())
        run(LevelChange.Set(80,up=true))
        run(LevelChange.Set(20,up=false))
        run(LevelChange.Set(80))
        assertEquals(listOf(12,3,12),levels)
    }

    @Test fun explicitMuteSurvivesSpeechCleanupAndNextUtterance(){
        val temporary=SpeechMediaMute(
            {SpeechMediaMute.State(state.muted,state.level,true)},::adjustMute,{}
        )
        val player=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",3)
        temporary.begin(1,player)
        assertTrue(temporary.active)
        temporary.release()
        assertFalse(temporary.active)
        run(LevelChange.Mute(true))
        temporary.release()
        temporary.begin(200,player)
        temporary.release()
        assertTrue(state.muted)
        assertEquals(listOf(true,false,true),flags)
        assertTrue(levels.isEmpty())
    }

    @Test fun fixedCallsBadStateAndOutOfRangeAreReadOnly(){
        run(LevelChange.Set(101))
        run(LevelChange.Set(-1))
        run(LevelChange.Adjust(-40,true))
        run(LevelChange.Adjust(0,false))
        run(LevelChange.Adjust(101,true))
        run(LevelChange.Mute(true)){null}
        run(LevelChange.Mute(true)){state.copy(max=0)}
        run(LevelChange.Mute(true)){state.copy(normalMode=false)}
        run(LevelChange.Set(50)){state.copy(fixed=true)}
        assertEquals("Media volume is 53 percent.",run(LevelChange.Read){state.copy(fixed=true)})
        assertTrue(levels.isEmpty()&&flags.isEmpty())
    }

    @Test fun invalidOrChangingObservationsPreventWrites(){
        for(other in listOf(state.copy(level=7),state.copy(route=setOf(9)),
            state.copy(muted=true),state.copy(normalMode=false),null)){
            var reads=0
            run(LevelChange.Adjust(null,false)){if(++reads==1)state else other}
        }
        assertTrue(levels.isEmpty()&&flags.isEmpty())
    }

    @Test fun noUnverifiedSuccessOrRepeatedWrite(){
        ignore=true
        assertEquals("Change unconfirmed. Media volume is 53 percent.",run(LevelChange.Set(60)))
        assertEquals("Change unconfirmed. Media volume is 53 percent.",run(LevelChange.Mute(true)))
        assertEquals(listOf(9),levels)
        assertEquals(listOf(true),flags)
        ignore=false
        var reads=0
        val response=run(LevelChange.Adjust(null,true)){
            if(++reads>2)state.copy(route=setOf(42)) else state
        }
        assertTrue(response.contains("verify"))
        assertEquals(listOf(9,9),levels)
    }

    @Test fun anIncreaseDoesNotBecomeMuteAndPositiveValuesStayAudible(){
        state=state.copy(level=0)
        run(LevelChange.Adjust(1,true))
        run(LevelChange.Set(1))
        assertEquals(listOf(1),levels)
        assertTrue(flags.isEmpty())
        state=state.copy(min=2,level=6)
        run(LevelChange.Set(1))
        assertEquals(listOf(1,2),levels)
    }

    @Test fun deniedChangeIsNotRetried(){
        var count=0
        val reply=QuestVolume.run(LevelChange.Adjust(null,true),{state},{
            count++
            throw SecurityException()
        },{error("Unexpected mute")})
        assertTrue(reply.contains("verify"))
        assertEquals(1,count)
    }
}
