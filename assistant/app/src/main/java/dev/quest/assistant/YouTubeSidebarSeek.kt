package dev.quest.assistant

import dev.quest.assistant.YouTubeUi.Sidebar.Ready
import dev.quest.assistant.YouTubeUi.SidebarAction.DOWN

/** Follow a requested ordinal through a small number of verified scrolls.
 * A Quest scroll can reveal more rows without removing the first one. Never
 * assume it moved by a page, or count unknown, duplicated or reordered rows. */
internal class YouTubeSidebarSeek {
    private var prior:Ready?=null
    private var heading=""
    private var passed=0
    private var scrolls=0
    val started get()=prior!=null

    private fun valid(page:Ready):Boolean {
        val rows=page.rows
        return page.action==DOWN&&rows.isNotEmpty()&&rows.all{it.title!=null&&it.bounds!=null}&&
            rows.distinctBy{it.title}.size==rows.size&&
            rows.zipWithNext().all{(a,b)->requireNotNull(a.bounds).bottom<=requireNotNull(b.bounds).top}
    }

    /** Remaining one-based position, or null until the list has moved coherently. */
    private fun position(index:Int,page:Ready):Int? {
        val old=prior?:return index
        if(!valid(page)||heading.isNotEmpty()&&page.heading.isNotEmpty()&&heading!=page.heading)return null
        val rows=page.rows
        val offset=old.rows.indexOfFirst{it.title==rows.first().title}
        if(offset<0||rows.size<=old.rows.size-offset)return null
        val overlap=old.rows.drop(offset)
        val aligned=overlap.zip(rows)
        if(aligned.any{(a,b)->a.title!=b.title||a.byline!=b.byline||
                requireNotNull(a.bounds).top<requireNotNull(b.bounds).top}||
            aligned.none{(a,b)->requireNotNull(a.bounds).top>requireNotNull(b.bounds).top})return null
        if(rows.drop(overlap.size).any{n->old.rows.any{it.title==n.title}})return null
        return (index-passed-offset).takeIf{it>0}
    }

    fun next(index:Int,page:Ready):YouTubeSidebar? {
        val remaining=position(index,page)?:return null
        if(remaining in 1..page.rows.size){
            if(heading.isNotEmpty()&&page.rows[remaining-1].title==heading)return null
            return YouTubeSidebar.Play(remaining)
        }
        if(index !in 1..20||scrolls>=3||!valid(page))return null
        return YouTubeSidebar.Scroll(true)
    }

    // Commit progress only after Android accepts the exact rechecked scroll.
    fun scrolled(index:Int,page:Ready){
        passed=index-requireNotNull(position(index,page))
        if(heading.isEmpty())heading=page.heading
        prior=page
        scrolls++
    }
}
