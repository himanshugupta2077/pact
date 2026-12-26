package app.pact.helper

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Puts AAC audio in a clean .m4a without encoding it again. */
object M4a {
    /** Bytes of the header in front of each frame of an .aac file. */
    const val ADTS = 7
    private const val FRAME = 1_024L

    /**
     * Copies the audio of [from] into [target], which appears only once it is whole: the helper
     * can be killed while it writes. Android's extractor hands over .aac frames with their ADTS
     * header, and Apple's players refuse an .m4a with those in, so they are left out.
     */
    fun write(from: File, target: File) {
        val part = File(target.path + ".part")
        val source = MediaExtractor()
        try {
            source.setDataSource(from.path)
            source.selectTrack(0)
            val format = source.getTrackFormat(0)
            val rate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
            val muxer = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val track = muxer.addTrack(format)
                muxer.start()
                val buffer = ByteBuffer.allocate(64 * 1_024)
                val info = MediaCodec.BufferInfo()
                var frame = 0L
                while (true) {
                    val size = source.readSampleData(buffer, 0)
                    if (size < 0) break
                    val header = if (hasHeader(buffer, size)) ADTS else 0
                    info.set(header, size - header, frame++ * FRAME * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(track, buffer, info)
                    source.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            check(part.renameTo(target)) { "could not rename ${part.name}" }
        } finally {
            source.release()
            part.delete()
        }
    }

    /** A file whose writer was killed before it added the index: the audio can't be found in it. */
    class NoIndex : java.io.IOException("the file was never finished")

    /**
     * A copy of [from] that Apple's software can read. Recordings before 26 December 2026 kept the
     * frame headers, which even Android's own extractor refuses in an .m4a. With them, the audio
     * part of the file is an .aac stream as it stands.
     */
    fun clean(from: File, target: File) {
        val (start, length) = audio(from)
        RandomAccessFile(from, "r").use { file ->
            val head = ByteArray(minOf(length, 8_192L).toInt())
            file.seek(start)
            file.readFully(head)
            val size = if (head.size > ADTS) length(ByteBuffer.wrap(head)) else 0
            if (size <= ADTS || size > head.size || !hasHeader(ByteBuffer.wrap(head), size)) {
                val part = File(target.path + ".part")
                from.copyTo(part, overwrite = true)
                check(part.renameTo(target)) { "could not rename ${part.name}" }
                return
            }
            val stream = File(target.path + ".aac")
            try {
                file.seek(start)
                stream.outputStream().buffered().use { out ->
                    val block = ByteArray(256 * 1_024)
                    var left = length
                    while (left > 0) {
                        val n = file.read(block, 0, minOf(left, block.size.toLong()).toInt())
                        if (n < 0) break
                        out.write(block, 0, n)
                        left -= n
                    }
                }
                write(stream, target)
            } finally {
                stream.delete()
            }
        }
    }

    /** Where the audio of an .m4a starts and how long it is, from its boxes. */
    internal fun audio(from: File): Pair<Long, Long> {
        RandomAccessFile(from, "r").use { file ->
            var at = 0L
            var found: Pair<Long, Long>? = null
            var index = false
            while (at + 8 <= file.length()) {
                file.seek(at)
                var size = file.readInt().toLong() and 0xFFFF_FFFFL
                val type = ByteArray(4).also { file.readFully(it) }.toString(Charsets.ISO_8859_1)
                var header = 8L
                if (size == 1L) {
                    size = file.readLong()
                    header = 16L
                }
                if (size < header || at + size > file.length()) break
                if (type == "mdat") found = Pair(at + header, size - header)
                if (type == "moov") index = true
                at += size
            }
            return found?.takeIf { index } ?: throw NoIndex()
        }
    }

    /** An ADTS sync word whose frame length is this sample's own size, so audio never matches by chance. */
    internal fun hasHeader(buffer: ByteBuffer, size: Int): Boolean {
        fun at(i: Int) = buffer.get(i).toInt() and 0xFF
        if (size <= ADTS || at(0) != 0xFF || at(1) and 0xF6 != 0xF0) return false
        return length(buffer) == size
    }

    private fun length(buffer: ByteBuffer): Int {
        fun at(i: Int) = buffer.get(i).toInt() and 0xFF
        return (at(3) and 3) shl 11 or (at(4) shl 3) or (at(5) shr 5)
    }
}
