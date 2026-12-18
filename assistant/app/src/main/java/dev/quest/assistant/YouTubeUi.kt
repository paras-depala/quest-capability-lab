package dev.quest.assistant

/** A single Android accessibility snapshot of the approved YouTube window. */
internal class YouTubeUi(private val nodes: List<Node>) {
    data class Node(
        val parent: Int? = null,
        val labels: List<String> = emptyList(),
        val id: String = "",
        val clickable: Boolean = false,
        val dismissible: Boolean = false,
        val enabled: Boolean = true,
        val editable: Boolean = false,
        val password: Boolean = false,
        val collection: Boolean = false,
        val viewClass: String = "",
        val bounds: Bounds? = null,
        val scrollable: Boolean = false,
        val selected: Boolean = false
    ) {
        val safe get() = enabled && !editable && !password && !MediaRules.unsafe(labels.joinToString(" "), id)
    }

    sealed interface Prompt {
        data object Absent : Prompt
        data object Blocked : Prompt
        data class Close(val index: Int, val dismissAction: Boolean = false) : Prompt
    }

    data class Video(val title: String, val card: Int, val click: Int?)

    private companion object {
        private val promptTitle = "do more with youtube"
        private val promptCopy = setOf("sign in now to watch your movies and shows", "sign in", "sign in button")
        private val closeLabels = setOf("close", "close dialog", "close pop up", "dismiss", "dismiss dialog", "not now", "no thanks")
        private val closeIds = setOf("close", "close_button", "dismiss", "dismiss_button", "dialog_close", "modal_close")
        private val duration = Regex(
            """(?:duration[ :]+)?(?:(?:\d{1,2}:)?\d{1,2}:\d{2}|\d+\s+(?:hours?|minutes?|seconds?)(?:[, ]+\d+\s+(?:minutes?|seconds?))*)""",
            RegexOption.IGNORE_CASE
        )
        private val questResultGrid = "results_recycler_view"
        private val questViews = Regex(
            """\d[\d.,]*(?:\s*(?:[kmb]|thousand|million|billion))?\s+views?""", RegexOption.IGNORE_CASE
        )
        private val questAge = Regex(
            """(?:(?:streamed|premiered)\s+)?(?:\d+\s+(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?)\s+ago|today|yesterday)""",
            RegexOption.IGNORE_CASE
        )
        private val videoIds = setOf("video", "video_card", "video_tile", "video_title", "video_thumbnail", "video_result")
        private val thumbnailIds = setOf("thumbnail", "video_thumbnail", "thumbnail_button")
        private val adMarker = Regex("""\b(?:ads?|sponsored|advertisement|promoted|rent|purchase)\b""")
        private val playerAd = Regex("""^ad \d+ of \d+(?: .*)?$""")
        private val otherFeed=Regex("""\b(?:player|sidebar|engagement|panel2|comments?|dialog|overlay|playlist|queue|history|library|account|settings|notifications?|suggestions?|autocomplete|search|results|menu)\b""")
        private val homeCards=videoIds+setOf("video_container","video_item","compact_video")
        private val destinations=setOf("home","youtube home","search","search results","shorts","explore","subscriptions",
            "library","history","you","watch later","playlists","downloads","purchases","movies","settings","account")
        private val navigation=Regex("""\b(?:tab|navigation|nav|rail|destination|pivot)\b""")
        private val skipWords=setOf("skip ad","skip ads")
        private val skipIds=setOf("skip_ad_button_container","skip_ad_button","skip_ads_button",
            "ad_skip_button","skip_ad","skip_ads")
        private val countdown=Regex("""(?:(?:skip(?: ads?)?|ad ends) in \d+(?:s| seconds?| \d{2})?|ad \d{1,2} \d{2})""")
        private val dialogId=Regex("""\b(?:dialog|popup|modal|consent|action sheet)\b""")
        private val creativeId=Regex("""\b(?:creative|cta|sponsored|promotion|advertiser|link|visit|thumbnail|banner|card|title)\b""")
        private val partPattern=Regex("ad ([1-9]) of ([2-9])")
        private val adRows=setOf("ad","ad_row","ad_card","ad_renderer","ad_container","sponsored_card","promoted_card","promoted_video")
        private val adLabels=setOf("ad","advertisement","sponsored","promoted")
        private val feedId=Regex("""\b(?:home|feed|browse|grid|recycler)\b""")
        private val camelCase=Regex("([a-z])([A-Z])")
    }

    private val children = nodes.indices.groupBy { nodes[it].parent }
    fun prompt(): Prompt {
        val headings = nodes.indices.filter { index -> nodes[index].labels.any { key(it) == promptTitle } }
        if (headings.isEmpty() || nodes.none { node -> node.labels.any { key(it) in promptCopy } }) return Prompt.Absent
        for (heading in headings) {
            for (owner in ancestors(heading, 5)) {
                val panel = branch(owner, 28) ?: continue
                if (panel.any { nodes[it].collection || nodes[it].editable || nodes[it].password }) continue
                val words = panel.flatMap { nodes[it].labels }.map(::key)
                if (words.none { it in promptCopy }) continue
                if (words.any { it !in promptCopy && MediaRules.unsafe(it) }) return Prompt.Blocked
                val close = panel.mapNotNull { index ->
                    val node = nodes[index]
                    val namedClose = node.labels.any { key(it) in closeLabels || it.trim() == "×" } ||
                        (node.labels.all { key(it).isEmpty() } && resource(node.id) in closeIds)
                    // The close icon can carry the label while its immediate parent owns the action.
                    if (!namedClose || !node.safe || index == owner) return@mapNotNull null
                    ancestors(index, 2).takeWhile { it != owner && nodes[it].safe }
                        .firstOrNull { nodes[it].clickable }
                }.distinct()
                if (close.size == 1) return Prompt.Close(close.single())
                if (close.isEmpty() && nodes[owner].safe && nodes[owner].dismissible) return Prompt.Close(owner, dismissAction = true)
                return Prompt.Blocked
            }
        }
        return Prompt.Blocked
    }

