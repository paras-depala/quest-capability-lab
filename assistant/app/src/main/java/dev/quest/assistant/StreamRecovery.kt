package dev.quest.assistant

/** Memory only, scoped to one verified player. Never serialize provider or content identifiers. */
internal class StreamRecovery(
    val excluded:Set<String>,val previous:Int,val ceiling:Int?=null,
    val resume:StremioPlayer.Clock?=null
) {
    class Option(val id:String,val rank:StremioEpisodeRules.StreamRank,val bytes:Long?)
    fun select(options:List<Option>):Int? {
        val pool=options.indices.filter{
            val o=options[it]
            o.id !in excluded && (o.rank.resolution?:0) in 1..(ceiling?:previous) && o.rank.seeds!=0
        }
        // On automatic retry step down one tier, preferring 1080p over 1440p for UHD.
        val cap=ceiling?:when {
            previous>1080 -> 1080
            previous>720 -> 720
            previous>480 -> 480
            else -> previous
        }
        val smaller=pool.filter{requireNotNull(options[it].rank.resolution)<=cap}
        val candidates=smaller.ifEmpty{pool}
        return candidates.sortedWith(compareByDescending<Int>{options[it].rank.resolution}
            .thenByDescending{options[it].rank.seeds?:-1}
            .thenBy{options[it].bytes?:Long.MAX_VALUE}).firstOrNull()
    }
    companion object {
        private val amount=Regex("""\b(\d{1,5}(?:\.\d{1,3})?)\s*(GiB|GB|MiB|MB)\b""",RegexOption.IGNORE_CASE)
        fun bytes(text:String):Long? {
            val m=amount.find(text)?:return null
            val value=m.groupValues[1].toDoubleOrNull()?:return null
            return (value*(if(m.groupValues[2].startsWith("G",true))1_000_000_000L else 1_000_000L)).toLong().takeIf{it>0}
        }
    }
}
