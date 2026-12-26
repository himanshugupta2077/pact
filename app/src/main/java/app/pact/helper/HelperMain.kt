package app.pact.helper

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Pact's helper. Runs as the shell user, started by [Helper] over wireless debugging with
 * `app_process` and Pact's APK on the classpath. It listens on a localhost port (SELinux
 * keeps apps off shell's unix sockets), answers only requests carrying Pact's secret token,
 * and knows a few fixed commands; it is not a general shell.
 *
 * Android ends it at reboot and when USB debugging goes off (payment mode); Pact starts it
 * again. It exits by itself when Pact is reinstalled, so the new code takes over.
 */
object HelperMain {
    const val PORT = 47231
    private const val SHELL_PKG = "com.android.shell"
    private const val LISTENER = "android.net.IIntResultListener"

    @JvmStatic
    fun main(args: Array<String>) {
        val token = args.getOrNull(0)?.takeIf { it.length >= 32 } ?: exitProcess(2)
        val apk = args.getOrNull(1) ?: exitProcess(2)
        val server = try {
            ServerSocket(PORT, 8, InetAddress.getLoopbackAddress())
        } catch (e: Exception) {
            // Another helper already owns the name.
            exitProcess(0)
        }
        thread(isDaemon = true, name = "apk-watch") {
            while (true) {
                Thread.sleep(30_000)
                // A call being recorded keeps the old code alive until it ends.
                if (!File(apk).exists() && !CallRecorder.isRecording) exitProcess(0)
            }
        }
        while (true) {
            val client = runCatching { server.accept() }.getOrNull() ?: continue
            thread(isDaemon = true) { serve(client, token, apk) }
        }
    }

    private fun serve(client: Socket, token: String, apk: String) {
        client.use { socket ->
            socket.soTimeout = 20_000
            val line = socket.inputStream.bufferedReader().readLine()?.trim().orEmpty()
            if (!line.startsWith("$token ")) return
            val command = line.removePrefix("$token ")
            val reply = when (command) {
                "ping" -> "ok $apk"
                "tether on" -> runCatching { tether(true) }.getOrElse { "failed: ${it.cause ?: it}" }
                "tether off" -> runCatching { tether(false) }.getOrElse { "failed: ${it.cause ?: it}" }
                "rec stop" -> CallRecorder.stop()
                "rec discard" -> CallRecorder.discard()
                "rec status" -> CallRecorder.status()
                "rec mic" -> CallRecorder.micBlocks().ifEmpty { "ok" }
                "exit" -> {
                    // Payment mode or a reinstall: save the call before going.
                    if (CallRecorder.isRecording) CallRecorder.stop()
                    socket.outputStream.write("bye\n".toByteArray())
                    socket.outputStream.flush()
                    exitProcess(0)
                }
                else -> when {
                    command.startsWith("rec start ") -> recordTo(command.removePrefix("rec start "))
                    command.startsWith("rec caller ") -> runCatching { caller(command.removePrefix("rec caller ").toLong()) }.getOrElse { "failed: $it" }
                    else -> "unknown"
                }
            }
            socket.outputStream.write("$reply\n".toByteArray())
            socket.outputStream.flush()
        }
    }

    /** Only into Pact's own folder: this is not a way to write files anywhere as the shell user. */
    private fun recordTo(path: String): String {
        val file = File(path).canonicalFile
        if (!file.path.contains("/Android/data/app.pact/files/calls/")) return "refused: not Pact's folder"
        return runCatching { CallRecorder.start(file.path) }.getOrElse { "failed: ${it.cause ?: it}" }
    }

    /**
     * "caller <number>\t<saved name>" for the phone call that was being recorded from [start], else
     * "none". The call log is open to the shell user; Pact itself doesn't ask for that permission.
     */
    private fun caller(start: Long): String {
        // An incoming call is logged from its first ring, so up to 2 minutes before.
        val process = ProcessBuilder(
            "content", "query", "--uri", "content://call_log/calls", "--projection", "date:number:name",
            "--where", "date>${start - 120_000} AND date<${start + 5_000}", "--sort", "date DESC",
        ).redirectErrorStream(true).start()
        val row = process.inputStream.bufferedReader().readLines().firstOrNull { it.startsWith("Row:") }
        process.waitFor(5, TimeUnit.SECONDS)
        val match = Regex("""number=(.*?), name=(.*)$""").find(row ?: return "none") ?: return "none"
        fun clean(text: String) = text.trim().takeIf { it != "NULL" }.orEmpty().replace("\t", " ")
        return "caller ${clean(match.groupValues[1])}\t${clean(match.groupValues[2])}"
    }

    /** Wi-Fi tethering through the tethering service, as the shell user. "on result 0" = done. */
    private fun tether(on: Boolean): String {
        val service = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "tethering") as IBinder
        val connector = Class.forName("android.net.ITetheringConnector\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, service)!!

        val done = CountDownLatch(1)
        var result = -1
        // A bare Binder answering IIntResultListener.onResult(int), so no hidden classes are
        // needed at compile time.
        val answer = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != FIRST_CALL_TRANSACTION) return false
                data.enforceInterface(LISTENER)
                result = data.readInt()
                done.countDown()
                return true
            }
        }
        val listener = Class.forName("$LISTENER\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, answer)

        if (on) {
            val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val builder = builderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(0) // Wi-Fi
            builderClass.getMethod("setExemptFromEntitlementCheck", Boolean::class.javaPrimitiveType).invoke(builder, true)
            builderClass.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false)
            val request = builderClass.getMethod("build").invoke(builder)!!
            val parcel = request.javaClass.getMethod("getParcel").invoke(request)!!
            setField(parcel, "uid", android.os.Process.myUid())
            setField(parcel, "packageName", SHELL_PKG)
            method(connector, "startTethering").invoke(connector, parcel, SHELL_PKG, null, listener)
        } else {
            method(connector, "stopTethering").invoke(connector, 0, SHELL_PKG, null, listener)
        }
        val answered = done.await(15, TimeUnit.SECONDS)
        return (if (on) "on " else "off ") + if (answered) "result $result" else "no answer"
    }

    private fun method(o: Any, name: String) =
        o.javaClass.methods.firstOrNull { it.name == name } ?: error("no $name")

    private fun setField(o: Any, name: String, value: Any) {
        // Older or newer parcels may lack the field; the service fills it in then.
        runCatching { o.javaClass.getField(name).set(o, value) }
    }
}
