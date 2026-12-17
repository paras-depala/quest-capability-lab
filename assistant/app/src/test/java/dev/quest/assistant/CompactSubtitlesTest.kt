package dev.quest.assistant

import org.junit.Test

class CompactSubtitlesTest {
    // The labels and numbers are synthetic. The handle can be absent, a bare
    // leaf or a labelled child of an anonymous clickable wrapper.
    private fun picker(handle:Int=0,settings:Boolean=true,format:String="PGS")=buildList{
        fun addNode(text:String="",parent:Int=0,click:Boolean=false):Int{
            add(PlayerNode(text,parent,click))
            return lastIndex
        }
        addNode(parent=-1)
        if(handle==1)addNode("Drag handle")
        if(handle==2)addNode("Drag handle",addNode(click=true))
        addNode("Subtitles")
        val languages=addNode()
        for(name in listOf("English","Japanese"))addNode(name,addNode(parent=languages,click=true))
        val source=addNode(parent=addNode(),click=true)
        addNode("English (Full)",source)
        addNode(format,addNode(parent=source))
        for((name,value) in listOf("Delay" to "-0.5 s","Size" to "100%","Vertical offset" to "0 px")){
            addNode(click=true)
            if(settings){
                addNode(name)
                addNode(value)
            }
            addNode(click=true)
        }
    }

    @Test fun deviceColumnsSurviveSettingsInflationWithOrWithoutHandle(){
        for(handle in 0..2){
            val early=PlayerView(picker(handle,false))
            val full=PlayerView(picker(handle))
            for(view in listOf(early,full)){
                check(view.sheet==TrackKind.SUBS&&view.hasLanguageColumn)
                check(view.languages.map{it.owner}==listOf(3+handle,5+handle))
                check(view.options==listOf(TrackSpec("en"),TrackSpec("ja")))
                check(view.sources.single().owner==8+handle)
                check(view.activeSource(false)==null)
            }
            check(early.activeSource(true)==null&&!early.compatible(full))
            check(full.activeSource(true)?.spec==TrackSpec("en"))
            val off=PlayerPlan(PlayerCommand(PlayerOp.SET,TrackKind.SUBS,TrackSpec("off")),true,true)
            check(off.advance(full,0)==PlayerEffect.Click(8+handle))
            val disabled=PlayerView(picker(handle).take(7+handle)+
                listOf(PlayerNode("Subtitles disabled",0),PlayerNode("No track selected",0)))
            check(disabled.disabled&&disabled.hasLanguageColumn&&disabled.activeSource(true)==null)
        }
    }

    @Test fun onlyLeftColumnIsScrollableAndUnknownFormatIsNotProof(){
        val right=picker(format="TTML").mapIndexed{i,n->if(i==7)n.copy(down=true) else n}
        val view=PlayerView(right)
        check(view.hasLanguageColumn&&view.languages.size==2&&view.scroll==null)
        check(view.activeSource(true)==null)
        val known=PlayerView(right.map{if(it.text=="TTML")it.copy(text="PGS") else it})
        check(!view.compatible(known))
        val both=PlayerView(right.mapIndexed{i,n->if(i==2)n.copy(up=true) else n})
        check(both.scroll==2&&both.viewport==listOf("english","japanese"))
        val multi=PlayerView(right+listOf(PlayerNode(parent=7,click=true),
            PlayerNode("English",right.size),PlayerNode("PGS",right.size)))
        check(multi.multipleSources&&multi.activeSource(true)==null)
        check(multi.languages==view.languages&&multi.scroll==null)
    }