    fun videos(request: MediaRequest): List<Video> {
        val matchRequest = if (request.play) request else request.copy(topic = true)
        val titles = nodes.indices.mapNotNull { index ->
            val node = nodes[index]
            if (!node.safe || node.collection || MediaRules.suggestion(node.id)) return@mapNotNull null
            questVideo(index, matchRequest)?.let { return@mapNotNull it }
            // Never fall through to a title-only match when a creator is required.
            if(matchRequest.youtube?.creator!=null)return@mapNotNull null
            val title = matchingTitle(matchRequest, node) ?: return@mapNotNull null
            videoAt(index, title, matchRequest)
        }
        return titles.distinctBy { it.click ?: it.card }
    }

    // Quest groups Shorts under a nested carousel. The visible title is followed
    // by a localized view count and a dedicated Play short action, without duration.
    private fun short(index:Int):Video? {
        val n=nodes[index]
        if(!n.clickable||!n.safe||n.editable||n.password)return null
        val path=ancestors(index,7).toList()
        val grid=path.indexOfFirst{nodes[it].collection&&resource(nodes[it].id)==questResultGrid}
        if(grid<1||path.take(grid).any{isSensitiveResult(nodes[it])||nodes[it].password||nodes[it].editable})return null
        val labels=n.labels.filter{it.endsWith(" - Play short",ignoreCase=true)}
        val description=labels.distinct().singleOrNull()?.dropLast(" - Play short".length)?:return null
        val comma=description.lastIndexOf(", ")
        if(comma<1||!questViews.matches(description.substring(comma+2)))return null
        val title=description.substring(0,comma).trim().takeIf{it.isNotEmpty()}?:return null
        return Video(title,index,index)
    }

    /** This viewport is live, not a claim that a prior search succeeded. */
    data class Browse(
        val videos:List<Video>, val identities:List<Pair<String,String>>,
        val scroll:Int?, val results:Boolean, private val surface:List<String>,
        private val viewport:Bounds?, private val positions:List<Bounds?>
    ) {
        private fun samePage(before:Browse)=results==before.results&&surface==before.surface&&
            viewport==before.viewport&&before.scroll!=null

        fun changedFrom(before:Browse)=samePage(before)&&identities!=before.identities

        fun movedFrom(before:Browse,down:Boolean):Boolean {
            if(!samePage(before))return false
            // A completely new page can prove a change, not its direction.
            val deltas=before.identities.mapIndexedNotNull { i,id ->
                if(before.identities.count{it==id}!=1)return@mapIndexedNotNull null
                val j=identities.indices.singleOrNull{identities[it]==id}?:return@mapIndexedNotNull null
                val start=before.positions[i]?:return@mapIndexedNotNull null
                val end=positions[j]?:return@mapIndexedNotNull null
                if(start.left!=end.left||start.right!=end.right)return@mapIndexedNotNull null
                start.top-end.top
            }
            return if(down)deltas.any{it>2}&&deltas.none{it< -2} else deltas.any{it< -2}&&deltas.none{it>2}
        }
    }

    private fun visibleOrder(videos:List<Video>):List<Video> {
        val visible=videos.filter{video->
            val box=nodes[video.card].bounds?:return@filter true
            box.left<box.right&&box.top<box.bottom&&ancestors(video.card,nodes.size).drop(1).all{i->
                val owner=nodes[i]
                !owner.collection||owner.bounds?.overlaps(box)!=false
            }
        }
        // Keep the old accessibility order if Android omitted *all* geometry.
        if(visible.none{nodes[it.card].bounds!=null})return visible
        if(visible.any{nodes[it.card].bounds==null})return emptyList()
        fun box(v:Video)=requireNotNull(nodes[v.card].bounds)
        val byTop=visible.sortedBy{box(it).top}
        val ordered=mutableListOf<Video>()
        var first=0
        while(first<byTop.size){
            val anchor=box(byTop[first])
            var end=first+1
            while(end<byTop.size){
                val next=box(byTop[end])
                // Allow small baseline offsets between cards in the same visual row.
                if(next.top-anchor.top>minOf(anchor.bottom-anchor.top,next.bottom-next.top)/4)break
                end++
            }
            val row=byTop.subList(first,end).sortedBy{box(it).left}
            if(row.zipWithNext().any{(a,b)->box(a).overlaps(box(b))})return emptyList()
            ordered.addAll(row)
            first=end
        }
        return ordered
    }

    private fun conflictingTab(n:Node,results:Boolean):Boolean {
        if(!n.selected)return false
        val id=key(resource(n.id))
        val names=n.labels.map{key(it).removeSuffix(" selected").removeSuffix(" button").removeSuffix(" tab")}
        val tabs=names.filter{it in destinations}
        val permitted=if(results)setOf("search","search results") else setOf("home","youtube home")
        if(tabs.isNotEmpty())return tabs.any{it !in permitted}
        return navigation.containsMatchIn(id)&&permitted.none{" $it " in " $id "}
    }
    private fun horizontal(node:Node):Boolean {
        val id=resource(node.id)
        return node.viewClass.endsWith("HorizontalScrollView")||id.contains("carousel")||
            id.contains("horizontal")||id.contains("shorts")
    }
    private fun verticalFeed(index:Int):Boolean {
        val node=nodes[index]
        val name=resource(node.id)
        if(!node.safe||node.clickable||!node.collection&&!node.scrollable||horizontal(node))return false
        return name==questResultGrid||node.viewClass.substringAfterLast('.') in setOf("RecyclerView","GridView","ScrollView","ListView")||
                feedId.containsMatchIn(key(name))
    }

