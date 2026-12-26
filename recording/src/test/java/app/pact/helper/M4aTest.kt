package app.pact.helper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class M4aTest {
    private fun frame(size: Int, length: Int = size) = ByteBuffer.wrap(ByteArray(size)).apply {
        put(0, 0xFF.toByte()); put(1, 0xF1.toByte()); put(2, 0x60)
        put(3, (0x80 or (length shr 11)).toByte()); put(4, (length shr 3 and 0xFF).toByte()); put(5, ((length and 7 shl 5) or 0x1F).toByte()); put(6, 0xFC.toByte())
    }

    @Test
    fun `a frame header is found by its sync word and its own length`() {
        assertTrue(M4a.hasHeader(frame(519), 519))
        assertTrue(M4a.hasHeader(frame(2_100), 2_100))
        assertFalse(M4a.hasHeader(frame(519, length = 400), 519))
        assertFalse(M4a.hasHeader(ByteBuffer.wrap(ByteArray(519)), 519))
        assertFalse(M4a.hasHeader(frame(8), 7))
    }

    @Test
    fun `the audio is found in the boxes, with a long size too`() {
        val file = java.io.File.createTempFile("m4a", null)
        fun box(type: String, body: ByteArray) = ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()
        val long = ByteBuffer.allocate(16 + 100).putInt(1).put("mdat".toByteArray()).putLong(116).put(ByteArray(100)).array()
        try {
            file.writeBytes(box("ftyp", ByteArray(16)) + long + box("moov", ByteArray(30)))
            org.junit.Assert.assertEquals(Pair(40L, 100L), M4a.audio(file))
            file.writeBytes(box("ftyp", ByteArray(16)) + long)
            org.junit.Assert.assertThrows(M4a.NoIndex::class.java) { M4a.audio(file) }
        } finally {
            file.delete()
        }
    }
}
