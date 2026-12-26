package app.pact.helper

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Records a call. It runs in the recorder app, or in Pact's helper as the shell user when that app
 * isn't there: an ordinary app can't hear the other side. You on the left channel, the other side
 * on the right, so a transcript can tell them apart.
 *
 * An app call's far side is copied by a loop-back audio policy, before it reaches the earpiece,
 * speaker or Bluetooth, so the output doesn't matter. The mic follows the call's own route.
 * Audio goes to an .aac file that is playable up to its last frame if the recorder dies. Whoever
 * started it puts that in an .m4a when the call ends.
 */
object CallRecorder {
    /** Android refuses privileged capture of call audio above this. */
    private const val RATE = 16_000
    private const val BIT_RATE = 64_000
    private const val CHUNK = 1_024
    private const val PLAYER_STARTED = 2

    /** How far behind the clock the file is written, so both sides have arrived. */
    private const val DELAY_FRAMES = RATE * 3 / 10

    /** The call counts as over once the phone has been out of call mode this long. */
    private const val ENDED_MS = 3_000L

    /** How often the levels go in the trace. */
    private const val LEVELS_MS = 10_000L

    /** How a recording ended. */
    class Ended(val app: String?, val farHeard: Boolean, val frames: Long, val discarded: Boolean, val error: Throwable?) {
        /** Worth keeping. Dictation and voice typing also switch to call mode, but nothing plays as a call. */
        val keep: Boolean get() = !discarded && frames > 0 && (app != null || error != null)

        /** "saved WhatsApp", with "far side silent, " in front when only you were heard; else why not. */
        fun words(): String = when {
            discarded -> "discarded"
            error != null -> "failed: $error"
            app == null -> "not a call"
            frames == 0L -> "nothing recorded"
            else -> (if (farHeard) "saved " else "far side silent, saved ") + fileLabel(app)
        }
    }

