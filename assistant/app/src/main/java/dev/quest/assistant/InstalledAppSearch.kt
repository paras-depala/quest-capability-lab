package dev.quest.assistant

import java.util.Locale

/** Pure selection rules. No guessed package names or model-supplied activity names. */
internal data class AppTarget(val label:String,val packageName:String,val activityName:String,val category:String)
internal data class AppMatches(val entries:List<AppTarget>,val unique:AppTarget?,val truncated:Boolean)

internal object InstalledAppSearch {
    // Home launcher is the platform's explicit Home entry, followed by Android's
    // normal launcher and Quest-specific fallback categories.
    val categories=listOf("com.oculus.intent.category.VR_HOME_LAUNCHER","android.intent.category.LAUNCHER",
        "com.oculus.intent.category.2D","com.oculus.intent.category.VR","android.intent.category.LEANBACK_LAUNCHER")
    const val MAX_RESULTS=12
    private val packagePattern=Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    fun validPackage(value:String)=value.length<=200&&packagePattern.matches(value)
    fun normalized(value:String)=value.lowercase(Locale.ROOT).filter{it.isLetterOrDigit()}
    fun validQuery(value:String)=value.length in 2..100&&normalized(value).length>=2&&value.none{it.isISOControl()}
    fun safeLabel(value:String)=value.filterNot{it.isISOControl()||Character.getType(it)==Character.FORMAT.toInt()}.trim().take(100)
    // These exact names denote one package, including when it is absent.
    // Never use a similar label or a partial package match as a substitute.
    private val stremio = Regex("""stremio(?:[ -]*(?:2|two)[ -]*d)?""", RegexOption.IGNORE_CASE)
    fun fixedPackage(query: String): String? {
        if (!validQuery(query)) return null
        val name = query.trim()
        return MediaApp.STREMIO_2D_PACKAGE.takeIf { name.equals(it, true) || stremio.matches(name) }
    }

    fun select(all:List<AppTarget>,query:String):AppMatches {
        if(!validQuery(query))return AppMatches(emptyList(),null,false)
        val q=normalized(query)
        val fixed=fixedPackage(query)
        fun exact(a:AppTarget)=if(fixed!=null)a.packageName==fixed
            else a.packageName.equals(query.trim(),true)||normalized(a.label)==q
        fun match(a:AppTarget)=exact(a)||fixed==null&&(normalized(a.label).contains(q)||normalized(a.packageName).contains(q))
        val results=all.filter{validPackage(it.packageName)&&it.category in categories&&match(it)}
            .groupBy{it.packageName}.values.map{variants->
                variants.sortedWith(compareBy<AppTarget>{categories.indexOf(it.category)}
                    .thenByDescending{exact(it)}.thenBy{it.activityName}).first()
            }.sortedWith(compareByDescending<AppTarget>{exact(it)}.thenBy{it.label.lowercase(Locale.ROOT)}.thenBy{it.packageName})
        val exactMatches=results.filter(::exact)
        val unique=when{
            exactMatches.size==1->exactMatches.single()
            results.size==1->results.single()
            else->null
        }
        return AppMatches(results.take(MAX_RESULTS),unique,results.size>MAX_RESULTS)
    }
}

/** Current-turn discoveries only. Ambiguous name queries cannot authorize a launch. */
internal class AppActionScope {
    private val verified=mutableMapOf<String,AppTarget>()
    fun remember(matches:AppMatches){matches.unique?.let{verified[it.packageName]=it}}
    fun get(packageName:String):AppTarget?=verified[packageName]
}
