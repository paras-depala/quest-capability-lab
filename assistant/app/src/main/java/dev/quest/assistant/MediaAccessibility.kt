package dev.quest.assistant

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

internal enum class MediaAccessState(val label: String) {
    CONNECTED("Connected"),
    ENABLED("Enabled in Android, waiting for service connection"),
    OFF("Off in Android settings"),
    NOT_LISTED("Android did not list the media navigation service"),
    UNKNOWN("Service status unavailable");

    companion object {
        fun from(connected: Boolean, enabled: Boolean?, listed: Boolean?): MediaAccessState = when {
            connected -> CONNECTED
            enabled == true -> ENABLED
            enabled == false && listed == true -> OFF
            enabled == false && listed == false -> NOT_LISTED
            else -> UNKNOWN
        }
    }
}

internal object MediaAccessibility {
    enum class SettingsPage { APP_INFO, ACCESSIBILITY }

    fun state(context: Context): MediaAccessState {
        if (MediaNavigation.available()) return MediaAccessState.CONNECTED
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return MediaAccessState.UNKNOWN
        fun AccessibilityServiceInfo.isOwnService(): Boolean {
            val info = resolveInfo?.serviceInfo ?: return false
            return info.packageName == context.packageName && info.name == MediaNavigationService::class.java.name
        }
        val enabled = runCatching {
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)?.any { it.isOwnService() }
        }.getOrNull()
        val listed = runCatching { manager.installedAccessibilityServiceList?.any { it.isOwnService() } }.getOrNull()
        return MediaAccessState.from(false, enabled, listed)
    }

    /** Resolve public system destinations only, with App info scoped to this package. */
    fun open(activity: Activity, page: SettingsPage): Boolean {
        val intent = when (page) {
            SettingsPage.APP_INFO -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
            SettingsPage.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        }
        val flags = PackageManager.ResolveInfoFlags.of(
            (PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY).toLong()
        )
        return runCatching {
            val settings = Intent(intent).setPackage("com.android.settings")
            val found = activity.packageManager.resolveActivity(settings, flags)?.activityInfo
                ?: activity.packageManager.resolveActivity(intent, flags)?.activityInfo
            if (found?.exported != true) return false
            intent.component = ComponentName(found.packageName, found.name)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            activity.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}

/** A local Run request can cross the Settings visit within the same permission context. */
internal class MediaSetupWait(private val deadline: Long, private val epoch: Long, private val operation: Long) {
    enum class Decision { WAIT, RUN, INVALID }

    fun decision(now: Long, currentEpoch: Long, currentOperation: Long, connected: Boolean): Decision = when {
        now >= deadline || epoch != currentEpoch || operation != currentOperation -> Decision.INVALID
        connected -> Decision.RUN
        else -> Decision.WAIT
    }
}
