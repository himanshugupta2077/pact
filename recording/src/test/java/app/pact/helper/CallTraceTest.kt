package app.pact.helper

import org.junit.Assert.assertEquals
import org.junit.Test

class CallTraceTest {
    @Test
    fun `lines are handed over once each, and a change is said once`() {
        var now = 0.0
        val trace = CallTrace { now }
        trace.change("your mic", "ok")
        trace.change("your mic", "ok")
        now = 12.34
        trace.change("your mic", "blocked by Android")
        trace.add("two\nlines\tand a tab")
        assertEquals(listOf("0.0s your mic: ok", "12.3s your mic: blocked by Android", "12.3s two lines and a tab"), trace.since(0))
        assertEquals(1, trace.since(2).size)
        assertEquals(0, trace.since(3).size)
    }

    @Test
    fun `levels are per side and start again`() {
        val level = Level()
        level.add(shortArrayOf(0, 16_384, 0, -16_384), 1)
        assertEquals("-6 dB, peak -6 dB, 0% zero", level.take())
        level.add(shortArrayOf(0, 16_384, 0, -16_384), 0)
        assertEquals("-96 dB, peak -96 dB, 100% zero", level.take())
        assertEquals("nothing", level.take())
    }

    @Test
    fun `how a recording ended decides whether it is kept`() {
        fun ended(app: String?, far: Boolean = true, frames: Long = 16_000, discarded: Boolean = false, error: Throwable? = null) =
            CallRecorder.Ended(app, far, frames, discarded, error)
        assertEquals("saved WhatsApp-Business", ended("WhatsApp Business").words())
        assertEquals("far side silent, saved Phone", ended("Phone", far = false).words())
        assertEquals("not a call", ended(null).words())
        assertEquals(false, ended(null).keep)
        assertEquals(true, ended(null, error = Exception("x")).keep)
        assertEquals(false, ended("Teams", discarded = true).keep)
    }
}