    /** No title-only fallback. Require an exact Play video description, or a
     * dedicated video tile with both a title and a runtime in the same subtree. */
    private fun homeVideo(index:Int):Video? {
        val node=nodes[index]
        if(!node.safe||node.collection||isSensitiveResult(node))return null
        val id=resource(node.id)
        if(otherFeed.containsMatchIn(key(id))||!node.clickable&&id !in homeCards)return null
        val group=branch(index,24)?:return null
        if(group.any{nodes[it].collection||nodes[it].editable||nodes[it].password||
                isSensitiveResult(nodes[it])||MediaRules.suggestion(nodes[it].id)})return null
        val action=if(node.clickable)index else group.singleOrNull{thumbnail(nodes[it])}?:return null
        val descriptions=node.labels.mapNotNull{videoDescription(it,allowMissingAge=true)}.distinct()
        if(descriptions.size>1)return null
        if(descriptions.isNotEmpty())return Video(descriptions.single().first,index,action)
        if(id !in homeCards&&!(id.isEmpty()&&node.labels.any{key(it)=="play video"}))return null
        val field=group.singleOrNull{resource(nodes[it].id)=="video_title"}?:return null
        val title=nodes[field].labels.firstOrNull(String::isNotBlank)?:return null
        if(node.labels.any{key(it)!=key(title)&&key(it)!="play video"})return null
        if(group.flatMap{nodes[it].labels}.filter{duration.matches(it.trim())}.distinct().size!=1)return null
        return Video(title,index,action)
    }

    fun browse():Browse? {
        val resultLists=nodes.indices.filter{nodes[it].collection&&resource(nodes[it].id)==questResultGrid}
        val results=resultLists.isNotEmpty()
        if(resultLists.size>1||prompt()!=Prompt.Absent||nodes.any{n->
            n.password||conflictingTab(n,results)||n.editable&&(!results||resource(n.id)!="search_input_field")||
                resource(n.id) in setOf("player_ui_container","video_player","player_controls","engagement_panel_top_level_container",
                    "panel2_content_section_list","skip_ad_button_container")||
                n.labels.any{playerAd.matches(key(it))||key(it) in setOf("skip ad","skip ads","about this ad")}
        })return null
        val videos=if(results)grid() else visibleOrder(nodes.indices.mapNotNull{index->
            val video=homeVideo(index)?:return@mapNotNull null
            val path=ancestors(index,nodes.size).drop(1)
            if(path.none(::verticalFeed)||path.any{!nodes[it].safe||isSensitiveResult(nodes[it])||
                    horizontal(nodes[it])||otherFeed.containsMatchIn(key(resource(nodes[it].id)))})return@mapNotNull null
            // A child bearing a video description may still be an ad creative.
            val wrapper=path.takeWhile{!nodes[it].collection&&!nodes[it].scrollable}.lastOrNull()
            if(wrapper!=null&&branch(wrapper,36)?.none{isSensitiveResult(nodes[it])}!=true)return@mapNotNull null
            video
        }.distinctBy{it.click})
        if(videos.isEmpty())return null
        val paths=videos.map{ancestors(it.card,nodes.size).drop(1)}
        val common=paths.first().filter{i->paths.all{i in it}}
        val owner=resultLists.singleOrNull()?:common.firstOrNull(::verticalFeed)?:return null
        if(owner !in common||common.any{i->
            !nodes[i].safe||i!=owner&&otherFeed.findAll(key(resource(nodes[i].id))).any{
                !results||it.value !in setOf("search","results")
            }
        })return null
        val scroll=common.firstOrNull{nodes[it].scrollable&&verticalFeed(it)}
        val fields=nodes.filter{resource(it.id)=="search_input_field"}.flatMap{it.labels}
        val surface=listOf(nodes[owner].id,nodes[owner].viewClass,scroll?.let{nodes[it].id}.orEmpty())+fields
        return Browse(videos,videos.map(::identity),scroll,results,surface,nodes[owner].bounds,
            videos.map{nodes[it.card].bounds})
    }

    // Saved search follow-ups must never silently switch to the Home feed.
    fun grid():List<Video> = visibleOrder(nodes.indices.mapNotNull { index->
        val n=nodes[index]
        if(!n.safe||n.collection||MediaRules.suggestion(n.id))null
        else questVideo(index,null)?.takeIf{it.click!=null}?:short(index)
    })
    fun identity(video:Video):Pair<String,String> {
        val creator=nodes[video.card].labels.mapNotNull{videoDescription(it,allowMissingAge=true)}.distinct().singleOrNull()?.second
            ?:branch(video.card,24)?.filter{resource(nodes[it].id) in setOf("channel_name","video_channel","creator_name")}
                ?.mapNotNull{nodes[it].labels.firstOrNull(String::isNotBlank)}?.distinct()?.singleOrNull()
        return video.title to creator.orEmpty()
    }
    fun searchMatches(query:String):Boolean {
        val fields=nodes.filter{!it.password&&resource(it.id)=="search_input_field"}
        if(fields.isNotEmpty()&&fields.none{n->n.labels.any{key(it)==key(query)}})return false
        val terms=key(query).split(" ").filter{it.isNotEmpty()&&it !in setOf("a","the","of","on","and")}
        return terms.isNotEmpty()&&grid().any{v->
            val channel=nodes[v.card].labels.mapNotNull(::questVideoTitle).firstOrNull()?.second.orEmpty()
            val words=key(v.title+" "+channel).split(" ")
            terms.all{term->words.any{it==term||it.length>=4&&term.length>=4&&it.trimEnd('s')==term.trimEnd('s')}}
        }
    }

    private fun questVideo(index: Int, request: MediaRequest?): Video? {
        val card = nodes[index]
        val collection = card.parent?.let { nodes[it] } ?: return null
        if (!collection.collection || resource(collection.id) != questResultGrid) return null
        val (title,channel) = card.labels.mapNotNull(::questVideoTitle).distinct().singleOrNull() ?: return null
        if (request!=null && !(request.youtube?.matches(title,channel) ?: MediaRules.matches(request,title)))return null
        val group = branch(index, 18) ?: return null
        if (group.any { nodes[it].collection || nodes[it].editable || nodes[it].password ||
                isSensitiveResult(nodes[it]) }) return null
        return Video(title, index, index.takeIf { card.clickable })
    }

    // Quest's native result tile exposes one title/duration/channel/views/age/Play video description.
    private fun questVideoTitle(label: String) = videoDescription(label,allowMissingAge=false)

