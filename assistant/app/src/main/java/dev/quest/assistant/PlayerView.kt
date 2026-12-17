package dev.quest.assistant

/** One immutable observation. Indices are valid only in this tree. */
internal data class PlayerNode(val text:String="",val parent:Int=-1,val click:Boolean=false,
    val selected:Boolean=false,val focused:Boolean=false,val up:Boolean=false,val down:Boolean=false,
    val width:Int=0,val height:Int=0,val state:String="",val range:Int?=null,val end:Int?=null,
    val editable:Boolean=false,val focusable:Boolean=false,val interactive:Boolean=false)
internal data class TrackRow(val owner:Int,val text:String,val selected:Boolean,val focused:Boolean,val column:Int){
    val spec=TrackSpec.read(text)
}

internal class PlayerView(val nodes:List<PlayerNode>,episodeTitle:String?=null){
    val labels=nodes.map{it.text}.filter{it.isNotBlank()}
    private val keys=nodes.map{MediaRules.normalized(it.text)}
    private val children=nodes.indices.groupBy{nodes[it].parent}
    fun ancestors(i:Int)=generateSequence(i){nodes.getOrNull(it)?.parent?.takeIf{p->p>=0}}.take(20)
    fun owner(i:Int)=ancestors(i).take(4).firstOrNull{nodes[it].click}
    // The compact audio dialog has no drag handle. Require a static heading,
    // followed by only actionable language rows in a single sibling list.
    private fun formatOnly(i:Int)=keys[i]=="5 1 surround sound aac"
    private fun compactAudio():Boolean {
        val labels=keys.indices.filter{keys[it].isNotBlank()}
        val header=labels.firstOrNull()?:return false
        if(keys[header]!="audio tracks"||owner(header)!=null||labels.size<2)return false
        val parents=labels.drop(1).map{i->
            val own=owner(i)?:return false
            if((!formatOnly(i)&&TrackSpec.read(keys[i])?.code in setOf(null,"off"))||nodes[own].parent<0)return false
            nodes[own].parent
        }
        return parents.distinct().size==1&&nodes[parents.first()].parent==nodes[header].parent
    }
    // Compact 2.1.5 sheets have no handle. Bind rows to the two columns before
    // considering the variable set of adjustment buttons. Neither a button
    // nor a label outside the columns can become a selectable track.
    private val delayKeys=setOf("delay","subtitle delay","subtitles delay")
    private val formatKeys=setOf("ssa","ass","srt","vtt","subrip","webvtt")
    private data class SubtitleColumns(val languageOwners:Set<Int>,val sourceOwners:Set<Int>)
    private fun compactSubtitles():SubtitleColumns?{
        val header=keys.indexOfFirst{it.isNotEmpty()}
        if(header<0||keys[header]!="subtitles"||owner(header)!=null||header in children)return null
        val root=nodes[header].parent
        val group=children[root]?:return null
        if(root<0||group.size<4||group.first()!=header||nodes[root].click)return null
        if(nodes.indices.any{i->nodes[i].editable||root !in ancestors(i)&&
            (keys[i].isNotBlank()||nodes[i].click||nodes[i].interactive)})return null
        val controls=group.drop(1)
        val delays=controls.filter{keys[it] in delayKeys}
        if(delays.size>1||delays.any{it in children||nodes[it].click||nodes[it].interactive})return null
        val body=controls-delays.toSet()
        if(body.size<3)return null

        // Every visible label needs a unique actionable row below its own
        // column. A merged owner cannot represent two different languages.
        fun rows(column:Int):Map<Int,List<Int>>?{
            if(nodes[column].click||keys[column].isNotEmpty())return null
            val descendants=nodes.indices.filter{column in ancestors(it)}
            val labels=descendants.filter{keys[it].isNotEmpty()}
            if(labels.isEmpty())return null
            val rows=labels.groupBy{i->
                val own=owner(i)?:return null
                if(column !in ancestors(own))return null
                own
            }
            if(descendants.any{nodes[it].click&&it !in rows})return null
            return rows
        }
        val lang=rows(body[0])?:return null
        if(lang.values.any{row->row.map{keys[it]}.distinct().singleOrNull()?.let{TrackSpec.read(it,true)}==null})
            return null
        if(body.size==3&&delays.isEmpty()&&keys[body[1]]=="subtitles disabled"&&
            keys[body[2]].matches(Regex("no (?:subtitle )?track selected"))&&
            body.drop(1).none{it in children||nodes[it].click||nodes[it].interactive})
            return SubtitleColumns(lang.keys,emptySet())

        // Invisible controls are omitted by the collector. Disabled leaves
        // can remain in the tree but no longer advertise a click action.
        val adjustments=body.drop(2)
        if(adjustments.size !in 4..6||adjustments.any{
            it in children||keys[it].isNotEmpty()||nodes[it].up||nodes[it].down||nodes[it].range!=null
        }||adjustments.count{nodes[it].click||nodes[it].interactive}<4)return null
        val sources=rows(body[1])?:return null
        for(row in sources.values){
            val labels=row.map{keys[it]}.distinct()
            val name=labels.filterNot{it in formatKeys}.singleOrNull()?:return null
            if(labels.size>2||labels.size==1&&TrackSpec.read(name,true)==null)return null
        }
        return SubtitleColumns(lang.keys,sources.keys)
    }
    private val compact=compactSubtitles()
    private val modal=compactAudio()||compact!=null||keys.any{it in setOf("drag handle","close sheet","close bottom sheet")}
    val sheet=if(modal)TrackKind.entries.singleOrNull{k->keys.contains(MediaRules.normalized(k.title))} else null
    val layoutCounts:String get(){
        val header=keys.indexOf("subtitles")
        if(sheet!=null||header<0)return ""
        val group=children[nodes[header].parent].orEmpty()
        val blank=group.filter{keys[it].isEmpty()&&it !in children}
        return "children="+group.size+" anonymous="+blank.size+
            " interactive="+blank.count{nodes[it].click||nodes[it].interactive}+" delay="+keys.any{it in delayKeys}
    }
    val clock=StremioPlayer.clock(labels)?:if(keys.contains("audio tracks")&&keys.contains("playback speed")&&
        nodes.any{it.range!=null}&&keys.any{it.contains(Regex("""\b(?:s\d+ ?e\d+|\d+x\d+)\b"""))})
        StremioPlayer.clock(labels,true) else null
    val overlay=!modal&&clock!=null
    val hidden=nodes.size in 1..8&&labels.isEmpty()&&nodes.none{it.click||it.down||it.up||it.editable||it.interactive}
    val loading=keys.any{it in setOf("loading","buffering","error","retry","reconnecting","playback error")}
    fun button(vararg wanted:String)=keys.indices.filter{keys[it] in wanted}.mapNotNull{owner(it)}.distinct().singleOrNull()
    private val columns=nodes.indices.filter{nodes[it].down||nodes[it].up}
    private fun row(i:Int):TrackRow?{
        val own=owner(i)?:return null
        val n=nodes[own]
        val path=ancestors(i).takeWhile{it!=own}.plus(sequenceOf(own))
        return TrackRow(own,nodes[i].text,path.any{nodes[it].selected||MediaRules.normalized(nodes[it].state) in setOf("selected","checked","active")},
            n.focused,ancestors(own).firstOrNull{it in columns}?:-1)
    }
    private val formats=if(sheet==TrackKind.SUBS)keys.indices.filter{
        keys[it] in formatKeys
    }.mapNotNull(::owner).toSet() else emptySet()
    val multipleSources get()=(compact?.sourceOwners?.size?:formats.size)>1
    private val rows=if(sheet==null)emptyList() else nodes.indices.mapNotNull{i->
        if(nodes[i].text.isEmpty()||TrackSpec.read(nodes[i].text)==null)null else row(i)
    }.distinctBy{it.owner}
    private val group=rows.filter{it.owner !in formats}.groupBy{nodes[it.owner].parent}.filterValues{it.size>1}.keys.singleOrNull()
    private val langColumn=group?.takeIf{it in columns}?:rows.firstOrNull{it.column>=0}?.column
    val languages=when{
        sheet!=TrackKind.SUBS->rows
        compact!=null->rows.filter{it.owner in compact.languageOwners}
        formats.isNotEmpty()->rows.filter{it.owner !in formats}
        group!=null->rows.filter{nodes[it.owner].parent==group}
        langColumn!=null->rows.filter{it.column==langColumn}
        else->rows
    }
    // Only bind ordinals when spoken labels and enabled rows correspond one-to-one.
    val options=languages.mapNotNull{it.spec}.takeIf{
        it.size==languages.size&&it.distinct().size==it.size
    }.orEmpty()
    val unnamedAudio=sheet==TrackKind.AUDIO&&keys.indices.any{formatOnly(it)&&owner(it)!=null}
    val disabled=sheet==TrackKind.SUBS&&"subtitles disabled" in keys
    val delay=sheet==TrackKind.SUBS&&keys.any{it in delayKeys}
    val sources=if(compact!=null)rows.filter{it.owner in compact.sourceOwners} else rows-languages.toSet()
    fun activeSource(version215:Boolean)=sources.singleOrNull()?.takeIf{
        version215&&!multipleSources&&delay&&!disabled&&it.owner !in languages.map{r->r.owner}&&
            (compact==null||it.owner in formats&&it.spec?.code !in setOf(null,"off","original"))
    }
    // The full-width, numbered episode rows are direct children of the vertical
    // container. Season tabs are a separate horizontal list inside it.
    private val episodePages=if(episodeTitle==null||modal||overlay||
        MediaRules.normalized(episodeTitle) !in keys)emptyMap() else columns.mapNotNull{column->
        val n=nodes[column]
        if(n.width<=0||n.height<=0)return@mapNotNull null
        val numbers=children[column].orEmpty().filter{row->
            nodes[row].click&&nodes[row].width>=n.width*0.7f
        }.mapNotNull{row->
            nodes.indices.filter{row in ancestors(it)}.mapNotNull{
                Regex("""^(\d{1,4})\.\s+""").find(nodes[it].text)?.groupValues?.get(1)?.toIntOrNull()
            }.distinct().singleOrNull()
        }
        if(numbers.size>=2&&numbers.zipWithNext().all{(a,b)->a<b})column to numbers else null
    }.toMap()
    val episodeNumbers=episodePages.values.singleOrNull()
    val scroll=if(episodeTitle!=null)episodePages.keys.singleOrNull() else langColumn?:columns.singleOrNull()?.takeIf{
        sheet!=null||keys.any{key->key in setOf("episodes","streams","select stream","select a stream")}
    }
    val viewport=episodeNumbers?.map{it.toString()}?:scroll?.let{c->keys.indices.filter{keys[it].isNotEmpty()&&c in ancestors(it)}.map{keys[it]}}.orEmpty()
    val listPage=!modal&&!overlay&&scroll!=null
    val title=if(!overlay)null else keys.firstOrNull{it.contains(Regex("""\b(?:s\d+ ?e\d+|\d+x\d+|season \d+ episode \d+)\b"""))}
    fun matches(identity:PlayerIdentity):Boolean {
        val episode=identity.episode
        return if(episode==null)StremioPlayer.matchesMovie(labels,identity.series)
            else StremioPlayer.matches(labels,identity.series,episode)
    }
    fun compatible(other:PlayerView):Boolean =
        sheet==other.sheet&&overlay==other.overlay&&hidden==other.hidden&&title==other.title&&
        clock?.duration==other.clock?.duration&&languages==other.languages&&sources==other.sources&&
        viewport==other.viewport&&disabled==other.disabled&&delay==other.delay&&loading==other.loading&&
        multipleSources==other.multipleSources&&nodes.size==other.nodes.size
    fun transport(movie:StremioSeries?=null):Pair<Int,PlaybackControl?>?{
        if(!overlay||loading)return null
        val named=nodes.indices.mapNotNull{i->MediaRules.playbackButton(nodes[i].text)?.let{op->owner(i)?.let{it to op}}}.distinct()
        if(named.isNotEmpty())return named.singleOrNull()
        if(movie?.movieYear!=null){
            if(!StremioPlayer.matchesMovie(labels,movie))return null
            val width=nodes.first().width
            if(width<=0)return null
            val principal=nodes.indices.singleOrNull{i->
                val n=nodes[i]
                n.click&&i !in children&&n.text.isEmpty()&&n.parent>=0&&
                    kotlin.math.abs(n.width-n.height)<=2&&n.width.toFloat()/width in 0.30f..0.35f
            }?:return null
            return if(children[nodes[principal].parent]?.size==1)principal to null else null
        }
        // 2.1.5 transport group: exactly two unlabeled leaf actions. The
        // principal square is twice the size of the adjacent secondary one.
        val groups=children.filterKeys{it>=0}.values.filter{group->group.size==2&&group.all{
            val n=nodes[it]
            n.click&&n.text.isEmpty()&&it !in children&&n.width>0&&kotlin.math.abs(n.width-n.height)<=2
        }}
        val pair=groups.singleOrNull()?:return null
        return if(nodes[pair[0]].width.toFloat()/nodes[pair[1]].width in 1.85f..2.15f)pair[0] to null else null
    }
    companion object{
        fun board(keys:List<String>)=keys.containsAll(listOf("discover","library"))&&
            keys.any{it=="home"||it=="board"}&&keys.any{it=="settings"||it=="addons"||it=="continue watching"}&&
            "playback speed" !in keys
        // Only for the episode destination and its bound list, never for a row action.
        fun inertDescription(label:String,readingEpisodes:Boolean,interactive:Boolean):Boolean =
            readingEpisodes&&!interactive&&label.length>80&&
                Regex("""(?i)\bregister\b""").containsMatchIn(label)&&
                !MediaRules.unsafe(label.replace(Regex("""(?i)\bregister\b""")," "))
        fun moved(before:List<String>,after:List<String>,down:Boolean):Boolean{
            if(before==after||before.isEmpty()||after.isEmpty())return false
            val a=if(down)before else after
            val b=if(down)after else before
            return (1..minOf(a.size,b.size)).any{k->a.takeLast(k)==b.take(k)&&
                a.takeLast(k).any{key->a.count{it==key}==1&&b.count{it==key}==1}&&
                (a.size>k||b.size>k)}
        }
    }
}
