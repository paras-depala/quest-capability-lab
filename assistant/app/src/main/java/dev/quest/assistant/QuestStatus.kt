package dev.quest.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.StatFs
import dev.quest.assistant.QuestCommand.Info
import java.util.Locale

/** Fresh, local observations. No probe traffic, file scans, network IDs or audio device names. */
internal object QuestStatus {
    fun read(context: Context, target: Info): String = when (target) {
        Info.BATTERY -> battery(context, false)
        Info.CHARGING -> battery(context, true)
        Info.STORAGE -> storage(context)
        Info.INTERNET -> network(context, false)
        Info.WIFI -> network(context, true)
        Info.AUDIO -> audio(context)
        Info.SUMMARY -> listOf(battery(context, false), storage(context), network(context, false))
            .joinToString(" ")
    }

    private fun battery(context: Context, chargingOnly: Boolean): String {
        val manager = context.getSystemService(BatteryManager::class.java)
        val state = runCatching { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS) }.getOrNull()
        val charging = when (state) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING,
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not charging"
            BatteryManager.BATTERY_STATUS_FULL -> "fully charged"
            else -> null
        }
        if (chargingOnly) return charging?.let { "The headset is $it." } ?: "Charging status unavailable."
        val level = runCatching { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull()
        if (level == null || level !in 0..100) return "Battery level unavailable."
        return if (state == BatteryManager.BATTERY_STATUS_CHARGING) "Battery $level percent, charging."
            else "Battery $level percent."
    }

    private fun storage(context: Context): String {
        val bytes = runCatching { StatFs(context.dataDir.absolutePath).availableBytes }.getOrNull()
        if (bytes == null || bytes < 0) return "Storage information unavailable."
        if (bytes < 1_000_000_000L) return "${bytes / 1_000_000L} MB free."
        val gb = String.format(Locale.UK, "%.1f", bytes / 1_000_000_000.0)
        return "$gb GB free."
    }

    private fun network(context: Context, wifiOnly: Boolean): String {
        val wifi = if (wifiOnly) runCatching {
            context.applicationContext.getSystemService(WifiManager::class.java)?.wifiState
        }.getOrNull() else null
        if (wifi == WifiManager.WIFI_STATE_DISABLED) return "Wi-Fi is off."
        if (wifi == WifiManager.WIFI_STATE_ENABLING) return "Wi-Fi is turning on."
        if (wifi == WifiManager.WIFI_STATE_DISABLING) return "Wi-Fi is turning off."
        val unknown = when {
            wifi == WifiManager.WIFI_STATE_ENABLED -> "Wi-Fi is on. Connection status unavailable."
            wifiOnly -> "Wi-Fi status unavailable."
            else -> "Internet status unavailable."
        }
        val caps = try {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return unknown
            val network = manager.activeNetwork ?: return when {
                wifi == WifiManager.WIFI_STATE_ENABLED -> "Wi-Fi is on. No active network."
                wifiOnly -> unknown
                else -> "No active network."
            }
            manager.getNetworkCapabilities(network) ?: return unknown
        } catch (_: RuntimeException) {
            return unknown
        }
        val onWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        if (wifiOnly && !onWifi) return if (wifi == WifiManager.WIFI_STATE_ENABLED)
            "Wi-Fi is on. The active network uses another connection." else unknown
        val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return when {
            online && onWifi -> "Online over Wi-Fi."
            online -> "Internet access confirmed."
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> "Network sign-in required."
            onWifi -> "Connected to Wi-Fi. Internet access unconfirmed."
            else -> "Connected to a network. Internet access unconfirmed."
        }
    }

    private fun audio(context: Context): String {
        // This is Android's selected route for media, not evidence that a given player is running.
        val devices = runCatching {
            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            context.getSystemService(AudioManager::class.java)?.getAudioDevicesForAttributes(media)
        }.getOrNull()
        if (devices.isNullOrEmpty()) return "Media output unavailable."
        val routes = devices.map { device ->
            when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "headset speakers"
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> "Bluetooth audio"
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB audio"
                AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI"
                AudioDeviceInfo.TYPE_HEARING_AID -> "hearing aids"
                else -> "an unidentified output"
            }
        }.distinct()
        return "Media is set to " + routes.joinToString(" and ") + "."
    }
}
