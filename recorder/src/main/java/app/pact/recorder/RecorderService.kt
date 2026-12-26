package app.pact.recorder

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import app.pact.helper.CallRecorder
import app.pact.helper.Exits
import app.pact.helper.RecorderLink
import java.io.FileOutputStream

/** Answers Pact's requests: the same words its helper knows, with the file to write as an open one. */
class RecorderService : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != RecorderLink.ASK) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(RecorderLink.NAME)
            val command = data.readString().orEmpty()
            val file = if (data.readInt() == 1) ParcelFileDescriptor.CREATOR.createFromParcel(data) else null
            // The permission above has let only Pact in. From here Android must check this app's rights, not Pact's.
            val caller = clearCallingIdentity()
            val answer = try {
                answer(command, file)
            } catch (e: Throwable) {
                "failed: $e"
            } finally {
                restoreCallingIdentity(caller)
            }
            reply?.writeNoException()
            reply?.writeString(answer)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun answer(command: String, file: ParcelFileDescriptor?): String {
        if (command != "rec start") file?.close()
        return when {
            command == "ping" -> state()
            command == "rec start" -> when {
                file == null -> "failed: no file"
                state() != "ready" -> { file.close(); "failed: ${state()}" }
                else -> CallRecorder.start(applicationContext, ParcelFileDescriptor.AutoCloseOutputStream(file)) { it.words() }
            }
            command == "about" -> "pid ${Process.myPid()}, up ${(SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 60_000} min, " +
                Run.BORROWED.joinToString { it.substringAfterLast('.') + if (held(it)) " yes" else " NO" } +
                ", ${Exits.installed(this)}, ${Exits.last(this)}"
            command == "exit" -> {
                if (CallRecorder.isRecording) CallRecorder.stop()
                Process.killProcess(Process.myPid())
                "bye"
            }
            else -> CallRecorder.answer(command) ?: "unknown"
        }
    }

    /** Asked afresh each time: the permissions are borrowed, and Android could take them back. */
    private fun state(): String = when {
        Run.state != "ready" -> Run.state
        !Run.BORROWED.all(::held) -> "lost its permissions"
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "no mic permission"
        else -> "ready"
    }

    private fun held(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
