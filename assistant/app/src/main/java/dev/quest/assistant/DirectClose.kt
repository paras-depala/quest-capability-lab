package dev.quest.assistant

import java.util.concurrent.atomic.AtomicBoolean

/** Local fast path for a single literal close request. Uses exactly the same
 * approval, discovery, current-turn scope, protected-package and lifecycle
 * checks as AI-proposed actions. Never interprets compound instructions. */
internal object DirectClose {
    private val syntax=Regex("""^(?:please\s+)?(?:close|force[- ]stop)\s+(?:the\s+)?([\p{L}\p{N}][\p{L}\p{N} ._&'()-]{1,99}?)(?:\s+app)?[.!]?$""",RegexOption.IGNORE_CASE)
    private val complex=Regex("""\b(and|then|or|if|unless|when|after|before|without|except|while|because|all|every|everything)\b""",RegexOption.IGNORE_CASE)
    fun target(text:String):String? {
        val name=syntax.matchEntire(text.trim())?.groupValues?.get(1)?.trim() ?: return null
        if(complex.containsMatchIn(name)||name.lowercase(java.util.Locale.ROOT) in setOf("app","apps","window","windows","tab","tabs","it","that","this"))return null
        return InstalledAppSearch.fixedPackage(name) ?: name.takeIf(InstalledAppSearch::validQuery)
    }
    fun execute(query:String,cancelled:AtomicBoolean,executor:NativeExecutor,onStatus:(String)->Unit={}):AgentAnswer{
        val audit=mutableListOf<String>()
        fun done(message:String)=AgentAnswer(message+(if(audit.isEmpty())"" else "\n\nDevice execution record (generated locally):\n"+audit.joinToString("\n"){"• "+it}),audit.isNotEmpty())
        if(cancelled.get())return done("Stopped before any device action.")
        val fixed=InstalledAppSearch.fixedPackage(query)
        val discovery=DeviceAction("find_installed_apps",fixed?:query)
        onStatus("Finding installed app…")
        val found=executor.execute(discovery,cancelled)
        audit.add(found.audit(discovery))
        if(cancelled.get()||!found.successful)return done("App closing was not attempted: "+found.detail)
        val matches=found.data?.optJSONArray("matches")?:return done("No verified app was found. Nothing was closed.")
        val exact=(0 until matches.length()).mapNotNull{matches.optJSONObject(it)}.filter{
            val pkg=it.optString("package")
            when {
                !it.optBoolean("selectable") -> false
                fixed!=null -> pkg==fixed
                else -> pkg.equals(query,true)||
                    InstalledAppSearch.normalized(it.optString("name"))==InstalledAppSearch.normalized(query)
            }
        }
        if(exact.size!=1)return done("No unique exact installed-app match for "+query+". Nothing was closed. Use the exact app name.")
        val action=DeviceAction("force_stop_app",exact.single().optString("package"))
        if(!DeviceTools.valid(action)||cancelled.get())return done("The matched app is protected or the request was cancelled. Nothing was closed.")
        onStatus("Requesting verified local force-stop…")
        val actual=executor.execute(action,cancelled)
        audit.add(actual.audit(action))
        return done(actual.detail)
    }
}
