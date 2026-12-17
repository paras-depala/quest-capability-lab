package dev.quest.assistant

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import dev.quest.assistant.QuestCommand.Open

/** Only fixed destinations. The Horizon relay can accept an intent without showing its page. */
internal object QuestShortcuts {
    private const val SHELL = "com.oculus.vrshell"
    private const val ANDROID = "com.android.settings"
    private const val SETTINGS = "systemux://settings"
    private const val FILES = "systemux://file-manager"

    fun open(context: Context, target: Open): String {
        if (target == Open.ASSISTANT && context is PanelActivity && context.hasWindowFocus())
            return "Rosie is already in front."
        val fallback = when (target) {
            Open.ASSISTANT -> "Open Quest Assistant from the Library."
            Open.FILES, Open.DOWNLOADS, Open.MEDIA -> "Open Files from the Library."
            else -> "Open Settings in Navigator."
        }
        return try {
            val (intent, reply) = destination(context, target) ?: return fallback
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            reply
        } catch (_: RuntimeException) {
            fallback
        }
    }

    private fun destination(context: Context, target: Open): Pair<Intent, String>? {
        fun settings() = meta(context, SETTINGS)
            ?: androidSettings(context, Settings.ACTION_SETTINGS)
        fun page(action: String, label: String): Pair<Intent, String>? {
            val intent = if (QuestControl.needsAndroidSettings(target)) {
                // NEW_TASK alone can restore a different page over the requested root.
                // Reuse the requested screen without clearing intervening Settings history.
                trusted(context, Intent(action).setPackage(ANDROID), ANDROID)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP)
            } else androidSettings(context, action)
            if (intent != null) return intent to "Requested $label settings."
            return settings()?.let { it to "Requested Quest settings. Look for $label." }
        }
        return when (target) {
            Open.SETTINGS -> settings()?.let { it to "Requested Quest settings." }
            Open.WIFI -> page(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi")
            Open.BLUETOOTH -> page(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")
            Open.DISPLAY -> page(Settings.ACTION_DISPLAY_SETTINGS, "display")
            Open.SOUND -> page(Settings.ACTION_SOUND_SETTINGS, "sound")
            Open.STORAGE -> page(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "storage")
            Open.ACCESSIBILITY -> page(Settings.ACTION_ACCESSIBILITY_SETTINGS, "accessibility")
            Open.BATTERY -> page(Settings.ACTION_BATTERY_SAVER_SETTINGS, "battery saver")
            Open.APPS -> page(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, "app")
            Open.NOTIFICATIONS -> page("android.settings.NOTIFICATION_SETTINGS", "notification")
            Open.HANDS -> meta(context, SETTINGS, "/hands")?.let { it to "Requested hand tracking settings." }
            Open.FILES -> meta(context, FILES)?.let { it to "Requested Files." }
            Open.DOWNLOADS -> meta(context, FILES, "/downloads/")?.let { it to "Requested Downloads." }
            Open.MEDIA -> meta(context, FILES, "/media/")?.let { it to "Requested media files." }
            Open.ASSISTANT -> Intent(context, PanelActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP) to "Requested Rosie’s panel."
        }
    }

    // Meta's system deep links use the shell launcher and a fixed optional subpage.
    private fun meta(context: Context, route: String, page: String? = null): Intent? {
        val launcher = context.packageManager.getLaunchIntentForPackage(SHELL)
        val intent = if (launcher != null) {
            trusted(context, launcher, SHELL)?.putExtra("intent_data", route)
        } else {
            // Meta's documented VIEW form on firmware without a standard launcher entry.
            trusted(context, Intent(Intent.ACTION_VIEW, Uri.parse(route))
                .setComponent(ComponentName(SHELL, "$SHELL.MainActivity")), SHELL)
        } ?: return null
        if (page != null) intent.putExtra("uri", page)
        return intent
    }

    private fun androidSettings(context: Context, action: String): Intent? {
        for (pkg in listOf(SHELL, ANDROID)) {
            trusted(context, Intent(action).setPackage(pkg), pkg)?.let { return it }
        }
        return null
    }

    private fun trusted(context: Context, intent: Intent, pkg: String): Intent? {
        val flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
        val activity = context.packageManager.resolveActivity(intent, flags)?.activityInfo ?: return null
        val app = activity.applicationInfo
        if (activity.packageName != pkg || app.packageName != pkg || !activity.exported ||
            !activity.enabled || !app.enabled || app.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return null
        val permission = activity.permission
        if (!permission.isNullOrBlank() && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
            return null
        return intent.setComponent(ComponentName(pkg, activity.name))
    }
}
