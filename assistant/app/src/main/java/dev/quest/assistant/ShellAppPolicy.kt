package dev.quest.assistant

/** The elevated backend is deliberately not a shell exposed to the model. */
internal object ShellAppPolicy{
    private val forbiddenPrefixes=listOf("android","com.android","com.oculus","com.meta","com.google.android","com.facebook","dev.quest.assistant","moe.shizuku","rikka.shizuku")
    fun allowedName(name:String):Boolean {
        if(!InstalledAppSearch.validPackage(name))return false
        val lower=name.lowercase(java.util.Locale.ROOT)
        return forbiddenPrefixes.none{lower==it||lower.startsWith(it+".")}
    }
    fun allowedFlags(flags:Int):Boolean =
        flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP or android.content.pm.ApplicationInfo.FLAG_PERSISTENT)==0
}
