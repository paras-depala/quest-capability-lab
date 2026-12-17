package dev.quest.assistant

import org.junit.Test

class CompactSubtitlesTest {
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
}
