package app.pact.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pact.helper.M4a
import java.io.File
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Plays one recording at a time. A file has you on the left and the other side on the right, which
 * is hard to listen to on earbuds, so both sides are played in both ears. Made for the screen that
 * shows it: call it on the main thread, and its state is Compose state.
 */
class CallPlayer(private val context: Context) {
    var stamp by mutableStateOf<String?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var run: Run? = null
    private var file: File? = null

    /** One stretch of playing. A pause, a jump and the end each finish it. */
    private class Run {
        @Volatile var stopped = false
    }

    // A call, or anything else that wants the sound, pauses it.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(SPEECH)
        .setOnAudioFocusChangeListener({ if (it < 0) pause() }, main)
        .build()

    fun open(item: CallShelf.Item) {
        if (stamp == item.stamp) return
        close()
        stamp = item.stamp
        file = item.file
        durationMs = item.seconds * 1_000
    }

    fun play() {
        val file = file ?: return
        if (playing) return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            problem = "Something else is using the sound."
            return
        }
        problem = null
        playing = true
        val from = if (positionMs >= durationMs - 500) 0L else positionMs
        val now = Run().also { run = it }
        thread(name = "call-player") {
            val error = runCatching { stream(now, file, from) }.exceptionOrNull()
            main.post {
                if (run !== now) return@post
                run = null
                playing = false
                audio.abandonAudioFocusRequest(focus)
                if (error != null) problem = "This recording can't be played."
                else if (!now.stopped) positionMs = 0
            }
        }
    }

    fun pause() {
        val now = run ?: return
        now.stopped = true
        run = null
        playing = false
        audio.abandonAudioFocusRequest(focus)
    }

    fun seek(ms: Long) {
        val was = playing
        pause()
        positionMs = ms.coerceIn(0, durationMs)
        if (was) play()
    }

    fun close() {
        pause()
        stamp = null
        file = null
        positionMs = 0
        durationMs = 0
        problem = null
    }

    private fun stream(now: Run, file: File, fromMs: Long) {
        // Pact's own files keep a header on every frame, which the decoder can't read.
        val clean = File(context.cacheDir, "playing-${file.name}")
        if (!clean.exists()) {
            context.cacheDir.listFiles { f -> f.name.startsWith("playing-") }.orEmpty().forEach { it.delete() }
            M4a.clean(file, clean)
        }
        val source = MediaExtractor()
        var codec: MediaCodec? = null
        var track: AudioTrack? = null
        try {
            source.setDataSource(clean.path)
            source.selectTrack(0)
            val format = source.getTrackFormat(0)
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val length = format.getLong(MediaFormat.KEY_DURATION) / 1_000
            main.post { if (run === now) durationMs = length }
            source.seekTo(fromMs * 1_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val mono = AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            val out = AudioTrack.Builder().setAudioAttributes(SPEECH).setAudioFormat(mono)
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 2))
                .build().also { track = it }
            out.play()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var written = 0L
            var shown = 0L
            while (!now.stopped) {
                if (!fed) {
                    val index = decoder.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val size = source.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        fed = size < 0
                        decoder.queueInputBuffer(index, 0, maxOf(size, 0), maxOf(source.sampleTime, 0), if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        source.advance()
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 5_000)
                if (index < 0) continue
                val pcm = decoder.getOutputBuffer(index)!!.apply { position(info.offset); limit(info.offset + info.size) }.order(ByteOrder.nativeOrder()).asShortBuffer()
                val samples = ShortArray(pcm.remaining()).also { pcm.get(it) }
                decoder.releaseOutputBuffer(index, false)
                val mixed = both(samples, channels)
                out.write(mixed, 0, mixed.size)
                written += mixed.size
                val at = fromMs + (out.playbackHeadPosition.toLong() and 0xFFFF_FFFFL) * 1_000 / rate
                if (at - shown >= 250) {
                    shown = at
                    main.post { if (run === now) positionMs = at }
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            // What is still in the buffer is part of the recording.
            while (!now.stopped && (out.playbackHeadPosition.toLong() and 0xFFFF_FFFFL) < written) {
                val before = out.playbackHeadPosition
                Thread.sleep(60)
                if (out.playbackHeadPosition == before) break
            }
        } finally {
            runCatching { track?.pause() }
            track?.release()
            runCatching { codec?.stop() }
            codec?.release()
            source.release()
        }
    }

    private companion object {
        val SPEECH: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}

/** Both sides in one channel. They seldom talk at once, so they are added, and held at full scale. */
internal fun both(samples: ShortArray, channels: Int): ShortArray {
    if (channels < 2) return samples
    return ShortArray(samples.size / channels) { i ->
        (samples[i * channels] + samples[i * channels + 1]).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
}
