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
    // 2.1.5 also presents a handle-free subtitle dialog on Quest. Its
    // language and source columns sit beside six anonymous adjustment actions.
    // Those actions identify the layout only. They are never selection targets.
    private fun compactSubtitles():Boolean{
        val header=keys.indexOfFirst{it.isNotEmpty()}
        if(header<0||keys[header]!="subtitles"||owner(header)!=null)return false
        val root=nodes[header].parent
        val group=children[root]?:return false
        if(root>=0&&group.size==4&&group.first()==header&&keys[group[2]]=="subtitles disabled"&&
            keys[group[3]].matches(Regex("no (?:subtitle )?track selected"))&&
            !nodes[group[2]].click&&!nodes[group[3]].click){
            val rows=keys.indices.filter{keys[it].isNotEmpty()&&group[1] in ancestors(it)}
            return rows.isNotEmpty()&&rows.all{owner(it)!=null&&TrackSpec.read(keys[it])!=null}
        }
        if(root<0||group.size!=9||group.first()!=header||group.takeLast(6).any{
            !nodes[it].click||keys[it].isNotEmpty()||it in children
        })return false
        val lang=group[1]
        val sources=group[2]
        val labels=keys.indices.filter{keys[it].isNotEmpty()&&it!=header}
        if(labels.none{lang in ancestors(it)}||labels.none{sources in ancestors(it)})return false
        return labels.all{i->
            when{
                lang in ancestors(i)->owner(i)!=null&&TrackSpec.read(keys[i])!=null
                sources in ancestors(i)->owner(i)!=null||keys[i]=="subtitles disabled"
                else->false
            }
        }
    }
    private val modal=compactAudio()||compactSubtitles()||keys.any{it in setOf("drag handle","close sheet","close bottom sheet")}
    val sheet=if(modal)TrackKind.entries.singleOrNull{k->keys.contains(MediaRules.normalized(k.title))} else null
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
        keys[it] in setOf("ssa","ass","srt","vtt","subrip","webvtt")
    }.mapNotNull(::owner).toSet() else emptySet()
    val multipleSources get()=formats.size>1
    private val rows=if(sheet==null)emptyList() else nodes.indices.mapNotNull{i->
        if(nodes[i].text.isEmpty()||TrackSpec.read(nodes[i].text)==null)null else row(i)
    }.distinctBy{it.owner}
    private val group=rows.filter{it.owner !in formats}.groupBy{nodes[it.owner].parent}.filterValues{it.size>1}.keys.singleOrNull()
    private val langColumn=group?.takeIf{it in columns}?:rows.firstOrNull{it.column>=0}?.column
    val languages=when{
        sheet!=TrackKind.SUBS->rows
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
    val delay=sheet==TrackKind.SUBS&&keys.any{it=="delay"||it=="subtitle delay"||it=="subtitles delay"}
    val sources=rows-languages.toSet()
    fun activeSource(version215:Boolean)=sources.singleOrNull()?.takeIf{
        version215&&!multipleSources&&delay&&!disabled&&it.owner !in languages.map{r->r.owner}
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