    private fun videoDescription(label: String, allowMissingAge:Boolean): Pair<String,String>? {
        val parts = label.split(" - ").map(String::trim)
        if (parts.size < 5 || key(parts.last()) != "play video") return null
        val age=questAge.matches(parts[parts.lastIndex-1])
        if(!age&&!allowMissingAge)return null
        val views=parts.lastIndex-(if(age)2 else 1)
        if (views<3||!questViews.matches(parts[views])) return null
        val runtime = (1 until views - 1).filter { duration.matches(parts[it]) }.singleOrNull() ?: return null
        val title=parts.take(runtime).joinToString(" - ").takeIf { it.isNotBlank() }?:return null
        // YouTube VR can insert a separate label between the duration and the creator.
        // The channel itself is the field immediately before the view count.
        val channel = parts[views - 1].takeIf { it.isNotBlank() } ?: return null
        return title to channel
    }

    private fun videoAt(index: Int, title: String, request: MediaRequest): Video? {
        val path = ancestors(index, 4)
        var observed: Video? = null
        for (owner in path) {
            if (nodes[owner].collection) break
            val card = branch(owner, 18) ?: break
            if (card.any { nodes[it].collection || nodes[it].editable || nodes[it].password }) break
            val cardTitles = card.mapNotNull { matchingTitle(request, nodes[it]) }.map(::key).distinct()
            if (cardTitles.size != 1) break
            val durations = card.asSequence().flatMap { nodes[it].labels.asSequence() }.flatMap { it.lineSequence() }
                .flatMap { it.split('•', '·').asSequence() }
                .map(String::trim).filter(duration::matches).map(::key).distinct().count()
            val namedVideoTiles = card.count { resource(nodes[it].id) == "video_title" }
            if (durations > 1 || namedVideoTiles > 1) break
            if (card.any { isSensitiveResult(nodes[it]) }) return null
            if (durations == 0 && card.none { resource(nodes[it].id) in videoIds }) continue
            val action = path.takeWhile { it in card }.firstOrNull { nodes[it].safe && nodes[it].clickable }
                ?: card.filter { thumbnail(nodes[it]) }.singleOrNull()
            if (observed == null || observed.click == null && action != null) observed = Video(title, owner, action)
        }
        return observed
    }

    private val hasAd by lazy(LazyThreadSafetyMode.NONE) { nodes.any{node->node.labels.any(::playerAdLabel)} }
    fun adVisible()=hasAd

    private fun adBlocked():Boolean {
        if(nodes.any{n->n.editable||n.password||dialogId.containsMatchIn(key(resource(n.id)))||
                n.dismissible&&resource(n.id)!="engagement_panel_top_level_container"||
                n.viewClass.contains("Dialog",ignoreCase=true)||n.labels.any{key(it)==promptTitle}})return true
        // A details heading can hide a conflicting player title in a transient
        // snapshot. Never use a recommendation or choose between two titles.
        val titles=nodes.indices.filter{resource(nodes[it].id)=="video_title"&&playerTitle(it)}
            .mapNotNull{nodes[it].labels.firstOrNull(String::isNotBlank)}.map(::key).distinct()
        return titles.size>1
    }

    private fun adRoot():Int? {
        val player=nodes.indices.singleOrNull{resource(nodes[it].id)=="player_ui_container"}?:return null
        val root=nodes[player]
        if(!root.safe||!root.clickable||root.collection||root.scrollable||
            root.labels.map(::key).filter(String::isNotEmpty).toSet()!=setOf("video player"))return null
        val panels=nodes.indices.filter{resource(nodes[it].id)=="engagement_panel_top_level_container"}
        if(panels.size>1)return null
        val details=panels.singleOrNull()
        if(details!=null){
            val panel=nodes[details]
            if(!questSurface()||panel.parent!=root.parent||!panel.safe||panel.clickable||!panel.collection||
                panel.viewClass !in setOf("","android.widget.ScrollView"))return null
        }
        if(nodes.indices.any{i->
            val n=nodes[i]
            resource(n.id) in setOf(questResultGrid,"search_input_field")||
                (n.collection||n.scrollable||resource(n.id)=="panel2_content_section_list")&&
                    (details==null||!inEngagementPanel(i))
        })return null
        // The VR player may have a blank sibling or be inside blank wrappers.
        if(ancestors(player,nodes.size).drop(1).any{
                val n=nodes[it]
                !n.safe||n.clickable||n.labels.any(String::isNotBlank)||resource(n.id) !in setOf("","content")
            })return null
        return player
    }

    // An exact action under the video surface or its own control strip. Never
    // traverse an advertiser link, another actionable node or the sidebar.
    private fun playerControl(index:Int,player:Int):Boolean {
        if(index==player)return false
        for(i in ancestors(index,7).drop(1)){
            if(i==player)return true
            if(i==nodes[player].parent&&questSurface())return true
            val n=nodes[i]
            if(!n.safe||n.clickable||n.collection||n.scrollable||n.labels.any(String::isNotBlank)||
                resource(n.id) !in setOf("","player_controls","player_controls_container",
                    "ad_controls","ad_controls_container","ad_ui_container"))return false
        }
        return false
    }

    // An advancing counter is the one unambiguous transition between two
    // consecutive ads without intervening content. Never use sidebar labels.
    fun adPart():YouTubeAdGate.Part? {
        val player=adRoot()?:return null
        val markers=nodes.indices.filter{playerControl(it,player)}.flatMap{i->
            nodes[i].labels.mapNotNull{label->
                val m=partPattern.matchEntire(key(label))?:return@mapNotNull null
                val position=m.groupValues[1].toInt()
                val total=m.groupValues[2].toInt()
                if(position<=total)YouTubeAdGate.Part(position,total) else null
            }
        }
        return markers.distinct().singleOrNull()
    }
    /** Player evidence for a bounded watch. A countdown is never an action. */
    fun adPlayer():Boolean {
        if(adBlocked())return false
        val player=adRoot()?:return false
        if(hiddenPlayerReveal()==player||engagementReveal()==player||adVisible()&&skipChoice(player)!=null)return true
        val title=playerHeading()
        return nodes.indices.any{i->
            val node=nodes[i]
            val id=resource(node.id)
            if(id in videoIds||creativeId.containsMatchIn(key(id))||!playerControl(i,player))return@any false
            if(id in skipIds&&children[i].orEmpty().any{child->nodes[child].labels.any(::playerAdLabel)})
                return@any true
            node.labels.any{playerAdLabel(it)||title!=null&&node.safe&&node.clickable&&
                MediaRules.playbackButton(it)!=null}
        }
    }

