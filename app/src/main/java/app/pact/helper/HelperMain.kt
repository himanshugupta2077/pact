package app.pact.helper

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.io.File
import java.io.FileOutputStream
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
                "recorder" -> runCatching { startRecorderApp() }.getOrElse { "failed: ${it.cause ?: it}" }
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
                    else -> CallRecorder.answer(command) ?: "unknown"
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
        file.parentFile?.let { CallRecorder.finishLeftovers(it) }
        val audio = File(file.path + ".aac")
        return runCatching {
            CallRecorder.start(shellContext, FileOutputStream(audio)) { ended ->
                val words = ended.words()
                if (!ended.keep) {
                    audio.delete()
                    words
                } else {
                    val target = File("${file.path}-${CallRecorder.fileLabel(ended.app.orEmpty())}.m4a")
                    val kept = if (CallRecorder.wrap(audio, target)) target else audio
                    // The file's own name in place of the app's.
                    if (words.startsWith("failed")) "$words; kept ${kept.name}" else words.substringBeforeLast("saved ") + "saved ${kept.path}"
                }
            }
        }.getOrElse { "failed: ${it.cause ?: it}" }.also { if (it != "recording" && it != "already recording") audio.delete() }
    }

    /**
     * Starts the recorder app the one way that lets it hear calls (see its Run class). The `am`
     * process only has to live until the app has its permissions, so it is ended after a while.
     */
    private fun startRecorderApp(): String {
        run("pm", "grant", RecorderLink.PKG, "android.permission.RECORD_AUDIO").let { if (it.isNotBlank()) return "failed: ${it.take(200)}" }
        val am = ProcessBuilder(
            "app_process", "/system/bin", "com.android.commands.am.Am",
            "instrument", "--no-hidden-api-checks", "-w", "${RecorderLink.PKG}/${RecorderLink.RUN}",
        ).apply { environment()["CLASSPATH"] = "/system/framework/am.jar" }.redirectErrorStream(true).start()
        // It says something only when it fails or ends.
        if (am.waitFor(2, TimeUnit.SECONDS)) return "failed: " + am.inputStream.bufferedReader().readText().trim().replace('\n', ' ').take(300)
        thread(isDaemon = true) {
            Thread.sleep(15_000)
            am.destroyForcibly()
        }
        return "started"
    }

    private fun run(vararg command: String): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        process.waitFor(5, TimeUnit.SECONDS)
        return text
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

    /** app_process has no app context: a system one that says it is the shell package. */
    private val shellContext: Context by lazy {
        if (android.os.Looper.getMainLooper() == null) {
            @Suppress("DEPRECATION")
            android.os.Looper.prepareMainLooper()
        }
        val threadClass = Class.forName("android.app.ActivityThread")
        val activityThread = threadClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        threadClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, activityThread)
        threadClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(activityThread, true)
        val system = threadClass.getDeclaredMethod("getSystemContext").invoke(activityThread) as Context
        object : ContextWrapper(system) {
            override fun getPackageName() = SHELL_PKG
            override fun getOpPackageName() = SHELL_PKG
            override fun getApplicationContext(): Context = this
            override fun getAttributionSource(): AttributionSource =
                AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PKG).build()
        }
    }
}
