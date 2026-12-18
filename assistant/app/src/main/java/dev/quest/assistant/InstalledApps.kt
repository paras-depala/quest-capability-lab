package dev.quest.assistant

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

internal data class MediaLauncher(val target:AppTarget?,val detail:String="")

/** Only query public launcher entries the current Android user can actually see. */
internal class InstalledApps(private val context:Context){
    private val pm get()=context.packageManager
    private fun visibleTargets(packageName:String?=null):List<AppTarget>{
        val found=mutableListOf<AppTarget>()
        for(category in InstalledAppSearch.categories){
            val query=Intent(Intent.ACTION_MAIN).addCategory(category)
            if(packageName!=null)query.setPackage(packageName)
            for(row in pm.queryIntentActivities(query,PackageManager.ResolveInfoFlags.of(0L))){
                row.activityInfo?.let{eligibleLauncher(it,category)}?.let(found::add)
            }
        }
        return found
    }

    private fun eligibleLauncher(info:ActivityInfo,category:String):AppTarget?{
        if(!info.exported||!info.enabled||!info.applicationInfo.enabled||
            info.packageName==context.packageName||info.packageName=="com.oculus.vrshell"||
            !InstalledAppSearch.validPackage(info.packageName))return null
        val permission=info.permission
        if(!permission.isNullOrBlank()&&context.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)return null
        val label=InstalledAppSearch.safeLabel(info.applicationInfo.loadLabel(pm).toString()).ifBlank{info.packageName}
        return AppTarget(label,info.packageName,info.name,category)
    }

    private fun androidMediaLauncher(pkg:String):AppTarget?=runCatching{
        val intent=pm.getLaunchIntentForPackage(pkg)?:return null
        val component=intent.component?.takeIf{it.packageName==pkg}?:return null
        val category=intent.categories?.singleOrNull()?:return null
        if(intent.action!=Intent.ACTION_MAIN||category !in setOf(Intent.CATEGORY_INFO,Intent.CATEGORY_LAUNCHER))return null
        val info=pm.getActivityInfo(component,PackageManager.ComponentInfoFlags.of(0L))
        eligibleLauncher(info,category)
    }.getOrNull()

    fun mediaLauncher(app:MediaApp,stremio2DOnly:Boolean=app==MediaApp.STREMIO):MediaLauncher {
        // The app family and package priority are fixed, not supplied by a model.
        val eligiblePackages=if(app==MediaApp.STREMIO&&stremio2DOnly)listOf(MediaApp.STREMIO_2D_PACKAGE) else app.packages
        for(pkg in eligiblePackages){
            val targets=visibleTargets(pkg).filter{it.packageName==pkg}
            val match=InstalledAppSearch.select(targets,pkg).unique?:androidMediaLauncher(pkg)
            if(match!=null)return MediaLauncher(match)
        }
        if(app==MediaApp.STREMIO)
            return MediaLauncher(null,"Stremio 2D has no eligible native launcher on this headset.")
        val visibleKnown=app.packages.filter{pkg->
            runCatching{pm.getApplicationInfo(pkg,PackageManager.ApplicationInfoFlags.of(0L))}.isSuccess
        }
        if(visibleKnown.isNotEmpty())return MediaLauncher(null,"Android sees "+visibleKnown.joinToString()+
            " but exposes no eligible launcher activity.")
        val other=visibleTargets().asSequence().filter{app.recognizableLabel(it.label)}.map{it.packageName}.distinct().take(3).toList()
        if(other.isNotEmpty())return MediaLauncher(null,"Android exposes these "+app.title+"-named launchers outside the supported package list: "+
            other.joinToString()+".")
        return MediaLauncher(null,app.missingLauncherDetail)
    }
    fun openMedia(request:MediaLaunch):ActionResult {
        val launcher=mediaLauncher(request.app,request.stremio2DOnly)
        val target=launcher.target ?: return ActionResult("unavailable",launcher.detail)
        return launch(target)
    }

    /** Exact public launcher label or the package that was focused at request time. */
    fun panelOwner(name:String?,focused:String?):Pair<String,Int>?{
        val pkg=name?.let(InstalledAppSearch::fixedPackage)?:when(name){
            null->focused?:return null
            "youtube"->"com.google.android.apps.youtube.vr.oculus"
            else->visibleTargets().filter{it.label.equals(name,true)}
                .map{it.packageName}.distinct().singleOrNull()?:return null
        }
        if(!ShellAppPolicy.allowedName(pkg)&&pkg!="com.google.android.apps.youtube.vr.oculus")return null
        if(visibleTargets(pkg).none{it.packageName==pkg}&&androidMediaLauncher(pkg)==null)return null
        val info=pm.getApplicationInfo(pkg,PackageManager.ApplicationInfoFlags.of(0L))
        if(!info.enabled||info.uid !in 10000..99999||info.uid==context.applicationInfo.uid||
            !ShellAppPolicy.allowedFlags(info.flags))return null
        return pkg to info.uid
    }