    /** Caller pins the active YouTube VR package and window at observation and
     * dispatch. A pre-roll can expose its exact Skip action before any title. */
    fun skipControl(expectedTitle:String?):Int? {
        if(!adVisible()||adBlocked()||expectedTitle!=null&&
            (key(expectedTitle).isEmpty()||conflictsWith(key(expectedTitle))))return null
        return skipChoice(adRoot()?:return null)
    }

    fun skipAd(title:String,verifiedWindow:Boolean=false):Int? {
        if(!samePlayer(title,verifiedWindow))return null
        if(nodes.any{resource(it.id)=="player_ui_container"})return skipControl(title)
        // Retain the older title-bound, flat hierarchy only. Never attach a
        // titleless watcher to this layout.
        if(!adVisible()||adBlocked()||conflictsWith(key(title))||nodes.any{it.collection||it.scrollable})return null
        return skipChoice(null)
    }

    private fun skipChoice(player:Int?):Int? {
        val legacyMarked=player==null&&nodes.any{n->n.labels.any{
            key(it) in setOf("ad","advertisement","about this ad")||playerAd.matches(key(it))}}
        return nodes.indices.filter{i->
            val button=nodes[i]
            val id=resource(button.id)
            if(!button.clickable||!button.safe||button.collection||button.scrollable||
                id.isNotEmpty()&&id !in skipIds||player!=null&&!playerControl(i,player))return@filter false
            val leaves=children[i].orEmpty()
            if(id=="skip_ad_button_container"&&leaves.size==1)return@filter false
            if(leaves.size>2||leaves.any{child->
                val n=nodes[child]
                !n.safe||n.clickable||n.collection||n.scrollable||!children[child].isNullOrEmpty()||
                    n.labels.none(String::isNotBlank)||resource(n.id) in videoIds||
                    creativeId.containsMatchIn(key(resource(n.id)))
            })return@filter false
            val labels=(button.labels+leaves.flatMap{nodes[it].labels}).map(::key).filter(String::isNotEmpty).toSet()
            when {
                leaves.size==2||labels.size==2->id in skipIds&&labels.size==2&&"skip" in labels&&labels.any{it in skipWords}
                labels.size==1->labels.single() in skipWords||legacyMarked&&labels.single()=="skip"
                else->false
            }
        }.singleOrNull()
    }

    private fun questSurface():Boolean {
        if(nodes.size<3)return false
        val root=nodes[0]
        val sibling=nodes[1]
        val player=nodes[2]
        return root.parent==null&&root.viewClass=="android.widget.FrameLayout"&&
            sibling.parent==0&&sibling.viewClass=="android.view.ViewGroup"&&
            listOf(root,sibling).all{it.safe&&!it.clickable&&!it.collection&&it.id.isBlank()&&it.labels.all(String::isBlank)}&&
            player.parent==0&&player.viewClass=="android.view.ViewGroup"&&player.safe&&player.clickable&&!player.collection&&
            resource(player.id)=="player_ui_container"&&player.labels.map(::key).toSet()==setOf("video player")
    }
    private fun playerTitle(i:Int):Boolean {
        val n=nodes[i]
        if(n.password||n.editable||MediaRules.suggestion(n.id))return false
        if(inEngagementPanel(i)&&nodes[i].parent?.let{resource(nodes[it].id)}!="engagement_panel_top_level_container")return false
        val path=ancestors(i,nodes.size)
        return path.none{j->nodes[j].collection&&!(j==n.parent&&resource(nodes[j].id)=="engagement_panel_top_level_container"&&resource(n.id)=="video_title")}
    }
    private val playerHeadings by lazy(LazyThreadSafetyMode.NONE) {
        val fields=nodes.indices.filter{resource(nodes[it].id)=="video_title"&&playerTitle(it)}
        // In the compressed Quest hierarchy the details title is a direct child.
        // A node may also carry a hint or pane description. Those aren't titles.
        val direct=fields.filter{i->nodes[i].parent?.let{resource(nodes[it].id)}=="engagement_panel_top_level_container"}
        direct.ifEmpty{fields}.mapNotNull{nodes[it].labels.firstOrNull{label->label.isNotBlank()}}
            .map(::key).distinct()
    }
    fun playerHeading():String?=playerHeadings.singleOrNull()
    fun conflictsWith(heading:String?):Boolean {
        if(heading==null)return false
        val current=playerHeadings
        return current.isNotEmpty()&&current.singleOrNull()!=heading
    }
    fun canReobserve(target:String,heading:String?,remaining:Long,used:Boolean,clicked:Boolean):Boolean {
        if(used||clicked||remaining<1500L||target!="com.google.android.apps.youtube.vr.oculus"||
            adVisible()||nodes.any{it.password||it.editable}||conflictsWith(heading))return false
        // Never infer a different destination from a transient loss of controls.
        return hiddenPlayerReveal()!=null||heading!=null&&playerHeading()==heading
    }
    fun samePlayer(title:String,verifiedWindow:Boolean=false):Boolean {
        if(title.isBlank())return false
        val fields=playerHeadings
        if(fields.isNotEmpty())return key(title) in fields&&(adVisible()||fields.size==1)
        return hiddenPlayerReveal()!=null||verifiedWindow&&nodes.size==6&&questSurface()&&
            nodes[3].parent==2&&resource(nodes[3].id)=="skip_ad_button_container"&&nodes[4].parent==3&&nodes[5].parent==3
    }
    fun controlShape():String {
        if(nodes.size !in setOf(3,6))return "other"
        return nodes.joinToString("_"){n->
            val type=when(n.viewClass){"android.widget.FrameLayout"->"f";"android.view.ViewGroup"->"v";else->"o"}
            type+(n.parent?:-1)+(if(n.safe)"s" else "x")+(if(n.clickable)"c" else "")+
                (if(n.collection)"g" else "")+(if(n.labels.isNotEmpty())"l" else "")+(if(n.id.isNotBlank())"i" else "")
        }
    }
    fun skipState(title:String,verifiedWindow:Boolean):String {
        val labelled=nodes.any{n->n.labels.any{key(it) in setOf("skip","skip ad","skip ads")}}
        return "skip_label="+labelled+" skip_ready="+(verifiedWindow&&skipControl(title)!=null)
    }
    fun titleState(title:String):String{
        val labels=nodes.filter{resource(it.id)=="video_title"&&!it.password}.flatMap{it.labels}.map(::key)
        return "primary="+playerHeadings.size+" matched="+(key(title) in playerHeadings)+" field="+labels.size+" exact="+(key(title) in labels)+" ad="+
            playerAdVisible()
    }
    fun hasSelectedTitle(title: String): Boolean {
        val expected = key(title)
        if (expected.isEmpty() || playerAdVisible()) return false
        val titles=playerHeadings
        if(titles.isNotEmpty())return titles.singleOrNull()==expected
        return nodes.indices.any { index ->
            val node = nodes[index]
            node.safe && playerTitle(index) &&
                ancestors(index, nodes.size).none { resource(nodes[it].id) == questResultGrid && nodes[it].collection } &&
                node.labels.any { titleLines(it).any { label -> key(label) == expected } }
        }
    }

