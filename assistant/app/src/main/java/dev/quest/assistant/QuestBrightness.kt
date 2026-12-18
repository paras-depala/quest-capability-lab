package dev.quest.assistant

import kotlin.math.roundToInt

/** Android's manual setting is 1..255. The display service takes (setting - 1) / 254. */
internal object QuestBrightness {
    data class State(val raw:Int,val manual:Boolean){
        val percent:Int get()=((raw-1)*100.0/254).roundToInt()
    }
    const val NO_ACCESS="Use Display settings or connect Device control for brightness."
    fun argument(raw:Int):String?=if(raw in 14..255)((raw-1)/254.0).toString() else null

    fun apply(change:LevelChange,read:()->State?,permitted:()->Boolean,
              write:(Int,Int)->Boolean,pause:()->Unit):String =
        apply(change,read,permitted,write,pause) {}

    fun apply(change:LevelChange,read:()->State?,permitted:()->Boolean,
              write:(Int,Int)->Boolean,pause:()->Unit,verified:()->Unit):String{
        val cancelled="Brightness request stopped."
        val unknown="Brightness is unconfirmed. Check Display settings."
        if(!permitted())return cancelled
        val before=read()?.takeIf{it.raw in 1..255}?:return "Brightness is unavailable."
        if(change==LevelChange.Read){
            return if(before.manual)"Brightness is "+before.percent+" percent."
                else "Automatic brightness is on."
        }
        if(!before.manual)return "Automatic brightness is on. Use Display settings."
        val requested=when(change){
            is LevelChange.Set->change.percent
            is LevelChange.Adjust->{
                val amount=change.percent?:10
                if(amount !in 1..100)return "Use a change of 1 to 100 percent."
                (before.percent+if(change.up)amount else -amount).coerceIn(0,100)
            }
            else->return "Use a brightness percentage."
        }
        if(requested !in 5..100)return "Choose brightness from 5 to 100 percent."
        if(change is LevelChange.Set&&change.up!=null&&requested!=before.percent&&
            change.up!=(requested>before.percent))return "Brightness is already "+before.percent+" percent."
        if(requested==before.percent)return "Brightness is already $requested percent."
        val goal=(requested*254/100.0).roundToInt()+1
        if(!permitted()||read()!=before)return cancelled
        if(!write(before.raw,goal))return unknown
        var matches=0
        repeat(6){
            pause()
            if(!permitted())return unknown
            val current=read()
            if(current!=null&&(!current.manual||current.raw !in listOf(before.raw,goal)))return unknown
            matches=if(current?.raw==goal)matches+1 else 0
            if(matches==2){verified();return "Brightness is $requested percent."}
        }
        return unknown
    }
}
