package dev.quest.assistant

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Only query public launcher entries the current Android user can actually see. */
internal class InstalledApps(private val activity:Activity){
    private val pm get()=activity.packageManager
    private fun visibleTargets(packageName:String?=null):List<AppTarget>{
        val found=mutableListOf<AppTarget>()
        for(category in InstalledAppSearch.categories){
            val query=Intent(Intent.ACTION_MAIN).addCategory(category)
            if(packageName!=null)query.setPackage(packageName)
            for(row in pm.queryIntentActivities(query,PackageManager.ResolveInfoFlags.of(0L))){
                val info=row.activityInfo ?: continue
                if(!info.exported||!info.enabled||!info.applicationInfo.enabled||
                    info.packageName==activity.packageName||info.packageName=="com.oculus.vrshell"||
                    !InstalledAppSearch.validPackage(info.packageName))continue
                val permission=info.permission
                if(!permission.isNullOrBlank()&&activity.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)continue
                val label=InstalledAppSearch.safeLabel(info.applicationInfo.loadLabel(pm).toString()).ifBlank{info.packageName}
                found.add(AppTarget(label,info.packageName,info.name,category))
            }
        }
        return found
    }

    fun mediaTarget(app:MediaApp):AppTarget? {
        // The app family and package priority are fixed, not supplied by a model.
        for(pkg in app.packages){
            val match=InstalledAppSearch.select(visibleTargets(pkg),pkg).unique
            if(match!=null&&match.packageName==pkg)return match
        }
        return null
    }
    fun find(query:String,scope:AppActionScope):ActionResult{
        val matches=InstalledAppSearch.select(visibleTargets(),query)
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
        visibleTargets(target.packageName).any{it.packageName==target.packageName&&it.activityName==target.activityName&&it.category==target.category&&it.label==target.label}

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
            activity.startActivity(intent)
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
            activity.startActivity(intent)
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