    // During startup the empty player can be a loading placeholder. Observe immediately,
    // but reserve the single reveal for controls that are still hidden after loading.
    fun canRevealPlayer(elapsedMs: Long, requested: Boolean) =
        !requested && elapsedMs >= 3_500L && hiddenPlayerReveal() != null

    // A direct Pause or Resume request can reveal once, only on the verified VR surface.
    fun controlReveal(target: String, requested: Boolean, sidebarDismissed: Boolean=false): Int? =
        if (requested || target != "com.google.android.apps.youtube.vr.oculus" || playerAdVisible()) null
        else hiddenPlayerReveal() ?: if(sidebarDismissed)null else engagementReveal()

    // After an ad, the video and the populated engagement panel can be siblings.
    // The only permitted reveal here is the empty player, never a sidebar action.
    private fun engagementReveal():Int? {
        if(!questSurface()||nodes.size<5||nodes.any{it.password||it.editable}||
            children[0]!=listOf(1,2,3)||!children[1].isNullOrEmpty()||!children[2].isNullOrEmpty())return null
        val panel=nodes[3]
        if(panel.viewClass!="android.widget.ScrollView"||!panel.safe||panel.clickable||!panel.collection||
            resource(panel.id)!="engagement_panel_top_level_container")return null
        val title=children[3].orEmpty().singleOrNull{resource(nodes[it].id)=="video_title"}?:return null
        if(nodes[title].labels.none{it.isNotBlank()})return null
        return 2
    }

    fun inEngagementPanel(index:Int)=ancestors(index,nodes.size).any{
        resource(nodes[it].id)=="engagement_panel_top_level_container"
    }

    // Quest exposes the empty ViewGroup beside the player or wrapping it.
    fun hiddenPlayerReveal(): Int? {
        if (nodes.size != 3) return null
        if(questSurface())return 2
        val player = nodes.indices.singleOrNull { index ->
            val node = nodes[index]
            node.safe && node.clickable && !node.collection &&
                resource(node.id) == "player_ui_container" &&
                node.labels.map(::key).filter { it.isNotEmpty() }.toSet() == setOf("video player")
        } ?: return null
        val path = ancestors(player, nodes.size).toList()
        return player.takeIf {
            path.distinct().size == nodes.size && path.drop(1).all { index ->
                val wrapper = nodes[index]
                wrapper.safe && !wrapper.clickable && !wrapper.collection &&
                    wrapper.labels.all { key(it).isEmpty() }
            }
        }
    }

    /** Only the active VR player's engagement panel can own these actions. */
    enum class SidebarAction { DISMISS, CLOSE, PLAYER, PLAY, UP, DOWN }
    data class Bounds(val left:Int,val top:Int,val right:Int,val bottom:Int) {
        fun overlaps(other:Bounds) = minOf(right,other.right)>maxOf(left,other.left) &&
            minOf(bottom,other.bottom)>maxOf(top,other.top)
    }
    data class SidebarRow(val title:String?,val click:Int?,val bounds:Bounds?,val byline:String?=null)
    sealed interface Sidebar {
        data class Missing(val reason:String):Sidebar
        data class Ready(val action:SidebarAction,val node:Int,val heading:String,
                         val rows:List<SidebarRow> = emptyList(),val title:String?=null):Sidebar
    }
    private fun sidebarAd(item:Int,group:List<Int>):Boolean {
        val id=resource(nodes[item].id)
        val names=group.flatMap{nodes[it].labels}.map(::key).filter(String::isNotEmpty)
        if(id in adRows)return names.any{it in adLabels}
        // Never skip an isolated badge whose relationship to the next card is unknown.
        return id.isEmpty()&&group.size==1&&nodes[item].clickable&&names.isNotEmpty()&&names.all{it in adLabels}
    }
    private fun sidebarUtility(item:Int):Boolean {
        val node=nodes[item]
        if(!node.safe||!children[item].isNullOrEmpty())return false
        val names=node.labels.map(::key).filter(String::isNotEmpty)
        if(names.isEmpty())return false
        val id=resource(node.id)
        return id in setOf("","menu","menu_button","overflow_menu","overflow_button","more_button","more_options_button")&&
            names.all{it in setOf("menu","more options","more actions","options")}||
            id in setOf("section_title","section_header")&&
            names.all{it in setOf("watch next","up next","recommended","related videos","more videos")}
    }
    private val hasPlayerAd by lazy(LazyThreadSafetyMode.NONE) { detectPlayerAd() }
    fun playerAdVisible()=hasPlayerAd
    private fun detectPlayerAd():Boolean {
        if(!adVisible())return false
        // Exempt only explicit ad rows inside the one recommendation list.
        // Player labels, countdowns, Skip and unknown ad positions still block.
        val list=nodes.indices.singleOrNull{resource(nodes[it].id)=="panel2_content_section_list"}?:return true
        if(!nodes[list].collection||!inEngagementPanel(list))return true
        val excluded=children[list].orEmpty().flatMap{i->
            branch(i,28)?.takeIf{sidebarAd(i,it)}.orEmpty()
        }.toSet()
        return nodes.indices.any{i->nodes[i].labels.any{playerAdLabel(it)&&
            (i !in excluded||key(it) !in setOf("ad","advertisement"))}}
    }
    private fun sidebarProblem():String? {
        if(!questSurface())return "I couldn't verify the YouTube player beside the sidebar."
        if(nodes.any{it.password||it.editable||dialogId.containsMatchIn(key(resource(it.id)))}||
            prompt()!=Prompt.Absent)return "A prompt is in the way of the YouTube sidebar."
        if(playerAdVisible())return "An ad is in the way of the YouTube sidebar."
        if(children[0]!=listOf(1,2,3)||!children[1].isNullOrEmpty()||
            resource(nodes[3].id)!="engagement_panel_top_level_container")
            return "Open the YouTube video sidebar first. I couldn't verify it here."
        val panel=nodes[3]
        if(panel.viewClass!="android.widget.ScrollView"||!panel.safe||panel.clickable||!panel.collection||
            nodes.count{resource(it.id)=="engagement_panel_top_level_container"}!=1)
            return "I couldn't verify a single usable YouTube sidebar."
        val titles=children[3].orEmpty().filter{resource(nodes[it].id)=="video_title"}
        if(titles.size>1||titles.size==1&&playerHeading().isNullOrBlank())
            return "I couldn't identify the current video in the YouTube sidebar."
        return null
    }

