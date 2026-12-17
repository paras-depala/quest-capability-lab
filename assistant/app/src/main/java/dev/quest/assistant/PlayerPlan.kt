package dev.quest.assistant

internal sealed interface PlayerEffect {
    data class Click(val i:Int):PlayerEffect
    data class Scroll(val i:Int,val down:Boolean):PlayerEffect
    data class Focus(val i:Int):PlayerEffect
    data class Reveal(val down:Boolean):PlayerEffect
    data object Back:PlayerEffect
    data object Destination:PlayerEffect
    data object Wait:PlayerEffect
    data class End(val detail:String,val evidence:MediaEvidence):PlayerEffect
}

/** Advances one bounded operation. Effects are consumed at most once by the service. */
internal class PlayerPlan(val request:PlayerCommand,private val trusted:Boolean,
    private val version215:Boolean,private val series:StremioSeries?=null,
    private val wasPaused:Boolean=false,private val prior:TrackSpec?=null){
    private val op=request.op
    private var kind=request.kind
    private var want=request.track
    private var duration:Int?=null
    private var heading:String?=null
    private var reveals=0
    private var first:StremioPlayer.Clock?=null
    private var firstAt=0L
    private var sent=false
    private var opened=false
    private var reopened=false
    private var reopenAt=0L
    private var picked=false
    private var preview=false
    private var selectedAt:Long?=null
    private var inspectOnReturn=false
    private var unknownSince:Long?=null
    private var pendingUnverified:String?=null
    var selectionReported=false
        private set
    private var observedAt=0L
    fun selectionAccepted(now:Long){if(picked&&!terminal)selectedAt=now}
    private var checkedPrior=false
    private var terminal=false
    private var preflight=request.other!=null
    private var preflightAudio=false
    private var closing=false
    private var returningToPlayer=false
    private var dismissedSheet=false
    private var startSheet:TrackKind?=null
    private var began=false
    private var second=false
    private var audioDone=false
    private var recheck=false
    private val visited=mutableSetOf<List<String>>()
    private var page:List<String>?=null
    private var pageDown=false
    private var fromEdge=false
    private var focusRow:String?=null
    private var originalSubtitle:TrackSpec?=null
    private var scanDown=false
    private val found=linkedSetOf<String>()
    private var previousCandidates=emptySet<String>()
    private var returning=false
    var applied:TrackSpec?=null
        private set
    val changed get()=sent||picked||audioDone||preview
    val readingDestination get()=sent&&op in setOf(PlayerOp.EPISODES,PlayerOp.HOME)
    fun transportOwner(v:PlayerView)=v.transport(series?.takeIf{trusted&&version215&&it.movieYear!=null})
    val expectedSheet get()=kind.takeIf{opened&&!closing}
    val expectsParent get()=closing||picked||returningToPlayer
    private fun end(detail:String,e:MediaEvidence=MediaEvidence.UNVERIFIED)=
        PlayerEffect.End((if(audioDone&&e==MediaEvidence.UNVERIFIED)"Audio verified. " else "")+detail,e)
    private fun waitMore()=PlayerEffect.Wait

    // Report exactly one accepted selection separately from Android's active marker.
    private fun unconfirmed(inPicker:Boolean):PlayerEffect{
        val what=if(kind==TrackKind.AUDIO)"audio" else "subtitles"
        val detail="I requested "+(want?.label?:"the track")+" "+what+". Stremio didn't confirm it."
        if(inPicker&&startSheet==null&&opened){
            pendingUnverified=detail
            closing=true
            return PlayerEffect.Back
        }
        selectionReported=true
        return end(detail)
    }
    private fun missingSurface(now:Long):PlayerEffect{
        val since=unknownSince?:now.also{unknownSince=it}
        if(now-since<1200L)return waitMore()
        if(selectedAt!=null)return unconfirmed(false)
        return end("I couldn't identify the player menu.")
    }
    private fun reveal():PlayerEffect{
        if(!trusted&&duration==null)return end("Show the Stremio controls first.")
        if(reveals>=if(sent)1 else 2)return waitMore()
        return PlayerEffect.Reveal(reveals++%2==0)
    }
    fun stop(){terminal=true}
    fun advance(v:PlayerView,now:Long,audible:Boolean=false):PlayerEffect{
        if(terminal)return waitMore()
        observedAt=now
        val effect=decide(v,now,audible)
        if(effect is PlayerEffect.End)terminal=true
        return effect
    }
    private fun decide(v:PlayerView,now:Long,audible:Boolean):PlayerEffect{
        // A changing Compose sheet may briefly expose only its children. Never
        // navigate from that partial state or spend the entire scan budget there.
        if(!v.loading&&v.sheet==null&&!v.overlay&&!v.hidden&&request.episodeTitle==null&&
            op in setOf(PlayerOp.OPEN,PlayerOp.SET,PlayerOp.ASK,PlayerOp.PICK,PlayerOp.LIST,
                PlayerOp.CURRENT,PlayerOp.BACK,PlayerOp.RETURN))return missingSurface(now)
        unknownSince=null
        if(!began){
            startSheet=v.sheet;began=true
            // Only preflight from a player whose initial depth we can restore.
            if(startSheet!=null&&preflight)return end("Close the track menu first for a two-language request.")
        }
        if(v.loading)return waitMore()
        if(request.testPrior!=null&&(!trusted||v.sheet!=TrackKind.SUBS))
            return end("The original test picker is no longer available.",MediaEvidence.INTERRUPTED)
        val clock=v.clock
        if(v.overlay&&clock!=null){
            if(duration!=null&&duration!=clock.duration||heading!=null&&v.title!=null&&v.title!=heading)
                return end("The player changed.",MediaEvidence.INTERRUPTED)
            duration=clock.duration
            if(v.title!=null)heading=v.title
        }
        if(op==PlayerOp.HOME||op==PlayerOp.EPISODES){
            if(sent){
                val names=v.labels.map(MediaRules::normalized)
                val ok=if(op==PlayerOp.HOME)PlayerView.board(names)
                else series!=null&&MediaRules.normalized(series.title) in names&&names.any{it=="episodes"||it.startsWith("season ")}
                return if(ok&&!v.overlay&&v.sheet==null)end("Stremio destination verified.",MediaEvidence.MENU) else waitMore()
            }
            if(v.hidden)return reveal()
            if(!v.overlay||op==PlayerOp.EPISODES&&(series==null||series.movieYear!=null||!trusted||
                v.labels.none{MediaRules.normalized(it).startsWith(MediaRules.normalized(series.title))}))
                return end("I couldn't confirm the destination for this player.")
            sent=true
            return PlayerEffect.Destination
        }
        if(op==PlayerOp.BACK||op==PlayerOp.RETURN){
            if(sent)return if(v.hidden||closing&&v.overlay)end("Player menu dismissed.",MediaEvidence.MENU) else waitMore()
            if(request.kind!=null&&request.kind!=v.sheet)return end("That track menu isn't open.")
            if(v.hidden&&trusted)return end("Controls already hidden.",MediaEvidence.MENU)
            if(v.sheet==null&&!v.overlay)return end("I couldn't identify an open player menu.")
            if(v.overlay)return end("The controls hide automatically during playback. I left the player open.")
            closing=v.sheet!=null
            sent=true
            return PlayerEffect.Back
        }
        if(returningToPlayer){
            if(!v.overlay&&!v.hidden)return waitMore()
            returningToPlayer=false
        }
        // Changing pickers or explicitly resuming can dismiss a single
        // recognised child. Never issue another Back if the first did nothing.
        if(!dismissedSheet&&!opened&&trusted&&v.sheet!=null&&(
            op==PlayerOp.OPEN&&kind!=null&&kind!=v.sheet||
            op==PlayerOp.RESUME&&wasPaused&&request.menuPauseClock!=null)){
            dismissedSheet=true
            returningToPlayer=true
            return PlayerEffect.Back
        }
        if(op in setOf(PlayerOp.UP,PlayerOp.DOWN,PlayerOp.TOP,PlayerOp.BOTTOM))return scroll(v)
        if(op in setOf(PlayerOp.PREV,PlayerOp.NEXT))return focus(v)
        if(closing){
            if(v.sheet!=null)return waitMore()
            if(!v.overlay&&!v.hidden)return waitMore()
            pendingUnverified?.let{selectionReported=true;return end(it)}
            if(!second&&!recheck&&!preflightAudio)return end(
                if(audioDone)"Audio and subtitles verified." else "Track selection verified.",MediaEvidence.TRACK)
            preflightAudio=false
            closing=false
        }
        // Some audio menus dismiss themselves as soon as Stremio accepts
        // a row. Keep the bound kind. Reopen once, only if a real marker
        // was available to recheck and the same player can be established.
        if(selectedAt!=null&&v.sheet==null){
            if(!inspectOnReturn||!trusted)return unconfirmed(false)
            if(reopened){
                if(now-reopenAt>=1200L)return unconfirmed(false)
                return waitMore()
            }
            if(v.overlay){
                val target=kind?:return unconfirmed(false)
                val button=v.button(MediaRules.normalized(target.title))?:return unconfirmed(false)
                reopened=true;reopenAt=now;opened=true
                return PlayerEffect.Click(button)
            }
        }
        if(v.hidden)return reveal()
        if(op==PlayerOp.SHOW)return if(v.overlay)end("Player controls visible.",MediaEvidence.MENU)
            else end("I couldn't identify the player controls.")
        if(op==PlayerOp.OPTIONS)return end("This player doesn't expose a verified options menu.")
        if(op==PlayerOp.PAUSE||op==PlayerOp.RESUME){
            if(v.sheet!=null)return end("Close the track menu first.")
            return transport(v,now,audible)
        }
        if(op==PlayerOp.ASK&&kind==null&&v.sheet==null)return end(PlayerSpeech.TYPE_QUESTION)
        if(v.sheet!=null){
            if(kind==null&&want==null&&op!=PlayerOp.PICK)return end("Which track do you want?")
            if(kind==null)kind=v.sheet
            if(kind!=v.sheet)return end("Close the other track menu first.")
            if(op==PlayerOp.OPEN)return end(v.sheet.title+" open.",MediaEvidence.MENU)
            return tracks(v)
        }
        if(!v.overlay)return waitMore()
        val target=kind?:return end("Open a track menu first.")
        if(opened)return waitMore()
        val button=v.button(MediaRules.normalized(target.title))?:return end("This stream didn't expose "+target.title+".")
        opened=true
        return PlayerEffect.Click(button)
    }
    private fun transport(v:PlayerView,now:Long,audible:Boolean):PlayerEffect{
        val clock=v.clock?:return end("No verifiable Stremio clock.")
        val button=transportOwner(v)?:return if(sent)waitMore() else end("No unique playback control.")
        val pause=op==PlayerOp.PAUSE
        val expected=if(pause)PlaybackControl.PAUSE else PlaybackControl.RESUME
        val label=button.second
        if(label==null&&!version215)return end("This version has no labeled transport action.")
        val before=first
        if(before==null){first=clock;firstAt=now}
        val dt=now-firstAt
        val delta=clock.position-(before?.position?:clock.position)
        val moving=delta in 1..4&&dt in 200..3500&&delta*1000L<=dt*2+1100
        val still=delta==0&&dt>=1600
        if(delta<0||delta>4||clock.position>=clock.duration-1)return end("Playback position changed unexpectedly.")
        // Silence and a stationary clock may also mean buffering. A menu
        // pause belongs to one verified episode at its recorded position.
        if(!sent&&label==null&&still&&!audible){
            val entry=request.menuPauseClock
            if(entry!=null&&(!trusted||entry.duration!=clock.duration||
                    clock.position-entry.position !in 0..2))
                return end("The player position changed.")
            if(!wasPaused&&trusted&&!pause&&dt>=2000L)
                return end("Paused state unclear.")
        }
        val playing=when{
            label==PlaybackControl.RESUME&&moving->return end("Playback indicators disagree.")
            label==PlaybackControl.PAUSE&&(!sent||moving)->true
            label==PlaybackControl.RESUME&&still->false
            label==null&&moving->true
            label==null&&still&&!audible&&(sent&&pause||!sent&&wasPaused)->false
            else->return waitMore()
        }
        if(playing!=pause)return end(if(playing)"Playback is active." else "Playback is paused.",
            if(playing)MediaEvidence.RESUMED else MediaEvidence.PAUSED)
        if(sent&&pause&&moving){first=clock;firstAt=now}
        if(sent||label!=null&&label!=expected)return waitMore()
        sent=true;first=null;reveals=0
        return PlayerEffect.Click(button.first)
    }
    private fun focus(v:PlayerView):PlayerEffect{
        if(v.sheet==null)return end("Open the track list first.")
        val rows=v.languages
        val current=rows.singleOrNull{it.focused}?:return end("No unique keyboard focus.")
        if(focusRow!=null)return if(current.text==focusRow)end("Focus moved.",MediaEvidence.MOVED) else waitMore()
        val next=rows.getOrNull(rows.indexOf(current)+if(op==PlayerOp.NEXT)1 else -1)?:return end("No adjacent visible option.")
        if(!v.nodes[next.owner].focusable||rows.count{it.text==next.text}!=1)return end("That option isn't focusable.")
        focusRow=next.text
        return PlayerEffect.Focus(next.owner)
    }
    private fun scroll(v:PlayerView,scan:Boolean=false):PlayerEffect{
        val i=v.scroll?:return end("No unique scrollable list.")
        val n=v.nodes[i]
        val before=page
        if(before!=null){
            if(v.viewport==before)return waitMore()
            val progress=if(request.episodeTitle!=null){
                val old=before.firstOrNull()?.toIntOrNull()
                val new=v.episodeNumbers?.firstOrNull()
                old!=null&&new!=null&&if(pageDown)new>old else new<old
            }else PlayerView.moved(before,v.viewport,pageDown)||(fromEdge&&if(pageDown)n.up else n.down)
            if(!progress)
                return end("I couldn't confirm scroll direction.")
            page=null
            if(scan)return tracks(v)
            if(op==PlayerOp.UP||op==PlayerOp.DOWN)return end("List moved.",MediaEvidence.MOVED)
        }
        val down=if(scan)scanDown&&!returning else op==PlayerOp.DOWN||op==PlayerOp.BOTTOM
        if(!(if(down)n.down else n.up))return end("At the list boundary.",MediaEvidence.BOUNDARY)
        if(v.viewport.isEmpty()||visited.size>=8||!visited.add(listOf(down.toString())+v.viewport))
            return end("I couldn't safely scan more rows.")
        page=v.viewport;pageDown=down;fromEdge=if(down)!n.up else !n.down
        return PlayerEffect.Scroll(i,down)
    }
    private fun tracks(v:PlayerView):PlayerEffect{
        if(page!=null)return scroll(v,true)
        val rows=v.languages
        if(v.unnamedAudio){
            if(op==PlayerOp.LIST){
                val options=(rows.mapNotNull{it.spec?.label}+"5.1 surround AAC with no language label").distinct()
                return end("Available audio includes "+options.take(8).joinToString()+".",MediaEvidence.OPTIONS)
            }
            return end("Stremio gives a sound format without a language. Check the audio menu.")
        }
        if(rows.isEmpty())return waitMore()
        val active=v.activeSource(version215)
        val selected=v.selectedTracks(active)
        if(selected.size>1&&kind==TrackKind.SUBS&&op!=PlayerOp.LIST)
            return end("Stremio marks conflicting subtitle choices.")
        val current=selected.singleOrNull()
        if(preflight){
            val required=want?:return end("Which language?")
            val matches=rows.filter{required.matches(it.text)}
            if(matches.size>1)return end("Several tracks match. Which version?")
            if(v.scroll==null&&matches.isEmpty()&&required.code!="on"&&
                !(required.code=="off"&&(active!=null||v.disabled)))return end("I couldn't find "+required.label+" in this menu.")
            if(kind==TrackKind.AUDIO){
                kind=TrackKind.SUBS;want=request.other
            }else{
                if(v.multipleSources&&active==null)return end("Choose a specific subtitle source first.")
                preflight=false
                kind=TrackKind.AUDIO;want=request.track
            }
            preflightAudio=true
            closing=true;opened=false;reopened=false
            return PlayerEffect.Back
        }
        if(request.testPrior!=null&&!checkedPrior){
            val original=if(v.disabled)"off" else active?.spec?.code
            if(original!=request.testPrior||v.multipleSources||v.scroll!=null||
                listOf("en","fr").any{code->rows.count{it.spec==TrackSpec(code)}!=1}||
                current?.spec!=active?.spec||active?.spec?.variant?.isNotEmpty()==true)
                return end("This check needs a verified original and unique English and French choices.")
            checkedPrior=true
        }
        val enabledSubtitle=current?.spec?.takeIf{kind==TrackKind.SUBS&&it.code!="off"}
        if(originalSubtitle==null&&!picked)originalSubtitle=enabledSubtitle
        if(v.disabled&&op==PlayerOp.CURRENT)return end("Subtitles are off.",MediaEvidence.OPTIONS)
        if(op==PlayerOp.CURRENT){
            val spec=current?.spec?:return end("Stremio doesn't identify the selected track.")
            return end("Selected "+spec.label+".",MediaEvidence.OPTIONS)
        }
        if(op==PlayerOp.LIST){
            val labels=rows.mapNotNull{it.spec?.label}.distinct()
            if(labels.isEmpty())return end("Stremio didn't expose any identifiable languages.")
            return end(labels.take(8).joinToString()+".",MediaEvidence.OPTIONS)
        }
        if(op==PlayerOp.PICK&&want==null){
            if(request.index!=null&&(request.choices.isEmpty()||request.choices!=v.options))
                return end("Please list the current options before choosing a number.")
            val row=if(request.index!=null)rows.getOrNull(request.index) else rows.singleOrNull{it.focused}
            want=row?.spec?:return end("Which visible track?")
        }
        if(want?.code=="on"){
            want=enabledSubtitle?:prior?:rows.filter{it.spec?.code!="off"}.singleOrNull()?.spec?.takeIf{v.scroll==null}
                ?:return end("Which subtitle language?")
        }
        val spec=want?:return end("Which language?")
        if(spec.code=="off"&&kind!=TrackKind.SUBS)return end("I can't disable the soundtrack.")
        if(v.disabled&&spec.code=="off"||current?.let{spec.matches(it.text)}==true){
            if(spec.code=="off")applied=originalSubtitle
            if(kind==TrackKind.SUBS&&spec.code!="off")applied=spec
            if(request.other!=null&&!recheck){
                audioDone=true
                if(second){kind=TrackKind.AUDIO;want=request.track;recheck=true;second=false}
                else{kind=TrackKind.SUBS;want=request.other;second=true}
                selectedAt=null
                picked=false;preview=false;opened=false;reopened=false
                visited.clear();found.clear();previousCandidates=emptySet();returning=false;scanDown=false
                closing=true
                return PlayerEffect.Back
            }
            if(startSheet!=null)return end("Verified "+spec.label+".",MediaEvidence.TRACK)
            closing=true;second=false;recheck=false
            return PlayerEffect.Back
        }
        // The left column changes languages. Right-hand rows can be file
        // variants or toggles. They are evidence only, except for explicit Off.
        val leftOnly=v.hasLanguageColumn&&kind==TrackKind.SUBS&&spec.code!="off"
        if(!leftOnly&&v.multipleSources&&active==null&&kind==TrackKind.SUBS&&
            (spec.code=="off"||rows.any{spec.matches(it.text)}))
            return end("Stremio shows several subtitle sources without an active marker. Choose one in the menu.")
        if(recheck)return end("The final audio selection is unverified.")
        if(picked){
            val sentAt=selectedAt
            if(sentAt!=null&&observedAt-sentAt>=2200L)return unconfirmed(true)
            return waitMore()
        }
        inspectOnReturn=selected.size==1||v.disabled
        if(spec.code=="off"&&active==null&&rows.none{it.spec?.code=="off"})
            return end("Stremio doesn't show an active source or a subtitles off control.")
        if(spec.code=="off"&&active!=null){
            picked=true
            return PlayerEffect.Click(active.owner)
        }
        if(kind==TrackKind.AUDIO&&rows.size==1&&!rows.first().selected&&v.scroll==null)
            return end("Stremio lists only "+rows.first().spec?.label+" and doesn't mark the active soundtrack.")
        val source=if(leftOnly)emptyList() else v.sources.filter{spec.matches(it.text)}
        if(preview&&source.isEmpty())return waitMore()
        if(source.size>1)return end("Several sources match. Choose a specific source in Stremio.")
        val candidates=rows.filter{spec.matches(it.text)}
        if(candidates.size>1)return end("Several tracks match. Which version?")
        val list=v.scroll?.let{v.nodes[it]}
        if(!preview&&list!=null&&op!=PlayerOp.PICK&&!returning){
            if(!scanDown&&list.up)return scroll(v,true)
            scanDown=true
            val onPage=candidates.map{it.text}.toSet()
            if(onPage.any{it in found&&it !in previousCandidates})
                return end("The same language appeared on separate pages. Choose a visible track.")
            found.addAll(onPage)
            previousCandidates=onPage
            if(found.size>1)return end("Several tracks match. Which version?")
            if(list.down)return scroll(v,true)
            returning=true
        }
        if(candidates.isEmpty()&&source.isEmpty()&&found.size==1&&list?.up==true)return scroll(v,true)
        val candidate=source.singleOrNull()?:candidates.singleOrNull()
            ?:return end("I couldn't find "+spec.label+" in this menu.")
        if(leftOnly||version215&&kind==TrackKind.SUBS&&spec.code!="off"){
            if(candidate in v.sources)return end("I can't verify which subtitle source is active.")
            picked=true
        }else if(kind==TrackKind.SUBS&&spec.code!="off"&&source.isEmpty()&&
            (v.sources.isNotEmpty()||candidate.column>=0)){
            preview=true
        }else picked=true
        return PlayerEffect.Click(candidate.owner)
    }
}
