package app.pact.ship

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacSleepTest {
    private val asked = 1_000_000_000L
    private val nap = MacNap(asked, asked + 20 * 60_000L)

    private fun report(at: Long, sleeping: Boolean = false) =
        MacStatus.parse("""{"schema":1,"sleeping":$sleeping,"published_at":"${java.time.Instant.ofEpochMilli(at)}"}""", 0L)

    @Test
    fun asleepUntilTheMacIsHeardFrom() {
        val later = asked + 10 * 60_000L
        assertTrue(stillAsleep(nap, null, later))
        assertTrue("from before asking", stillAsleep(nap, report(asked - 5_000), later))
        assertTrue("its answer as it fell asleep", stillAsleep(nap, report(asked + 20_000), later))
        assertTrue("its goodbye", stillAsleep(nap, report(asked + 70_000, sleeping = true), later))
        assertFalse("the lid was opened", stillAsleep(nap, report(asked + 5 * 60_000L), later))
        assertFalse("long past the time", stillAsleep(nap, null, nap.wakeAtMs!! + MacSleep.WAIT_MS + 1))
        assertTrue("no wake time never runs out", stillAsleep(MacNap(asked, null), null, asked + 86_400_000L))
    }

    @Test
    fun customTimes() {
        assertEquals(5400L, customSeconds("1.5", NapUnit.HOURS))
        assertEquals(90L, customSeconds(" 90 ", NapUnit.SECONDS))
        assertEquals(172_800L, customSeconds("2", NapUnit.DAYS))
        assertEquals(null, customSeconds("abc", NapUnit.MINUTES))
        assertEquals(null, customSeconds("0", NapUnit.MINUTES))
        assertEquals(NapUnit.MINUTES, NapUnit.of(5400))
        assertEquals(NapUnit.SECONDS, NapUnit.of(90))
        assertEquals(NapUnit.DAYS, NapUnit.of(172_800))
        assertTrue(napProblem(59)!!.startsWith("A minute"))
        assertEquals(null, napProblem(60))
        assertEquals("A week at most.", napProblem(MacSleep.MAX_SECONDS + 1))
        assertEquals("1 h 30 min", napLength(5400))
        assertEquals("1 min 30 s", napLength(90))
        assertEquals("2 days 3 h", napLength(2 * 86_400L + 3 * 3600 + 59))
        assertEquals("1 day", napLength(86_400))
    }

    @Test
    fun clockTimeIsTheNextOne() {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2026-12-26T22:30:20Z").toEpochMilli()
        fun next(h: Int, m: Int) = java.time.Instant.ofEpochMilli(nextAt(java.time.LocalTime.of(h, m), now, zone)).toString()
        assertEquals("later today", "2026-12-26T23:15:00Z", next(23, 15))
        assertEquals("in the morning", "2026-12-27T07:00:00Z", next(7, 0))
        assertEquals("this very minute is tomorrow's", "2026-12-27T22:30:00Z", next(22, 30))
    }

    @Test
    fun saysWhenItIsBack() {
        assertEquals("Back at 8:52 pm", napText(nap) { "8:52 pm" })
        assertEquals("Until you open the lid", napText(MacNap(asked, null)) { "" })
    }
}
