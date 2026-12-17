package dev.quest.assistant

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class PanelResult(val verified:Boolean,val detail:String)

/** Both the Android buffer and the spatial extent must change on the SAME Quest panel. */
internal data class PanelGeometry(
    val packageName:String,val uid:Int,val id:String,val task:Int,val width:Int,val height:Int,
    val metresWide:Double,val metresHigh:Double
){
    companion object {
        private const val HEADER="    VolumetricWindow {\n"
        private val token=Regex("""VolumetricWindowToken \{ scope = 1, token = [\w.$@]+, persistableToken = ([a-f0-9-]{36}) \}""")
        private val pixels=Regex("""Extent2i \{ width = (\d+), height = (\d+) \}""")
        private val spatial=Regex("""Extent3f \{ width = ([\d.]+), height = ([\d.]+), depth = 0\.0 \}""")
        private val owner=Regex("""(\d+): ([\w.]+)/([\w.$]+) bounds=\[0,0]\[(\d+),(\d+)] userId=0 visible=true""")
        private val required=listOf("active","visible","wmTaskVisible","effectivelyVisible","drawn")

        private fun decode(record:String):PanelGeometry?{
            val lines=record.removeSuffix("\n").split('\n')
            if(lines.lastOrNull()!="    }")return null
            fun field(prefix:String)=lines.singleOrNull{it.startsWith(prefix)}?.removePrefix(prefix)
            fun value(name:String)=field("      $name: ")
            if(required.any{value(it)!="true"}||value("layerType")!="QUAD"||
                value("hosted")!="false"||value("topImmersive")!="false")return null
            if(value("windowContainerToken")?.contains(" type=standard}")!=true)return null
            val uid=value("creatorUid")?.toIntOrNull()?.takeIf{it in 10000..99999}?:return null
            val key=token.matchEntire(value("volumetricWindowToken")?:return null)?.groupValues?.get(1)?:return null
            val row=owner.matchEntire(field("         taskId=")?:return null)?.groupValues?:return null
            val task=row[1].toIntOrNull()?.takeIf{it>0}?:return null
            val pkg=row[2]
            if(field("         topActivity=")!="ComponentInfo{"+pkg+"/"+row[3]+"}")return null
            val size=pixels.matchEntire(value("windowSize")?:return null)?.groupValues?:return null
            val w=size[1].toIntOrNull()?:return null
            val h=size[2].toIntOrNull()?:return null
            if(WindowTransport.resizeCommand(key,w,h)==null||size[1]!=row[4]||size[2]!=row[5]||
                value("crop")!="Rect(0, 0 - $w, $h)")return null
            val dimensions=spatial.matchEntire(value("bounds")?:return null)?.groupValues?:return null
            val x=dimensions[1].toDoubleOrNull()?.takeIf{it in .05..6.0}?:return null
            val y=dimensions[2].toDoubleOrNull()?.takeIf{it in .05..6.0}?:return null
            return PanelGeometry(pkg,uid,key,task,w,h,x,y)
        }

        fun read(snapshot:String):List<PanelGeometry>{
            if(!snapshot.startsWith(HEADER)||snapshot.length>WindowTransport.MAX_SNAPSHOT_BYTES)return emptyList()
            return snapshot.split(HEADER).drop(1).mapNotNull{decode(it)}
        }

        fun find(snapshot:String,packageName:String,uid:Int):PanelGeometry?{
            val panel=read(snapshot).singleOrNull{it.packageName==packageName}?:return null
            // A second visible task that failed to decode is still ambiguous.
            if(panel.uid!=uid||snapshot.lineSequence().count{
                it.startsWith("         taskId=")&&it.contains(": $packageName/")&&it.endsWith(" visible=true")
            }!=1||snapshot.lineSequence().count{
                it.startsWith("      volumetricWindowToken: ")&&it.contains("persistableToken = "+panel.id+" ")
            }!=1)return null
            return panel
        }

        fun resize(packageName:String,uid:Int,percent:Int,read:()->String?,write:(String,Int,Int)->Boolean,
                   allowed:()->Boolean,pause:()->Unit):PanelResult{
            fun fail(detail:String)=PanelResult(false,detail)
            val stopped=fail("The window or session changed.")
            val uncertain=fail("I couldn’t verify the new window size.")
            if(percent !in -75..100||percent==0||!allowed())return stopped
            val initial=read()?:return fail("Connect device control in Rosie’s menu first.")
            val before=find(initial,packageName,uid)?:return fail("I need one visible, resizable 2D window for that app.")
            val ratio=1.0+percent/100.0
            val w=(before.width*ratio).roundToInt()
            val h=(before.height*ratio).roundToInt()
            if(WindowTransport.resizeCommand(before.id,w,h)==null||before.metresWide*ratio>6||before.metresHigh*ratio>6)
                return fail("That size is outside the supported range.")
            if(!allowed())return stopped
            val fresh=read()?.let{find(it,packageName,uid)}
            if(fresh!=before||!allowed())return stopped
            // Dispatch at most once. A missing acknowledgement is never grounds for another write.
            if(!write(before.id,w,h))return uncertain
            var matched=false
            repeat(6){
                if(!allowed())return uncertain
                pause()
                if(!allowed())return uncertain
                val now=read()?.let{find(it,packageName,uid)}
                if(now!=null&&(now.task!=before.task||now.id!=before.id))return uncertain
                fun near(actual:Double,expected:Double)=abs(actual-expected)<=expected*.005
                val good=now!=null&&now.width==w&&now.height==h&&
                    near(now.metresWide,before.metresWide*ratio)&&near(now.metresHigh,before.metresHigh*ratio)
                if(good&&matched&&allowed()){
                    return PanelResult(true,abs(percent).toString()+" percent "+if(percent>0)"bigger." else "smaller.")
                }
                matched=good
            }
            return uncertain
        }
    }
}
