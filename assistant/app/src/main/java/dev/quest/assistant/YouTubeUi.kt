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
        val viewClass: String = ""
    ) {
        val safe get() = enabled && !editable && !password && !MediaRules.unsafe(labels.joinToString(" "), id)
    }

    sealed interface Prompt {
        data object Absent : Prompt
        data object Blocked : Prompt
        data class Close(val index: Int, val dismissAction: Boolean = false) : Prompt
    }

    data class Video(val title: String, val card: Int, val click: Int?)

    private val children = nodes.indices.groupBy { nodes[it].parent }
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

    fun grid():List<Video> = nodes.indices.mapNotNull { index->
        val n=nodes[index]
        if(!n.safe||n.collection||MediaRules.suggestion(n.id))null
        else questVideo(index,null)?.takeIf{it.click!=null}?:short(index)
    }
    fun identity(video:Video):Pair<String,String> {
        val creator=nodes[video.card].labels.mapNotNull(::questVideoTitle).distinct().singleOrNull()?.second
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
    private fun questVideoTitle(label: String): Pair<String,String>? {
        val parts = label.split(" - ").map(String::trim)
        if (parts.size < 6 || key(parts.last()) != "play video") return null
        val views = parts.lastIndex - 2
        if (!questViews.matches(parts[views]) || !questAge.matches(parts[views + 1])) return null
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

    fun adVisible()=nodes.any{node->node.labels.any{playerAdLabel(it)}}
    // Never infer Skip from a countdown, location, or generic player action.
    fun skipAd(title:String,verifiedWindow:Boolean=false):Int? {
        if(!adVisible()||nodes.any{it.editable||it.password||it.collection}||!samePlayer(title,verifiedWindow))return null
        val containers=nodes.indices.filter{resource(nodes[it].id)=="skip_ad_button_container"}
        if(containers.isNotEmpty()){
            val i=containers.singleOrNull()?:return null
            val button=nodes[i]
            if(!button.safe||!button.clickable||button.labels.any{it.isNotBlank()})return null
            val labels=children[i].orEmpty()
            if(labels.size!=2||labels.any{!nodes[it].safe||nodes[it].clickable||!children[it].isNullOrEmpty()})return null
            val words=labels.flatMap{nodes[it].labels}.map(::key).toSet()
            return i.takeIf{words==setOf("skip","skip ad")||words==setOf("skip","skip ads")}
        }
        val exact=setOf("skip ads","skip ad")
        val marked=nodes.any{n->n.labels.any{key(it) in setOf("ad","advertisement","about this ad")||playerAd.matches(key(it))}}
        val choices=nodes.indices.mapNotNull { i->
            val n=nodes[i]
            val labels=n.labels.map(::key).filter{it.isNotEmpty()}
            if(!n.safe||labels.isEmpty()||labels.any{it !in exact&&!(marked&&it=="skip")})return@mapNotNull null
            val owner=if(n.clickable)i else n.parent?:return@mapNotNull null
            val action=nodes[owner]
            if(!action.clickable||!action.safe||action.labels.any{key(it).isNotEmpty()&&key(it) !in labels}||
                resource(action.id) in setOf("player_ui_container","video_title","video_thumbnail","video_card")||
                owner!=i&&children[owner]?.size!=1)return@mapNotNull null
            owner
        }
        return choices.distinct().singleOrNull()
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
    private fun headings():List<String> {
        val fields=nodes.indices.filter{resource(nodes[it].id)=="video_title"&&playerTitle(it)}
        // In the compressed Quest hierarchy the details title is a direct child.
        // A node may also carry a hint or pane description. Those aren't titles.
        val direct=fields.filter{i->nodes[i].parent?.let{resource(nodes[it].id)}=="engagement_panel_top_level_container"}
        return direct.ifEmpty{fields}.mapNotNull{nodes[it].labels.firstOrNull{label->label.isNotBlank()}}
            .map(::key).distinct()
    }
    fun playerHeading():String?=headings().singleOrNull()
    fun conflictsWith(heading:String?):Boolean {
        if(heading==null)return false
        val current=headings()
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
        val fields=headings()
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
        return "skip_label="+labelled+" skip_ready="+(skipAd(title,verifiedWindow)!=null)
    }
    fun titleState(title:String):String{
        val labels=nodes.filter{resource(it.id)=="video_title"&&!it.password}.flatMap{it.labels}.map(::key)
        return "primary="+headings().size+" matched="+(key(title) in headings())+" field="+labels.size+" exact="+(key(title) in labels)+" ad="+
            adVisible()
    }
    fun hasSelectedTitle(title: String): Boolean {
        val expected = key(title)
        if (expected.isEmpty() || adVisible()) return false
        val titles=headings()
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
        if (requested || target != "com.google.android.apps.youtube.vr.oculus" || adVisible()) null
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
            playerAd.matches(words)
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

    private fun key(value: String) = MediaRules.normalized(value)
    private fun resource(id: String) = id.substringAfterLast('/').replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase(java.util.Locale.ROOT)
}
