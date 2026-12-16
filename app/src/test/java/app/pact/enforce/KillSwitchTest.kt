package app.pact.enforce

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime

class KillSwitchTest {
    @Test
    fun timeLeftCountsDownOnTheBootClock() {
        assertEquals(240_000L, KillSwitch.remaining(untilElapsed = 300_000L, savedBoot = 7, nowElapsed = 60_000L, boot = 7))
        assertEquals(1L, KillSwitch.remaining(300_000L, 7, 299_999L, 7))
    }

    @Test
    fun timeLeftIsZeroOnceDue() {
        assertEquals(0L, KillSwitch.remaining(300_000L, 7, 300_000L, 7))
        assertEquals(0L, KillSwitch.remaining(300_000L, 7, 900_000L, 7))
    }

    @Test
    fun aRebootEndsIt() {
        // The boot clock started over, so the saved end is far ahead again.
        assertEquals(0L, KillSwitch.remaining(untilElapsed = 3_600_000L, savedBoot = 7, nowElapsed = 20_000L, boot = 8))
    }

    @Test
    fun timeLeftNeverPassesTheLongestChoice() {
        val longest = KillSwitch.CHOICES.max() * 60_000L
        assertEquals(longest, KillSwitch.remaining(untilElapsed = Long.MAX_VALUE / 2, savedBoot = 7, nowElapsed = 0L, boot = 7))
    }

    @Test
    fun theWeekCountsUsesAndMinutesOff() {
        val monday = OffsetDateTime.parse("2026-12-14T00:00:00Z").toInstant().toEpochMilli()
        val lines = listOf(
            "2026-12-13T21:00:00Z,on,20,",
            "2026-12-13T21:20:00Z,off,20,time up",
            "2026-12-14T09:00:00Z,on,5,",
            "2026-12-14T09:03:10Z,off,4,turned back on",
            "2026-12-16T12:30:00Z,on,60,",
            "2026-12-16T12:31:02Z,off,2,blocked app com.instagram.android",
        )
        assertEquals(2 to 6, KillLog.week(lines, monday))
    }

    @Test
    fun theWeekSkipsBrokenLines() {
        val monday = OffsetDateTime.parse("2026-12-14T00:00:00Z").toInstant().toEpochMilli()
        val lines = listOf(
            "",
            "not a line",
            "yesterday,on,5,",
            "2026-12-15T10:00:00Z,on",
            "2026-12-15T10:00:00Z,off,soon,time up",
            "2026-12-15T10:00:00Z,on,5,",
        )
        assertEquals(1 to 0, KillLog.week(lines, monday))
        assertEquals(0 to 0, KillLog.week(emptyList(), monday))
    }
}
