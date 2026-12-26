package app.pact.helper

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Records a call inside [HelperMain], as the shell user: an app can't hear the other side.
 * You on the left channel, the other side on the right, so a transcript can tell them apart.
 *
 * An app call's far side is copied by a loop-back audio policy, before it reaches the earpiece,
 * speaker or Bluetooth, so the output doesn't matter. The mic follows the call's own route.
 * Audio goes to an .aac file that is playable up to its last frame if the helper dies, and is
 * wrapped into an .m4a when the call ends.
 */
object CallRecorder {
    /** Android refuses privileged capture of call audio above this. */
    private const val RATE = 16_000
    private const val BIT_RATE = 64_000
    private const val CHUNK = 1_024
    private const val PLAYER_STARTED = 2
    private const val SHELL_PKG = "com.android.shell"

    /** How far behind the clock the file is written, so both sides have arrived. */
    private const val DELAY_FRAMES = RATE * 3 / 10

    /** The call counts as over once the phone has been out of call mode this long. */
    private const val ENDED_MS = 3_000L

    private class Session(val file: File, val phone: Boolean) {
        @Volatile var stopping = false
        @Volatile var discard = false

        /** The call app's name; stays null until something plays as a call. */
        @Volatile var app: String? = if (phone) "Phone" else null
        @Volatile var farHeard = false
        @Volatile var frames = 0L
        @Volatile var micPeak = 0
        @Volatile var farPeak = 0
        val blocks = MicBlocks()
        @Volatile var result: String? = null
        lateinit var worker: Thread
    }

    @Volatile private var current: Session? = null
    private var last: String = "idle"
    private var lastBlocks = MicBlocks()

    val isRecording: Boolean get() = current != null

    /** Starts recording the call that is on now into [path] (without an extension). */
    @Synchronized
    fun start(path: String): String {
        if (current != null) return "already recording"
        val context = shellContext
        val audio = context.getSystemService(AudioManager::class.java)
        val phone = when (audio.mode) {
            AudioManager.MODE_IN_CALL -> true
            AudioManager.MODE_IN_COMMUNICATION -> false
            else -> return "no call is on"
        }
        val file = File("$path.aac")
        file.parentFile?.mkdirs()
        file.parentFile?.let { finishLeftovers(it) }
        val policy = if (phone) null else FarSide(context)
        val sides = try {
            val far = policy?.record ?: mic(context, MediaRecorder.AudioSource.VOICE_DOWNLINK)
            Pair(mic(context, MediaRecorder.AudioSource.MIC), far)
        } catch (e: Exception) {
            policy?.close()
            return "failed: ${e.cause ?: e}"
        }
        val session = Session(file, phone)
        session.worker = thread(name = "call-recorder") {
            val outcome = runCatching { record(session, context, audio, sides.first, sides.second) }
            for (side in listOf(sides.first, sides.second)) {
                runCatching { side.stop() }
                runCatching { side.release() }
            }
            policy?.close()
            session.result = when {
                session.discard -> discard(session, "discarded")
                // Dictation and voice typing also switch to call mode; nothing ever played as a call.
                session.app == null -> discard(session, "not a call")
                else -> outcome.fold({ save(session) }, { "failed: $it; kept ${session.file.name}" })
            }
            lastBlocks = session.blocks
            last = session.result!!
            current = null
        }
        current = session
        return "recording"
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
        AacFile(session.file).use { out ->
            mic.startRecording()
            far.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the mic did not start" }
            val began = SystemClock.elapsedRealtime()
            var callSeen = began
            var asked = 0L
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
                }
                if (now - micAsked > 1_000) {
                    micAsked = now
                    val blocked = runCatching { mic.activeRecordingConfiguration?.isClientSilenced }.getOrNull() == true
                    // Even a quiet room is never exactly zero, except through a call app's noise filter.
                    val silent = session.frames - micFrames >= RATE / 2 && micPeak <= 2
                    session.blocks.add(session.frames / RATE, if (blocked) "blocked" else if (silent) "silent" else null)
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
                    out.write(stereo)
                    session.frames += CHUNK
                }
                if (ending) {
                    session.blocks.add(session.frames / RATE, null)
                    return
                }
                Thread.sleep(20)
            }
        }
    }

    /**
     * One side, placed on the recording's clock. A capture that stalls (nothing playing, a route
     * change) leaves silence, and one whose clock runs off is put back once it is [SLACK] out.
     */
    private class Side(private val source: AudioRecord) {
        private val ring = ShortArray(RATE * 4)
        private val buffer = ShortArray(RATE / 5)
        private var written = 0L

        fun pull(clock: Long) {
            while (true) {
                val n = source.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                if (n <= 0) return
                // These frames were heard just before now.
                val expected = clock - n
                if (expected - written > SLACK) {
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
    private class AacFile(file: File) : AutoCloseable {
        private val out = FileOutputStream(file)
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

    private fun discard(session: Session, why: String): String {
        session.file.delete()
        return why
    }

    /** "saved <path>", with "far side silent" in front when only you were heard. */
    private fun save(session: Session): String {
        if (session.frames == 0L) return discard(session, "nothing recorded")
        val app = session.app.orEmpty().replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "Call" }
        val target = File(session.file.path.removeSuffix(".aac") + "-$app.m4a")
        val kept = if (wrap(session.file, target)) target else session.file
        return (if (session.farHeard) "saved " else "far side silent, saved ") + kept.path
    }

    /** Recordings cut off with the helper (USB debugging went off, a restart) are finished on the next call. */
    private fun finishLeftovers(folder: File) {
        folder.listFiles { f -> f.name.endsWith(".part") }.orEmpty().forEach { it.delete() }
        for (file in folder.listFiles { f -> f.name.endsWith(".aac") }.orEmpty()) {
            if (file.length() == 0L) file.delete() else wrap(file, File(file.path.removeSuffix(".aac") + "-Cut-off.m4a"))
        }
    }

    /** Puts finished audio in an .m4a. The .aac stays if that fails. */
    private fun wrap(from: File, target: File): Boolean = runCatching {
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
