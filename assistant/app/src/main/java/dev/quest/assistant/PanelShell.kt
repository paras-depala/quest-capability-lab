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
internal class PanelShell private constructor(context: Context, private val cancelled: AtomicBoolean,
                                              private val stopService: Boolean) : Closeable {
    constructor(context: Context, cancelled: AtomicBoolean) : this(context, cancelled, false)
    companion object {
        /** Reuse the restricted, independently validating service. Neither the
         * caller nor the model can supply a package, user, or shell command. */
        fun stopStremio(context: Context, cancelled: AtomicBoolean, revalidate: () -> Boolean): Boolean {
            val target = CloseTarget.STREMIO
            return PanelShell(context, cancelled, true).use { link ->
                link.transact(QuestShellService.CHECK, {}, { it.readInt() }) == 0 && revalidate() &&
                    link.transact(QuestShellService.FORCE_STOP, { it.writeString(target.pkg) }, { it.readInt() }) == 0
            }
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private val args = if (stopService)
        Shizuku.UserServiceArgs(ComponentName(context, QuestShellService::class.java))
            .tag("quest-stop-" + UUID.randomUUID()).processNameSuffix("quest_stop").daemon(false).version(7)
    else Shizuku.UserServiceArgs(ComponentName(context, PanelShellService::class.java))
        .tag("quest-panel-" + UUID.randomUUID()).processNameSuffix("quest_panel").daemon(false).version(1)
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
            request.writeInterfaceToken(if (stopService) QuestShellService.DESCRIPTOR else PanelShellService.DESCRIPTOR)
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
