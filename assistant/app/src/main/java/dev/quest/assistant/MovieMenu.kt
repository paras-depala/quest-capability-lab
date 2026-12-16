package dev.quest.assistant

/** A bounded choice among already matched films, with no executable provider text. */
internal class MovieMenu(val title:String,val choices:List<Version>) {
    data class Version(val id:String,val year:Int,val director:String?,val actor:String?) {
        fun label()=listOfNotNull(director?.let{"directed by $it"},actor?.let{"with $it"},year.toString()).joinToString(", ")
    }
    val question="Which version of $title? "+choices.mapIndexed{i,v->"Option "+(i+1)+", "+v.label()+"."}
        .joinToString(" ")+" You can choose by number or name."

    fun choose(text:String):MediaRequest? {
        val words=MediaRules.normalized(text).removeSuffix(" please").removePrefix("please ")
            .removePrefix("play ").removePrefix("choose ").removePrefix("the ")
        val index=when(words.removePrefix("option ").removePrefix("number ").removeSuffix(" one")){
            "1","one","first","1st"->0
            "2","two","second","2nd"->1
            "3","three","third","3rd"->2
            else->null
        }
        val name=words.removePrefix("one ").removePrefix("with ").removePrefix("by ").removePrefix("directed by ")
            .removeSuffix(" version")
        val choice=if(index!=null)choices.getOrNull(index) else choices.singleOrNull { v->
            words==v.year.toString()||listOfNotNull(v.director,v.actor).any{
                val key=MediaRules.normalized(it)
                name==key||name.length>=4&&name==key.substringAfterLast(' ')
            }
        }
        choice?:return null
        return MediaRequest(MediaApp.STREMIO,title,true,false,EpisodeSelection.Movie(choice.year,choice.id),stremio2DOnly=true)
    }
}
