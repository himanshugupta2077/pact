package app.pact.calls

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import app.pact.helper.Helper
import app.pact.helper.RecorderLink
import app.pact.util.ModuleLog
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pact's end of the recorder app, which records through payment mode. Pact's helper starts it once
 * after a restart; from then on it stands by. While it isn't ready the helper records instead.
 */
object RecorderApp {
    /** One binding. Its callbacks come on the main thread, so they never wait for anything. */
    private class Link : ServiceConnection {
        @Volatile var service: IBinder? = null
        val connected = CountDownLatch(1)

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            this.service = service
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }

        // An update of the recorder app ends the binding for good; the next question makes a new one.
        override fun onBindingDied(name: ComponentName) {
            service = null
            if (link === this) link = null
        }
    }

    @Volatile private var link: Link? = null

    /** Being started: binding now would only bring up a process that is about to be ended. */
    @Volatile private var starting = false
    private var lastNote = ""

    /** So a recorder that hangs can't hang Pact with it. */
    private val asking = Executors.newCachedThreadPool { Thread(it, "ask-recorder").apply { isDaemon = true } }

    private fun installed(context: Context) = runCatching { context.packageManager.getPackageInfo(RecorderLink.PKG, 0) }.isSuccess

    private fun service(context: Context): IBinder? {
        if (starting) return null
        val now = link ?: synchronized(this) {
            link ?: run {
                val fresh = Link()
                val intent = Intent().setClassName(RecorderLink.PKG, RecorderLink.SERVICE)
                if (!installed(context) || !runCatching { context.applicationContext.bindService(intent, fresh, Context.BIND_AUTO_CREATE) }.getOrDefault(false)) return null
                fresh.also { link = it }
            }
        }
        now.connected.await(3, TimeUnit.SECONDS)
        return now.service
    }

    private fun unbind(context: Context) {
        val old = link ?: return
        link = null
        runCatching { context.applicationContext.unbindService(old) }
    }

    /** Its process is there and answering, even if the last question wasn't. */
    fun isAlive(): Boolean = link?.service?.let { it.isBinderAlive && it.pingBinder() } == true

    /** One command, with the file to write for "rec start". Null when no answer came. Not on the main thread. */
    fun ask(context: Context, command: String, waitMs: Int = 10_000, file: ParcelFileDescriptor? = null): String? {
        val service = service(context) ?: return null
        val answer = asking.submit(Callable { transact(service, command, file) })
        return runCatching { answer.get(waitMs.toLong(), TimeUnit.MILLISECONDS) }.getOrNull()
    }

    private fun transact(service: IBinder, command: String, file: ParcelFileDescriptor?): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(RecorderLink.NAME)
            data.writeString(command)
            data.writeInt(if (file == null) 0 else 1)
            file?.writeToParcel(data, 0)
            if (!service.transact(RecorderLink.ASK, data, reply, 0)) return null
            reply.readException()
            reply.readString()
        } catch (_: Exception) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /**
     * Starts it if it isn't ready. Never during a call: starting it ends a recording it is making,
     * and the helper covers that call. Takes a few seconds.
     */
    fun ensureReady(context: Context, inCall: () -> Boolean): String {
        if (starting) return "starting"
        if (!installed(context)) return note(context, "recorder app not installed, the helper records")
        val state = ask(context, "ping", 3_000)
        if (state == "ready") return note(context, "recorder app ready")
        if (inCall()) return "a call is on"
        val why = state ?: "no answer"
        // Why the last one ended, before the new one takes its place.
        val before = ask(context, "about", 3_000)
        starting = true
        val reply = try {
            unbind(context)
            Helper.request(context, "recorder")
        } finally {
            starting = false
        }
        if (reply == null) return note(context, "recorder app: $why; the helper is off")
        if (reply != "started") return note(context, "recorder app did not start: $reply")
        repeat(20) {
            if (ask(context, "ping", 1_000) == "ready") {
                ModuleLog.log(context, CallWatch.MODULE, "recorder app started (was: $why; ${before ?: "nothing known"})")
                lastNote = "recorder app ready"
                return "ready"
            }
            Thread.sleep(250)
        }
        return note(context, "recorder app started but says: ${ask(context, "ping", 1_000) ?: "nothing"}")
    }

    /** The module was switched off. */
    fun stop(context: Context) {
        if (link == null) return
        ask(context, "exit")
        unbind(context)
    }

    private fun note(context: Context, text: String): String {
        if (text != lastNote) ModuleLog.log(context, CallWatch.MODULE, text)
        lastNote = text
        return text
    }
}