    private fun sidebarClose(heading:String,rows:List<SidebarRow>):Sidebar {
        // Never press Collapse (description), Back (player) or a video's menu.
        if(nodes[3].dismissible)return Sidebar.Ready(SidebarAction.DISMISS,3,heading,rows)
        val close=children[3].orEmpty().filter { index ->
            val node=nodes[index]
            val names=node.labels.map(::key).filter(String::isNotEmpty)
            val id=resource(node.id)
            node.safe&&node.clickable&&!node.collection&&children[index].isNullOrEmpty()&&
                id in setOf("","close_button","dismiss_button","engagement_panel_close_button")&&
                names.isNotEmpty()&&names.all{it in setOf("close sidebar","dismiss sidebar","close panel",
                    "close engagement panel")||id.isNotEmpty()&&it=="close"}
        }
        if(close.size==1)return Sidebar.Ready(SidebarAction.CLOSE,close.single(),heading,rows)
        // When scrolled past Close, only the empty, verified sibling player
        // can dismiss the panel. Never tap a player with controls over it.
        if(close.isEmpty()&&children[2].isNullOrEmpty())return Sidebar.Ready(SidebarAction.PLAYER,2,heading,rows)
        return Sidebar.Missing("YouTube didn't expose a unique way to close this sidebar.")
    }

    fun sidebar(command:YouTubeSidebar,canScroll:((Int,Boolean)->Boolean)?=null):Sidebar {
        sidebarProblem()?.let{return Sidebar.Missing(it)}
        val panel=3
        val heading=playerHeading().orEmpty()
        // Quest scrolls the direct video title and Close button out of the
        // accessibility tree. Require the real recommendation list and a
        // usable row in their absence, even when the request is to close.
        val header=children[panel].orEmpty().any{resource(nodes[it].id)=="video_title"}
        if(command==YouTubeSidebar.Close&&header)return sidebarClose(heading,emptyList())
        val list=nodes.indices.singleOrNull{resource(nodes[it].id)=="panel2_content_section_list"}
            ?:return Sidebar.Missing("I couldn't identify the sidebar's video list.")
        val path=ancestors(list,6).takeWhile{it!=panel}
        if(path.lastOrNull()?.let{nodes[it].parent}!=panel||!nodes[list].collection||
            path.any{!nodes[it].safe||nodes[it].clickable||it!=list&&nodes[it].collection})
            return Sidebar.Missing("This sidebar doesn't expose a usable video list.")
        val visible=children[list].orEmpty().mapNotNull{sidebarRow(it,list)}
        // Hierarchy order can differ from screen order after RecyclerView reuses a tile.
        // Where a whole viewport has geometry, retain only a clear visual ordering.
        val rows=if(visible.all{it.bounds!=null})visible.sortedWith(
            compareBy<SidebarRow>{it.bounds?.top}.thenBy{it.bounds?.left}) else visible
        if(rows.isEmpty()||rows.none{it.title!=null})return Sidebar.Missing("I couldn't identify any visible sidebar videos.")
        if(!header&&rows.none{it.click!=null})
            return Sidebar.Missing("I couldn't verify a playable row in the scrolled YouTube sidebar.")
        if(command==YouTubeSidebar.Close)return sidebarClose(heading,rows)
        if(command is YouTubeSidebar.Scroll){
            // The list can be at its first item while the surrounding ScrollView
            // has moved the title off screen. Only the latter then offers Up.
            // Pick exactly one owner before dispatch. Never retry a rejected action.
            val target=when{
                canScroll==null||canScroll(list,command.down)->list
                canScroll(panel,command.down)->panel
                else->return Sidebar.Missing("YouTube doesn't offer more scrolling in that direction here.")
            }
            return Sidebar.Ready(if(command.down)SidebarAction.DOWN else SidebarAction.UP,target,heading,rows)
        }
        val number=(command as YouTubeSidebar.Play).index
        if(number !in 1..rows.size)return Sidebar.Missing("Video $number isn't visible in the YouTube sidebar.")
        if(rows.any{it.bounds!=null}&&(rows.any{it.bounds==null}||
                rows.zipWithNext().any{(first,next)->requireNotNull(first.bounds).overlaps(requireNotNull(next.bounds))}))
            return Sidebar.Missing("I couldn't tell which order the sidebar videos are in.")
        val row=rows[number-1]
        // Never silently substitute the next safe result for an unknown ordinal.
        if(row.title==null||row.click==null||rows.take(number).any{it.title==null}||
            rows.count{it.title==row.title}!=1||row.title==heading)
            return Sidebar.Missing("I couldn't safely identify sidebar video $number.")
        return Sidebar.Ready(SidebarAction.PLAY,row.click,heading,rows,row.title)
    }