    @Test fun aHandleCannotRescueMalformedSettingsOrCompetingActions(){
        for(handle in 0..2){
            val panel=picker(handle)
            fun change(label:String,f:(PlayerNode)->PlayerNode)=panel.map{if(it.text==label)f(it) else it}
            for(broken in listOf(
                change("Size"){it.copy(text="Volume")},change("Size"){it.copy(text="Delay")},
                change("Vertical offset"){it.copy(click=true)},change("100%"){it.copy(text="100 clicks")},
                change("-0.5 s"){it.copy(text="--")},change("0 px"){it.copy(interactive=true)},
                change("PGS"){it.copy(text="Japanese")},change("Japanese"){it.copy(text="Choose Japanese")},
                panel.filter{it.text!="100%"},panel+PlayerNode("Continue",0,true),
                panel+PlayerNode("Advanced",click=true),panel+PlayerNode("Playback speed",0),
                panel+PlayerNode("French",3+handle,true),
                panel.mapIndexed{i,n->if(i==7+handle)n.copy(click=true) else n},
                panel.take(7+handle)+listOf(PlayerNode("Subtitles disabled",0),
                    PlayerNode("No track selected",0),PlayerNode("Confirm",0,true))
            )){
                val view=PlayerView(broken)
                check(view.sheet==null&&!view.hasLanguageColumn&&view.activeSource(true)==null)
            }
        }
    }

    private fun panel()=listOf(
        PlayerNode(),PlayerNode("Subtitles",0),PlayerNode(parent=0),
        PlayerNode(parent=2,click=true),PlayerNode("English",3),
        PlayerNode(parent=2,click=true),PlayerNode("Japanese",5),
        PlayerNode(parent=0),PlayerNode(parent=7,click=true),
        PlayerNode("English (full)",8),PlayerNode("SSA",8)
    )+List(6){PlayerNode(parent=0,click=true)}

    @Test fun adjustmentChangesDoNotMoveTheLanguageOwners(){
        val full=panel()
        for(body in listOf(full,full.dropLast(1),full.dropLast(2),full.dropLast(1)+PlayerNode(parent=0,interactive=true))){
            for(label in listOf("Delay","Subtitle delay","Subtitles delay")){
                val view=PlayerView(body+PlayerNode(label,0))
                check(view.sheet==TrackKind.SUBS)
                check(view.languages.map{it.owner}==listOf(3,5))
                check(view.sources.single().owner==8)
                check(view.activeSource(true)?.owner==8)
                check(view.activeSource(false)==null)
                val set=PlayerPlan(PlayerCommand(PlayerOp.SET,TrackKind.SUBS,TrackSpec("ja")),true,true)
                check(set.advance(view,0)==PlayerEffect.Click(5))
                val back=PlayerPlan(PlayerCommand(PlayerOp.BACK),true,true)
                check(back.advance(view,0)==PlayerEffect.Back)
            }
        }
        check(PlayerView(full.dropLast(1)).activeSource(true)==null)
    }

    @Test fun delayAndSourceMustBeBoundToTheSameDialog(){
        val full=panel()
        val delay=PlayerNode("Delay",0)
        val original=PlayerView(full)
        check(original.activeSource(true)==null)
        check(!original.compatible(PlayerView(full+delay)))
        for(nodes in listOf(full+PlayerNode("Delay"),full+delay.copy(click=true),full+delay+delay,
            full+PlayerNode("Confirm",0,true),full+PlayerNode("Audio tracks",0),full+PlayerNode("Playback speed",0),
            full+PlayerNode("Subtitles",0),full+PlayerNode("Continue",7,true),full+PlayerNode("French",3),
            full+PlayerNode("English",0,true),full+PlayerNode(parent=0,click=true),full.take(11),
            full.mapIndexed{i,n->if(i==3||i==8)n.copy(click=false) else n},
            full.mapIndexed{i,n->if(i==2)n.copy(click=true) else n}
        )){
            val rejected=PlayerView(nodes)
            check(rejected.sheet==null)
            check(rejected.activeSource(true)==null)
        }
    }

    @Test fun sourceWithoutFormatIsNotActiveAndDiagnosticsContainOnlyCounts(){
        val full=panel()
        val bare=PlayerView(full.take(9)+PlayerNode("English",8)+full.drop(11)+PlayerNode("Delay",0))
        check(bare.sheet==TrackKind.SUBS&&bare.sources.single().owner==8)
        check(bare.activeSource(true)==null)
        check(bare.layoutCounts=="")
        check(PlayerView(full+PlayerNode("Unexpected",0)).layoutCounts==
            "children=10 anonymous=6 interactive=6 delay=false")
    }

