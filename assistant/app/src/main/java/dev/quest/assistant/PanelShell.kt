package dev.quest.assistant

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import rikka.shizuku.Shizuku
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One request, from initial observation through verification. Always use on a worker with use {}. */
internal class PanelShell(context: Context, private val cancelled: AtomicBoolean) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val args = Shizuku.UserServiceArgs(ComponentName(context, PanelShellService::class.java))
        .tag("quest-panel-" + UUID.randomUUID()).processNameSuffix("quest_panel").daemon(false).version(2)
    private val connected = CountDownLatch(1)
    private val closed = AtomicBoolean()
    private var started = false
    @Volatile private var binder: IBinder? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (!closed.get() && !cancelled.get()) binder = service
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            connected.countDown()
        }
    }

    private fun authorized() = !closed.get() && !cancelled.get() && runCatching {
        Shizuku.pingBinder() && Shizuku.getUid() == 2000 && Shizuku.getVersion() >= 13 &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun connect(): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper() || !authorized()) return false
        if (!started) {
            started = true
            if (!main.post {
                if (authorized()) {
                    try {
                        Shizuku.bindUserService(args, connection)
                    } catch (_: Exception) {
                        connected.countDown()
                    }
                } else connected.countDown()
            }) return false
            val deadline = SystemClock.elapsedRealtime() + 6_000L
            while (!connected.await(50, TimeUnit.MILLISECONDS)) {
                if (cancelled.get() || closed.get() || SystemClock.elapsedRealtime() >= deadline) return false
            }
        }
        return binder?.isBinderAlive == true && authorized()
    }

    fun readyForBrightness() = connect()

    fun setBrightness(expected: Int, target: Int): Boolean {
        if (!started || QuestBrightness.argument(target) == null) return false
        return transact(PanelShellService.BRIGHTNESS, {
            it.writeInt(expected)
            it.writeInt(target)
        }, { it.readBoolean() }) == true
    }

    fun snapshot(): String? = transact(PanelShellService.SNAPSHOT, {}, { it.readString() })

    // Reuse the service that observed this task. Never send a package or
    // command over Binder. The transaction selects a single fixed app.
    fun stopPlayer(task: PlayerTask): Boolean {
        if (!started || !PlayerStopTransport.valid(task)) return false
        val code = when (task.target) {
            CloseTarget.YOUTUBE -> PanelShellService.STOP_YOUTUBE
            CloseTarget.STREMIO -> PanelShellService.STOP_STREMIO
        }
        return transact(code, {
            it.writeInt(task.uid)
            it.writeString(task.id)
            it.writeInt(task.task)
        }, { it.readBoolean() }) == true
    }

    fun resize(id: String, width: Int, height: Int): Boolean {
        if (!started || WindowTransport.resizeCommand(id, width, height) == null) return false
        return transact(PanelShellService.RESIZE, {
            it.writeString(id)
            it.writeInt(width)
            it.writeInt(height)
        }, { it.readBoolean() }) == true
    }

    private fun <T> transact(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T? {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            if (!connect()) return null
            request.writeInterfaceToken(PanelShellService.DESCRIPTOR)
            write(request)
            if (closed.get() || cancelled.get() || binder?.transact(code, request, reply, 0) != true) return null
            reply.readException()
            return if (authorized()) read(reply) else null
        } catch (_: Exception) {
            return null
        } finally {
            request.recycle()
            reply.recycle()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        binder = null
        connected.countDown()
        // Serialize teardown with bind and callbacks, including a bind that timed out.
        if (started) main.post { runCatching { Shizuku.unbindUserService(args, connection, true) } }
    }
}

/** Both transports use the exact same task binding and fixed am arguments. */
internal object PlayerStopTransport {
    fun valid(task: PlayerTask) = task.uid in 10000..99999 && task.task > 0 && WindowTransport.validWindowId(task.id)

    fun matches(task: PlayerTask, snapshot: String?) =
        valid(task) && PlayerTask.find(snapshot, task.target, task.uid) == task

    fun arguments(target: CloseTarget): List<String> = when (target) {
        CloseTarget.YOUTUBE, CloseTarget.STREMIO -> listOf("stop-app", "--user", "0", target.pkg)
    }
}