    /** An app's name as the end of a file name. */
    fun fileLabel(app: String): String = app.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "Call" }

    private class Session(val out: FileOutputStream, val phone: Boolean) {
        @Volatile var stopping = false
        @Volatile var discard = false

        /** The call app's name; stays null until something plays as a call. */
        @Volatile var app: String? = if (phone) "Phone" else null
        @Volatile var farHeard = false
        @Volatile var frames = 0L
        @Volatile var micPeak = 0
        @Volatile var farPeak = 0
        val blocks = MicBlocks()
        private val began = SystemClock.elapsedRealtime()
        val trace = CallTrace { (SystemClock.elapsedRealtime() - began) / 1_000.0 }
        @Volatile var result: String? = null
        lateinit var worker: Thread
    }

    @Volatile private var current: Session? = null
    private var last: String = "idle"
    private var lastBlocks = MicBlocks()
    @Volatile private var trace: CallTrace? = null

    val isRecording: Boolean get() = current != null

    /** Starts recording the call that is on now into [out]; [done] turns how it ended into the result. */
    @Synchronized
    fun start(context: Context, out: FileOutputStream, done: (Ended) -> String): String {
        fun refuse(why: String): String {
            runCatching { out.close() }
            return why
        }
        if (current != null) return refuse("already recording")
        val audio = context.getSystemService(AudioManager::class.java)
        val phone = when (audio.mode) {
            AudioManager.MODE_IN_CALL -> true
            AudioManager.MODE_IN_COMMUNICATION -> false
            else -> return refuse("no call is on")
        }
        val session = Session(out, phone)
        var policy: FarSide? = null
        var mic: AudioRecord? = null
        val far = try {
            policy = if (phone) null else FarSide(context)
            mic = mic(context, MediaRecorder.AudioSource.MIC)
            policy?.record ?: mic(context, MediaRecorder.AudioSource.VOICE_DOWNLINK)
        } catch (e: Throwable) {
            runCatching { mic?.release() }
            policy?.close()
            return refuse("failed: ${e.cause ?: e}")
        }
        val yours = mic
        session.worker = thread(start = false, name = "call-recorder") {
            val error = runCatching { record(session, context, audio, yours, far) }.exceptionOrNull()
            if (error != null) session.trace.add("ERROR ${error.stackTraceToString().take(1_500)}")
            for (side in listOf(yours, far)) {
                runCatching { side.stop() }
                runCatching { side.release() }
            }
            policy?.close()
            val ended = Ended(session.app, session.farHeard, session.frames, session.discard, error)
            session.trace.add("ended: ${ended.words()}, ${session.frames / RATE} s written")
            session.result = runCatching { done(ended) }.getOrElse { "failed: $it" }
            lastBlocks = session.blocks
            last = session.result!!
            current = null
        }
        trace = session.trace
        current = session
        session.worker.start()
        return "recording"
    }

    /** The requests both homes of the recorder share. Null when it isn't one of them. */
    fun answer(command: String): String? = when {
        command == "rec stop" -> stop()
        command == "rec discard" -> discard()
        command == "rec status" -> status()
        command == "rec mic" -> micBlocks().ifEmpty { "ok" }
        // Tabs, because an answer is one line.
        command.startsWith("rec trace ") ->
            "trace " + trace?.since(command.removePrefix("rec trace ").toIntOrNull() ?: 0).orEmpty().take(200).joinToString("\t")
        else -> null
    }

    /** Ends the recording and returns the finished file. Also run before the helper exits. */
    fun stop(): String {
        val session = current ?: return last
        session.stopping = true
        session.worker.join(30_000)
        return session.result ?: "still saving"
    }

    /** Ends the recording and deletes it. */
    fun discard(): String {
        val session = current ?: return "not recording"
        session.discard = true
        return stop()
    }

    /**
     * When your side was missing, as "18-189 blocked, 265-322 silent": "blocked" is Android giving
     * this recorder silence, "silent" is a mic that sent nothing at all (muted earbuds, or a route
     * that never opened). Seconds from the start; empty when the mic was fine.
     */
    fun micBlocks(): String = (current?.blocks ?: lastBlocks).summary()

    /** "recording <seconds> <your peak> <their peak> <app>", peaks since the last ask; else how the last one ended. */
    fun status(): String {
        val s = current ?: return last
        val reply = "recording ${s.frames / RATE} ${s.micPeak} ${s.farPeak} ${s.app.orEmpty()}"
        s.micPeak = 0
        s.farPeak = 0
        return reply
    }

    private fun record(session: Session, context: Context, audio: AudioManager, mic: AudioRecord, far: AudioRecord) {
        val you = Side(mic)
        val them = Side(far)
        val trace = session.trace
        val youLevel = Level()
        val themLevel = Level()
        AacFile(session.out).use { out ->
            mic.startRecording()
            far.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the mic did not start" }
            val began = SystemClock.elapsedRealtime()
            var callSeen = began
            var asked = 0L
            var levelsAt = began + LEVELS_MS
            var micAsked = 0L
            var micPeak = 0
            var micFrames = 0L
            val stereo = ShortArray(CHUNK * 2)
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) callSeen = now
                if (session.app == null && now - asked > 1_000) {
                    asked = now
                    session.app = callApp(context, audio)
                    session.app?.let { trace.add("call app: ${fileLabel(it)}") }
                }
                if (now - micAsked > 1_000) {
                    micAsked = now
                    val blocked = runCatching { mic.activeRecordingConfiguration?.isClientSilenced }.getOrNull() == true
                    // Even a quiet room is never exactly zero, except through a call app's noise filter.
                    val silent = session.frames - micFrames >= RATE / 2 && micPeak <= 2
                    session.blocks.add(session.frames / RATE, if (blocked) "blocked" else if (silent) "silent" else null)
                    trace.change("your mic", if (blocked) "blocked by Android" else if (silent) "sends nothing" else "ok")
                    look(trace, audio, mic, far)
                    micFrames = session.frames
                    micPeak = 0
                }
                val ending = session.stopping || now - callSeen > ENDED_MS
                val clock = (now - began) * RATE / 1_000
                you.pull(clock)
                them.pull(clock)
                val ready = clock - if (ending) 0 else DELAY_FRAMES
                while (session.frames + CHUNK <= ready) {
                    val yours = you.take(session.frames, stereo, 0)
                    session.micPeak = maxOf(session.micPeak, yours)
                    micPeak = maxOf(micPeak, yours)
                    val theirs = them.take(session.frames, stereo, 1)
                    session.farPeak = maxOf(session.farPeak, theirs)
                    if (theirs > 0) session.farHeard = true
                    youLevel.add(stereo, 0)
                    themLevel.add(stereo, 1)
                    out.write(stereo)
                    session.frames += CHUNK
                }
                if (ending || now >= levelsAt) {
                    levelsAt = now + LEVELS_MS
                    trace.add("you ${youLevel.take()}${you.takeGaps()} | them ${themLevel.take()}${them.takeGaps()}")
                }
                if (ending) {
                    trace.add(if (session.stopping) "told to stop" else "the call ended ${(now - callSeen) / 1_000} s ago")
                    session.blocks.add(session.frames / RATE, null)
                    return
                }
                Thread.sleep(20)
            }
        }
    }

    /** Whatever explains a missing side later: routes, mute, and who else has the mic. */
    private fun look(trace: CallTrace, audio: AudioManager, mic: AudioRecord, far: AudioRecord) = runCatching {
        trace.change("mode", when (audio.mode) {
            AudioManager.MODE_IN_CALL -> "phone call"
            AudioManager.MODE_IN_COMMUNICATION -> "app call"
            else -> "none (${audio.mode})"
        })
        // Types only: an earbud's name can be a person's.
        trace.change("call goes to", audio.communicationDevice?.type?.let(::device) ?: "none")
        trace.change("mic comes from", mic.routedDevice?.type?.let(::device) ?: "none")
        trace.change("mic muted by the phone", audio.isMicrophoneMute.toString())
        // The call app's own mic closing is how most of them mute.
        trace.change("mics open", audio.activeRecordingConfigurations
            .map { source(it.clientAudioSource) + if (it.isClientSilenced) " (blocked)" else "" }.sorted().joinToString())
        trace.change("recorders", "mic ${mic.recordingState == AudioRecord.RECORDSTATE_RECORDING}, far ${far.recordingState == AudioRecord.RECORDSTATE_RECORDING}")
    }.onFailure { trace.change("could not look", it.toString()) }

    private fun device(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone mic"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
        AudioDeviceInfo.TYPE_TELEPHONY -> "phone line"
        else -> "device type $type"
    }

    private fun source(id: Int): String = when (id) {
        MediaRecorder.AudioSource.MIC -> "plain"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "call app"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "voice typing"
        MediaRecorder.AudioSource.VOICE_DOWNLINK -> "phone line"
        else -> "source $id"
    }

    /**
     * One side, placed on the recording's clock. A capture that stalls (nothing playing, a route
     * change) leaves silence, and one whose clock runs off is put back once it is [SLACK] out.
     */
    private class Side(private val source: AudioRecord) {
        private val ring = ShortArray(RATE * 4)
        private val buffer = ShortArray(RATE / 5)
        private var written = 0L
        private var gaps = 0
        private var gapFrames = 0L
        private var refused = 0

        /** ", 2 gaps 340 ms" since the last ask, and a read that failed. */
        fun takeGaps(): String {
            val text = (if (gaps > 0) ", $gaps gaps ${gapFrames * 1_000 / RATE} ms" else "") + if (refused != 0) ", read error $refused" else ""
            gaps = 0
            gapFrames = 0
            refused = 0
            return text
        }

        fun pull(clock: Long) {
            while (true) {
                val n = source.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) refused = n
                if (n <= 0) return
                // These frames were heard just before now.
                val expected = clock - n
                if (expected - written > SLACK) {
                    gaps++
                    gapFrames += expected - written
                    val from = maxOf(written, expected - ring.size)
                    for (i in from until expected) ring[(i % ring.size).toInt()] = 0
                    written = expected
                }
                val skip = if (written - expected > SLACK) minOf(n.toLong(), written - expected).toInt() else 0
                for (i in skip until n) ring[(written++ % ring.size).toInt()] = buffer[i]
            }
        }

        /** Copies a chunk into every second sample of [out]; frames that never came are silence. */
        fun take(from: Long, out: ShortArray, channel: Int): Int {
            var peak = 0
            for (i in 0 until CHUNK) {
                val at = from + i
                val sample = if (at < written && at >= written - ring.size) ring[(at % ring.size).toInt()] else 0
                out[i * 2 + channel] = sample
                peak = maxOf(peak, kotlin.math.abs(sample.toInt()))
            }
            // A late side starts after what has already been written out as silence.
            if (written < from + CHUNK) written = from + CHUNK
            return peak
        }

        private companion object {
            const val SLACK = RATE / 5
        }
    }

    /** AAC with an ADTS header on every frame, so a cut-off file still plays. */
    private class AacFile(private val out: FileOutputStream) : AutoCloseable {
        private val info = MediaCodec.BufferInfo()
        private var frames = 0L
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 4)
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }

        fun write(stereo: ShortArray) {
            val bytes = ByteBuffer.allocate(stereo.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bytes.asShortBuffer().put(stereo)
            queue(bytes.array(), 0)
            frames += stereo.size / 2
            drain(0)
        }

        private fun queue(data: ByteArray, flags: Int) {
            while (true) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    codec.getInputBuffer(index)!!.apply { clear(); put(data) }
                    codec.queueInputBuffer(index, 0, data.size, frames * 1_000_000 / RATE, flags)
                    return
                }
                drain(0)
            }
        }

        private fun drain(waitUs: Long): Boolean {
            while (true) {
                val index = codec.dequeueOutputBuffer(info, waitUs)
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return false
                if (index < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val data = ByteArray(info.size)
                    codec.getOutputBuffer(index)!!.apply { position(info.offset); get(data) }
                    out.write(adts(data.size))
                    out.write(data)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            }
        }

        private fun adts(size: Int): ByteArray {
            val length = size + M4a.ADTS
            val rateIndex = 8 // 16 kHz
            val channels = 2
            return byteArrayOf(
                0xFF.toByte(), 0xF1.toByte(),
                ((1 shl 6) or (rateIndex shl 2) or (channels shr 2)).toByte(),
                (((channels and 3) shl 6) or (length shr 11)).toByte(),
                ((length shr 3) and 0xFF).toByte(),
                (((length and 7) shl 5) or 0x1F).toByte(),
                0xFC.toByte(),
            )
        }

        override fun close() {
            runCatching {
                queue(ByteArray(0), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                repeat(100) { if (drain(10_000)) return@runCatching }
            }
            runCatching { codec.stop() }
            codec.release()
            out.close()
        }
    }

    /** The app that is playing call audio now. Only a privileged caller sees whose player it is. */
    private fun callApp(context: Context, audio: AudioManager): String? = runCatching {
        val configClass = AudioPlaybackConfiguration::class.java
        val uid = audio.activePlaybackConfigurations.firstOrNull {
            it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION &&
                configClass.getMethod("getPlayerState").invoke(it) == PLAYER_STARTED
        }?.let { configClass.getMethod("getClientUid").invoke(it) as Int } ?: return null
        val packages = context.packageManager
        val name = packages.getPackagesForUid(uid)?.firstOrNull() ?: return "Call"
        runCatching { packages.getApplicationInfo(name, 0).loadLabel(packages).toString() }.getOrDefault(name)
    }.getOrNull()

    /** Recordings cut off with their recorder (USB debugging went off, a restart). */
    fun finishLeftovers(folder: File) {
        folder.listFiles { f -> f.name.endsWith(".part") }.orEmpty().forEach { it.delete() }
        for (file in folder.listFiles { f -> f.name.endsWith(".aac") }.orEmpty()) {
            if (file.length() == 0L) file.delete() else wrap(file, File(file.path.removeSuffix(".aac") + "-Cut-off.m4a"))
        }
    }

    /** Puts finished audio in an .m4a. The .aac stays if that fails. */
    fun wrap(from: File, target: File): Boolean = runCatching {
        M4a.write(from, target)
        from.delete()
    }.isSuccess

    private fun mic(context: Context, source: Int): AudioRecord {
        val record = AudioRecord.Builder()
            .setContext(context)
            .setAudioSource(source)
            .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
            .setBufferSizeInBytes(RATE * 2)
            .build()
        check(record.state == AudioRecord.STATE_INITIALIZED) { "source $source did not open" }
        return record
    }

    private fun format(mask: Int): AudioFormat = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(mask).build()

    /** Copies what call apps play, through hidden audio-policy classes only the shell user may use. */
    private class FarSide(context: Context) : AutoCloseable {
        private val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        private val policy: Any
        val record: AudioRecord

        init {
            val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val ruleBuilder = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val bool = Boolean::class.javaPrimitiveType
            val int = Int::class.javaPrimitiveType
            val rule = ruleBuilder.getConstructor().newInstance()
            ruleBuilder.getMethod("setTargetMixRole", int).invoke(rule, ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null))
            ruleBuilder.getMethod("allowPrivilegedPlaybackCapture", bool).invoke(rule, true)
            ruleBuilder.getMethod("voiceCommunicationCaptureAllowed", bool).invoke(rule, true)
            ruleBuilder.getMethod("addRule", AudioAttributes::class.java, int).invoke(
                rule,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build(),
                ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null),
            )
            val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
            val mixBuilder = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mix = mixBuilder.getConstructor(ruleClass).newInstance(ruleBuilder.getMethod("build").invoke(rule))
            mixBuilder.getMethod("setFormat", AudioFormat::class.java).invoke(mix, format(AudioFormat.CHANNEL_OUT_MONO))
            mixBuilder.getMethod("setRouteFlags", int).invoke(mix, mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null))
            val built = mixBuilder.getMethod("build").invoke(mix)
            val policyBuilder = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val builder = policyBuilder.getConstructor(Context::class.java).newInstance(context)
            policyBuilder.getMethod("addMix", mixClass).invoke(builder, built)
            policy = policyBuilder.getMethod("build").invoke(builder)!!
            val status = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", policyClass)
                .apply { isAccessible = true }.invoke(null, policy) as Int
            check(status == 0) { "audio policy refused ($status)" }
            record = try {
                policyClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, built) as AudioRecord
            } catch (e: Exception) {
                close()
                throw e
            }
        }

        override fun close() {
            runCatching {
                AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", policyClass)
                    .apply { isAccessible = true }.invoke(null, policy)
            }
        }
    }
}