    @Test fun competingSourcesNeverImplySelection(){
        val full=panel()
        val multiple=PlayerView(full+listOf(PlayerNode(parent=7,click=true),PlayerNode("Signs Songs",17),
            PlayerNode("ASS",17),PlayerNode("Delay",0)))
        check(multiple.sheet==TrackKind.SUBS&&multiple.languages.size==2)
        check(multiple.multipleSources&&multiple.activeSource(true)==null)
        val noDelay=PlayerView(full.mapIndexed{i,n->if(i==8)n.copy(focused=true) else n})
        check(noDelay.activeSource(true)==null)
        check(noDelay.sources.none{it.selected})
    }

    @Test fun partialCaptionsDoNotMatchDialogueOrSplitACompoundRequest(){
        val partial=TrackSpec("en","signs and songs")
        for(label in listOf("English (Signs & Songs)","English Signs and Songs",
            "English Songs / Signs","eng (Songs and Signs)")){
            check(TrackSpec.read(label)==partial)
            check(!TrackSpec("en").matches(label))
            check(partial.matches(label))
        }
        check(TrackSpec("en").matches("English (Full)"))
        check(!partial.matches("English (Full)"))
        check(TrackSpec.read("Signs & Songs")==null)
        check(TrackSpec.read("English forced signs and songs")==null)
        check(PlayerWords.parse("Japanese audio and English signs and songs subtitles")==
            PlayerCommand(PlayerOp.SET,TrackKind.AUDIO,TrackSpec("ja"),partial))
        check(PlayerWords.parse("English subtitles and close Stremio")==null)
    }

    @Test fun explicitLanguageBeatsInferenceButConflictingMarkersNeverConfirm(){
        val plain=picker()
        fun menu(vararg marked:Int)=PlayerView(plain.mapIndexed{i,node->node.copy(selected=i in marked)})
        fun decide(v:PlayerView,code:String)=PlayerPlan(
            PlayerCommand(PlayerOp.SET,TrackKind.SUBS,TrackSpec(code)),true,true).advance(v,0)
        check((decide(menu(5),"ja") as PlayerEffect.End).evidence==MediaEvidence.TRACK)
        check(decide(menu(5),"en")==PlayerEffect.Click(3))
        check((decide(menu(3,8),"en") as PlayerEffect.End).evidence==MediaEvidence.TRACK)
        for(v in listOf(menu(3,5),menu(5,8))){
            for(code in listOf("en","ja","off")){
                check((decide(v,code) as PlayerEffect.End).evidence==MediaEvidence.UNVERIFIED)
            }
        }
        val partial=PlayerView(menu(3).nodes.map{
            if(it.text=="English (Full)")it.copy(text="English (Signs & Songs)") else it
        })
        check(decide(partial,"en")==PlayerEffect.Click(3))
        val duplicate=PlayerView(partial.nodes+listOf(PlayerNode(parent=2,click=true),PlayerNode("English",plain.size)))
        check((decide(duplicate,"en") as PlayerEffect.End).evidence==MediaEvidence.UNVERIFIED)
    }

    @Test fun markedOffCannotBecomeTheLanguageToRestore(){
        val view=PlayerView(listOf(PlayerNode("Drag handle"),PlayerNode("Subtitles"),
            PlayerNode("Off",click=true,selected=true),PlayerNode("English",click=true),
            PlayerNode("Japanese",click=true)))
        fun plan(code:String)=PlayerPlan(PlayerCommand(PlayerOp.SET,TrackKind.SUBS,TrackSpec(code)),
            true,true,prior=TrackSpec("ja"))
        val disabled=plan("off")
        check((disabled.advance(view,0) as PlayerEffect.End).evidence==MediaEvidence.TRACK)
        check(disabled.applied==null)
        check(plan("on").advance(view,0)==PlayerEffect.Click(4))
    }
}
