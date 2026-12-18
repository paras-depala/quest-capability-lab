package dev.quest.assistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Private, non-daemon Shizuku UserService. No exported Android component or command-string IPC. */
class PanelShellService(private val context: Context) : Binder() {
    companion object {
        internal const val DESCRIPTOR = "dev.quest.assistant.panel.v1"
        internal const val SNAPSHOT = IBinder.FIRST_CALL_TRANSACTION
        internal const val RESIZE = IBinder.FIRST_CALL_TRANSACTION + 1
        internal const val BRIGHTNESS = IBinder.FIRST_CALL_TRANSACTION + 2
        internal const val STOP_YOUTUBE = IBinder.FIRST_CALL_TRANSACTION + 3
        internal const val STOP_STREMIO = IBinder.FIRST_CALL_TRANSACTION + 4
        private const val DESTROY = 16777115
    }

    private val owner = "dev.quest.assistant"
    private val ownerUid = runCatching {
        context.packageManager.getApplicationInfo(owner, PackageManager.ApplicationInfoFlags.of(0L)).uid
    }.getOrDefault(-1)
    private var last: String? = null
    private var observedAt = 0L
    private var attempted = false

    @Synchronized
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) {
            reply?.writeString(DESCRIPTOR)
            return true
        }
        val caller = Binder.getCallingUid()
        if (code == DESTROY) {
            if (caller == 2000 || caller == ownerUid) kotlin.system.exitProcess(0)
            throw SecurityException("Unauthorized service shutdown")
        }
        if (code != SNAPSHOT && code != RESIZE && code != BRIGHTNESS && code != STOP_YOUTUBE && code != STOP_STREMIO)
            return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        if (Process.myUid() != 2000 || ownerUid !in 10000..99999 || caller != ownerUid)
            throw SecurityException("Only the primary user's Assistant and shell backend are permitted")
        if (reply == null || flags and IBinder.FLAG_ONEWAY != 0) return false
        val token = Binder.clearCallingIdentity()
        try {
            if (code == BRIGHTNESS) {
                val expected = data.readInt()
                val target = data.readInt()
                data.enforceNoDataAvail()
                val argument = QuestBrightness.argument(target)
                val first = !attempted
                attempted = true
                val ok = first && argument != null && expected in 1..255 && expected != target &&
                    AndroidBrightness.read(context) == QuestBrightness.State(expected, true) &&
                    runBounded(ProcessBuilder("/system/bin/cmd", "display", "set-brightness", argument), 1024)?.isBlank() == true
                reply.writeNoException()
                reply.writeBoolean(ok)
            } else if (code == SNAPSHOT) {
                data.enforceNoDataAvail()
                last = null
                val filtered = readWindows()
                if (filtered != null && !attempted) {
                    last = filtered
                    observedAt = SystemClock.elapsedRealtime()
                }
                reply.writeNoException()
                reply.writeString(filtered)
            } else if (code == STOP_YOUTUBE || code == STOP_STREMIO) {
                val target = if (code == STOP_YOUTUBE) CloseTarget.YOUTUBE else CloseTarget.STREMIO
                val task = PlayerTask(target, data.readInt(), data.readString().orEmpty(), data.readInt())
                data.enforceNoDataAvail()
                val ok = runCatching { stopPlayer(task) }.getOrDefault(false)
                reply.writeNoException()
                reply.writeBoolean(ok)
            } else {
                val id = data.readString().orEmpty()
                val width = data.readInt()
                val height = data.readInt()
                data.enforceNoDataAvail()
                val result = runCatching { resize(id, width, height) }.getOrDefault(false)
                reply.writeNoException()
                reply.writeBoolean(result)
            }
            return true
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun readWindows() = runBounded(ProcessBuilder("/system/bin/dumpsys", "volumetric_window"),
        WindowTransport.MAX_SNAPSHOT_BYTES)?.let(WindowTransport::snapshot)

    private fun stopPlayer(task: PlayerTask): Boolean {
        if (attempted) return false
        attempted = true
        val previous = last ?: return false
        last = null
        fun fresh() = SystemClock.elapsedRealtime() - observedAt in 0L..2_000L
        if (!fresh() || !PlayerStopTransport.matches(task, previous) ||
            !PlayerStopTransport.matches(task, readWindows()) ||
            !eligible(task.target.pkg, task.uid) || !fresh()) return false
        val command = listOf("/system/bin/am") + PlayerStopTransport.arguments(task.target)
        return runBounded(ProcessBuilder(command), 1024)?.isBlank() == true
    }

    private fun resize(id: String, width: Int, height: Int): Boolean {
        if (attempted || WindowTransport.resizeCommand(id, width, height) == null) return false
        attempted = true
        val snapshot = last ?: return false
        last = null
        val panel = PanelGeometry.read(snapshot).singleOrNull { it.id == id } ?: return false
        if (PanelGeometry.find(snapshot, panel.packageName, panel.uid) != panel || !eligible(panel.packageName, panel.uid)) return false
        // Only an aspect-preserving percentage that the local command supports.
        if ((-75..100).none { percent ->
            val ratio = 1.0 + percent / 100.0
            percent != 0 && (panel.width * ratio).roundToInt() == width &&
                (panel.height * ratio).roundToInt() == height &&
                panel.metresWide * ratio <= 6.0 && panel.metresHigh * ratio <= 6.0
        }) return false
        if (SystemClock.elapsedRealtime() - observedAt !in 0L..2_000L) return false
        return runBounded(ProcessBuilder("/system/bin/cmd", "volumetric_window", "set", "size",
            id, width.toString(), height.toString()), 8192) != null
    }

    private fun eligible(name: String, uid: Int): Boolean {
        if (!ShellAppPolicy.allowedName(name) && name != "com.google.android.apps.youtube.vr.oculus") return false
        val pm = context.packageManager
        val info = pm.getApplicationInfo(name, PackageManager.ApplicationInfoFlags.of(0L))
        if (info.packageName != name || !info.enabled || info.uid != uid || info.uid !in 10000..99999 ||
            info.uid == ownerUid || !ShellAppPolicy.allowedFlags(info.flags)) return false
        return (InstalledAppSearch.categories + Intent.CATEGORY_INFO).any { category ->
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(name)
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L)).any launcher@ { result ->
                val activity = result.activityInfo ?: return@launcher false
                val permission = activity.permission
                activity.packageName == name && activity.applicationInfo.uid == uid &&
                    activity.enabled && activity.exported &&
                    (permission.isNullOrBlank() || pm.checkPermission(permission, owner) == PackageManager.PERMISSION_GRANTED)
            }
        }
    }

    // The dump can exceed one pipe buffer. Drain it concurrently and bound both time and bytes.
    private fun runBounded(command: ProcessBuilder, limit: Int): String? {
        val process = try { command.start() } catch (_: Exception) { return null }
        val read = FutureTask { process.inputStream.use { it.readNBytes(limit + 1) } }
        try {
            Thread(read, "panel-output").start()
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            val data = read.get(500, TimeUnit.MILLISECONDS)
            if (data.size > limit || process.errorStream.read() != -1) return null
            return data.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        } finally {
            if (process.isAlive) process.destroyForcibly()
            read.cancel(true)
            process.errorStream.close()
            process.outputStream.close()
        }
    }
}