    fun find(query:String,scope:AppActionScope):ActionResult{
        val fixed=InstalledAppSearch.fixedPackage(query)
        val matches=if(fixed!=null){
            // Share the Android launcher fallback and visibility checks used by
            // direct playback. A missing 2D entry terminates the tool request.
            val launcher=mediaLauncher(MediaApp.STREMIO)
            val target=launcher.target?.takeIf{it.packageName==fixed}
                ?:return ActionResult("unavailable",launcher.detail)
            AppMatches(listOf(target),target,false)
        }else InstalledAppSearch.select(visibleTargets(),query)
        scope.remember(matches)
        val list=JSONArray()
        for(app in matches.entries){
            list.put(JSONObject().put("name",app.label).put("package",app.packageName)
                .put("launcherCategory",app.category).put("selectable",app==matches.unique))
        }
        val data=JSONObject().put("matches",list).put("truncated",matches.truncated)
            .put("requiresClarification",matches.entries.isNotEmpty()&&matches.unique==null)
            .put("scope","OS-visible installed launcher entries; not currently running apps or browser tabs")
        val detail=when{
            matches.entries.isEmpty()->"No matching installed launchable app is visible to Quest Assistant. It may be a website, hidden by OS visibility, or not installed."
            matches.unique==null->"More than one matching package. Ask the user which one they mean, then search its exact name or package in a new request."
            else->"Found "+matches.unique.label+". Use the returned package identifier to request launch or app settings."
        }
        return ActionResult("observed",detail,data)
    }

    private fun stillInstalled(target:AppTarget):Boolean =
        visibleTargets(target.packageName).contains(target)||
            (MediaApp.entries.any{target.packageName in it.packages}&&androidMediaLauncher(target.packageName)==target)

    fun forceStopEligible(target:AppTarget):Boolean {
        if(!ShellAppPolicy.allowedName(target.packageName)||!stillInstalled(target))return false
        return runCatching{
            val info=pm.getApplicationInfo(target.packageName,PackageManager.ApplicationInfoFlags.of(0L))
            info.enabled&&info.uid>=10000&&info.uid/100000==0&&ShellAppPolicy.allowedFlags(info.flags)
        }.getOrDefault(false)
    }

    fun launch(target:AppTarget):ActionResult{
        if(!stillInstalled(target))return ActionResult("unavailable","The verified app or launcher entry changed. Search again before launching.")
        val intent=Intent(Intent.ACTION_MAIN).addCategory(target.category)
            .setComponent(ComponentName(target.packageName,target.activityName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try{
            context.startActivity(intent)
            ActionResult("executed","Android accepted the native app launch request for "+target.label+
                ". No browser or store fallback was used. Whether its window became visible is not independently verified.",
                JSONObject().put("package",target.packageName).put("launcherCategory",target.category))
        }catch(_:ActivityNotFoundException){
            ActionResult("failed","The operating system rejected the native launcher. No website or store was opened.")
        }catch(_:SecurityException){
            ActionResult("failed","Horizon OS did not permit launching that activity. No website or store was opened.")
        }
    }

    fun openSettings(target:AppTarget):ActionResult{
        if(!stillInstalled(target))return ActionResult("unavailable","The selected app changed. Search again.")
        // Meta's documented system deep-link, with only a fixed action and the
        // already discovered package. No arbitrary URI/extras from the model.
        val meta=pm.getLaunchIntentForPackage("com.oculus.vrshell")
        val intent=if(meta!=null)meta.putExtra("intent_data","systemux://settings")
            .putExtra("uri","/applications?package="+Uri.encode(target.packageName))
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",target.packageName,null))
        return try{
            context.startActivity(intent)
            ActionResult("executed","Requested the system app settings for "+target.label+
                ". This does not close the app or change any settings. Use the system controls yourself if offered.",
                JSONObject().put("package",target.packageName).put("closed",false))
        }catch(_:ActivityNotFoundException){
            ActionResult("failed","App settings are unavailable through the OS. Use Navigator or the window close control manually.")
        }catch(_:SecurityException){
            ActionResult("failed","Horizon OS did not allow this settings request. No app was closed.")
        }
    }
}