    private fun sidebarRow(item:Int,list:Int):SidebarRow? {
        val bounds=nodes[item].bounds
        val viewport=nodes[list].bounds
        if(bounds!=null&&viewport!=null&&!bounds.overlaps(viewport))return null
        val unknown=SidebarRow(null,null,bounds)
        val group=branch(item,28)?:return unknown
        if(group.any{nodes[it].collection||nodes[it].password||nodes[it].editable})return unknown
        if(sidebarAd(item,group)||sidebarUtility(item))return null
        if(group.any{isSensitiveResult(nodes[it])||MediaRules.suggestion(nodes[it].id)})return unknown
        val headings=group.filter{resource(nodes[it].id)=="video_title"}
        val composites=group.flatMap{i->nodes[i].labels.mapNotNull{questVideoTitle(it)?.first}}
        // A static section heading doesn't consume an ordinal. A clickable unknown does.
        if(headings.isEmpty()&&composites.isEmpty()&&group.none{nodes[it].clickable})return null
        if(headings.size>1)return unknown
        val names=headings.mapNotNull{nodes[it].labels.firstOrNull(String::isNotBlank)}+composites
        val title=names.map(::key).distinct().singleOrNull()?.takeIf{it.isNotBlank()}?:return unknown
        val byline=group.filter{resource(nodes[it].id)=="video_byline"}
            .mapNotNull{nodes[it].labels.firstOrNull(String::isNotBlank)}.map(::key).distinct()
        if(byline.size>1)return unknown
        val videoControls=videoIds+thumbnailIds+setOf("","video_item","video_container","compact_video")
        val actions=group.filter { i ->
            val node=nodes[i]
            if(!node.safe||!node.clickable||resource(node.id) !in videoControls)return@filter false
            if(node.bounds!=null&&viewport!=null&&!node.bounds.overlaps(viewport))return@filter false
            val labels=node.labels.filter(String::isNotBlank)
            val ownsTitle=headings.singleOrNull()?.let{i in ancestors(it,group.size)}==true
            val ownsCard=labels.any{questVideoTitle(it)?.first?.let(::key)==title}
            val thumbnail=resource(node.id) in thumbnailIds&&headings.size==1
            (ownsTitle||ownsCard||thumbnail)&&labels.all{
                key(it) in setOf(title,"play video","video thumbnail","thumbnail")||
                    questVideoTitle(it)?.first?.let(::key)==title
            }
        }
        return SidebarRow(title,actions.singleOrNull(),bounds,byline.singleOrNull())
    }

    fun sidebarClosed(heading:String):Boolean {
        if(!questSurface()||children[0]!=listOf(1,2)||!children[1].isNullOrEmpty()||
            adVisible()||adBlocked()||nodes.any{it.collection||it.scrollable||
                resource(it.id) in setOf("engagement_panel_top_level_container","panel2_content_section_list")})return false
        // A hidden heading can reappear with the controls after dismissal.
        return !conflictsWith(heading.takeIf(String::isNotBlank))
    }

    fun sidebarMoved(before:Sidebar.Ready):Boolean {
        if(before.action !in setOf(SidebarAction.DOWN,SidebarAction.UP))return false
        val down=before.action==SidebarAction.DOWN
        val after=sidebar(YouTubeSidebar.Scroll(down)) as? Sidebar.Ready?:return false
        if(before.heading.isNotBlank()&&after.heading.isNotBlank()&&before.heading!=after.heading)return false
        // Re-identify visible rows. Count movement in the requested direction
        // even when the same partially visible rows remain on screen.
        val movement=before.rows.mapIndexedNotNull { index, row ->
            val name=row.title?:return@mapIndexedNotNull null
            if(before.rows.count{it.title==name}!=1)return@mapIndexedNotNull null
            val other=after.rows.indices.singleOrNull{after.rows[it].title==name}?:return@mapIndexedNotNull null
            val match=after.rows[other]
            if(row.byline!=null&&match.byline!=null&&row.byline!=match.byline)return false
            val end=match.bounds
            if(row.bounds!=null&&end!=null)row.bounds.top-end.top else index-other
        }
        return if(down)movement.any{it>0}&&movement.none{it<0} else movement.any{it<0}&&movement.none{it>0}
    }

    private fun matchingTitle(request: MediaRequest, node: Node): String? =
        node.labels.asSequence().flatMap(::titleLines).firstOrNull { label ->
            MediaRules.matches(request, label) && !key(label).startsWith("search ")
        }

    // Some cards put the title and duration in one accessibility label.
    private fun titleLines(label: String): Sequence<String> = label.lineSequence().map { line ->
        val parts = line.split('•', '·').map(String::trim)
        if (parts.drop(1).any(duration::matches)) parts.first() else line.trim()
    }

    private fun thumbnail(node: Node) = node.safe && node.clickable &&
        (resource(node.id) in thumbnailIds || node.labels.any { key(it) in setOf("thumbnail", "video thumbnail") })

    private fun isSensitiveResult(node: Node): Boolean {
        val names = node.labels.joinToString(" ")
        return MediaRules.unsafe(names, node.id) || adMarker.containsMatchIn(key(names + " " + resource(node.id)))
    }

    private fun playerAdLabel(label: String): Boolean {
        val words = key(label)
        return words in setOf("ad", "advertisement", "skip ad", "skip ads", "about this ad") ||
            playerAd.matches(words)||countdown.matches(words)
    }

    private fun ancestors(index: Int, limit: Int): List<Int> =
        generateSequence(index) { nodes[it].parent }.take(limit).toList()

    private fun branch(index: Int, limit: Int): List<Int>? {
        val subtree = mutableListOf(index)
        var position = 0
        while (position < subtree.size) {
            subtree.addAll(children[subtree[position++]].orEmpty())
            if (subtree.size > limit) return null
        }
        return subtree
    }

    // Only patterns are shared. Labels, IDs and derived state belong to this
    // one main-thread observation and expire before the next control check.
    private val keys=HashMap<String,String>()
    private val resources=HashMap<String,String>()
    private fun key(value: String) = keys.getOrPut(value){MediaRules.normalized(value)}
    private fun resource(id: String) = resources.getOrPut(id){
        id.substringAfterLast('/').replace(camelCase, "$1_$2").lowercase(java.util.Locale.ROOT)
    }
}
