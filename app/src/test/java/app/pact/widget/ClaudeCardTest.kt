package app.pact.widget

import app.pact.ship.ClaudeAccount
import app.pact.ship.ClaudeReport
import app.pact.ship.TrendPoint
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClaudeCardTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    private fun hours(h: Int) = h * 3_600_000.0 / WEEK_MS

    private val t0 = ms("2026-12-13T00:00:00Z")
    private fun at(minutes: Int) = t0 + minutes * 60_000L

    @Test
    fun aGraphLineEndsAtAResetAndTheSessionsAtASleep() {
        val points = listOf(0 to 10.0, 5 to 30.0, 10 to 29.6, 15 to 2.0, 20 to 4.0, 400 to 9.0)
            .map { TrendPoint(at(it.first), it.second, 50.0, null) }
        // Half a point down is rounding, not a reset.
        assertEquals(listOf(3, 2, 1), trendRuns(points, t0, TREND_ASLEEP_MS) { it.session }.map { it.size })
        assertEquals(listOf(5), trendRuns(points, at(5)) { it.week }.map { it.size })
        assertEquals(emptyList<Int>(), trendRuns(points, t0) { it.fable }.map { it.size })
    }

    @Test
    fun theGraphStartsAtItsFirstPointWithinOneToTwoDays() {
        val now = at(3 * 1440)
        assertEquals(now - TREND_SHORTEST_MS, trendStart(emptyList(), now))
        assertEquals(now - TREND_SHORTEST_MS, trendStart(listOf(TrendPoint(at(3 * 1440 - 60), 1.0, 1.0, null)), now))
        assertEquals(at(2 * 1440 - 60), trendStart(listOf(TrendPoint(at(2 * 1440 - 60), 1.0, 1.0, null)), now))
        assertEquals(now - TREND_LONGEST_MS, trendStart(listOf(TrendPoint(t0, 1.0, 1.0, null)), now))
    }

    @Test
    fun theGraphsDaysBeginAtEachMidnight() {
        val start = ms("2026-12-12T15:30:00Z")
        val days = trendDays(start, ms("2026-12-14T07:00:00Z"), utc)
        assertEquals(listOf(start, ms("2026-12-13T00:00:00Z"), ms("2026-12-14T00:00:00Z")), days)
        assertEquals(listOf("Sat", "Sun", "Mon"), days.map { dayName(it, utc) })
    }

    @Test
    fun theLegendShortensUntilItFits() {
        val wide = { text: String -> text.length * 5f }
        val values = listOf("27%", "70%", "73%")
        // Each item: 15 fixed, its title and its value.
        assertEquals(listOf("5 hours", "Week", "Fable") to false, legendStyle(values, 170f, 15f, wide, wide))
        assertEquals(listOf("5h", "Week", "Fable") to false, legendStyle(values, 150f, 15f, wide, wide))
        // Too narrow for titles beside the numbers: they go underneath, in full.
        assertEquals(listOf("5 hours", "Week", "Fable") to true, legendStyle(values, 140f, 15f, wide, wide))
        assertEquals(listOf("5 hours", "Week", "Fable") to true, legendStyle(values.take(2), 10f, 15f, wide, wide))
    }

    @Test
    fun weekCutAtEachMidnight() {
        // Starts Tue 8 Dec 20:00: a 4-hour first piece, six whole days, a 20-hour last piece.
        val week = weekDays(ms("2026-12-15T20:00:00Z"), utc)
        assertEquals(9, week.cuts.size)
        assertEquals(0.0, week.cuts.first(), 0.0)
        assertEquals(hours(4), week.cuts[1], 1e-9)
        assertEquals(hours(4 + 24), week.cuts[2], 1e-9)
        assertEquals(1.0, week.cuts.last(), 0.0)
        assertEquals(ms("2026-12-08T20:00:00Z"), week.days.first())
        assertEquals(ms("2026-12-15T00:00:00Z"), week.days.last())
        assertEquals(listOf("Tue", "Wed", "Thu", "Fri", "Sat", "Sun", "Mon", "Tue"), week.days.map { dayName(it, utc) })
    }

    @Test
    fun aThinLastDayJoinsTheDayBefore() {
        // Ends Wed 16 Dec 02:00: the last 2 hours join Tuesday.
        val week = weekDays(ms("2026-12-16T02:00:00Z"), utc)
        assertEquals(8, week.cuts.size)
        assertEquals(7, week.days.size)
        assertEquals(hours(22 + 5 * 24), week.cuts[6], 1e-9)
        assertEquals("Tue", dayName(week.days.last(), utc))
    }

    @Test
    fun aThinFirstDayJoinsTheDayAfter() {
        // Starts Tue 8 Dec 22:00: its 2 hours join Wednesday, which keeps its name.
        val week = weekDays(ms("2026-12-15T22:00:00Z"), utc)
        assertEquals(8, week.cuts.size)
        assertEquals(hours(2 + 24), week.cuts[1], 1e-9)
        assertEquals(ms("2026-12-09T00:00:00Z"), week.days.first())
        assertEquals(week.cuts.size - 1, week.days.size)
    }

    @Test
    fun weekCutsFollowLocalMidnightAcrossDaylightSaving() {
        val newYork = ZoneId.of("America/New_York")
        val week = weekDays(ms("2026-11-04T17:00:00Z"), newYork)
        assertEquals(week.cuts.size - 1, week.days.size)
        val midnights = week.days.drop(1).map { Instant.ofEpochMilli(it).atZone(newYork).toLocalTime().toString() }
        assertEquals(List(midnights.size) { "00:00" }, midnights)
    }

    @Test
    fun timeLeft() {
        val now = ms("2026-12-13T10:00:00Z")
        assertEquals("3d 20h", timeLeftText(now + (3 * 24 + 20) * 3_600_000L + 59_000, now))
        assertEquals("12h 56m", timeLeftText(now + (12 * 60 + 56) * 60_000L, now))
        assertEquals("8m", timeLeftText(now + 8 * 60_000L + 30_000, now))
        assertEquals("0m", timeLeftText(now - 60_000, now))
    }

    @Test
    fun clock() {
        val now = ms("2026-12-13T10:00:00Z")
        assertEquals("1:30 pm", clockText(ms("2026-12-13T13:30:00Z"), now, utc))
        assertEquals("Tue 1:30 am", clockText(ms("2026-12-15T01:30:00Z"), now, utc))
        assertEquals("Sat 12:05 am", clockText(ms("2026-12-12T00:05:00Z"), now, utc))
    }

    @Test
    fun levelsAndTexts() {
        assertEquals(0, usedLevel(null))
        assertEquals(0, usedLevel(69))
        assertEquals(1, usedLevel(70))
        assertEquals(1, usedLevel(89))
        assertEquals(2, usedLevel(90))
        assertEquals("34% left", percentLeftText(66))
        assertEquals("0% left", percentLeftText(104))
        assertEquals("–", percentLeftText(null))
        assertEquals("$50", dollars(50.0))
        assertEquals("$2.91", dollars(2.91))
    }

    @Test
    fun nowLine() {
        val now = ms("2026-12-13T10:00:00Z")
        assertEquals(0.6, throughFraction(now + 2 * 3_600_000L, SESSION_MS, now)!!, 1e-9)
        assertNull(throughFraction(null, SESSION_MS, now))
        assertNull(throughFraction(now + 6 * 3_600_000L, SESSION_MS, now))
        assertNull(throughFraction(now, SESSION_MS, now))
    }

    @Test
    fun footerTextsNeverOverlap() {
        val measure = { s: String -> s.length.toFloat() }
        // "4d 3h left" is 10 wide, "resets Tue 1:30 am" 18, "Tue 1:30 am" 11, with a gap of 2.
        assertEquals("4d 3h left" to "resets Tue 1:30 am", footerTexts("4d 3h left", "Tue 1:30 am", 30f, 2f, measure))
        assertEquals("4d 3h left" to "Tue 1:30 am", footerTexts("4d 3h left", "Tue 1:30 am", 29f, 2f, measure))
        assertEquals(null to "Tue 1:30 am", footerTexts("4d 3h left", "Tue 1:30 am", 22f, 2f, measure))
        assertEquals(null to null, footerTexts("4d 3h left", "Tue 1:30 am", 10f, 2f, measure))
    }

    @Test
    fun dayNamesFallBackToOneLetter() {
        val measure = { s: String -> s.length * 5f }
        assertEquals("Tue", dayLabel("Tue", 16f, false, measure))
        assertEquals("T", dayLabel("Tue", 15f, false, measure))
        assertEquals("T", dayLabel("Tue", 16f, true, measure))
        assertNull(dayLabel("Tue", 5f, false, measure))
    }

    @Test
    fun aWholeDayTooNarrowShortensTheRow() {
        // Day width 20: a 10-wide part day never decides, a whole day does.
        assertEquals(false, shortDayNames(listOf(15f, 15f), listOf(10f, 20f), 20f))
        assertEquals(true, shortDayNames(listOf(15f, 19.5f), listOf(10f, 20f), 20f))
    }

    @Test
    fun oldReadingsShowTheirTime() {
        val now = ms("2026-12-13T11:00:00Z")
        val read = ms("2026-12-13T10:40:00Z")
        val account = ClaudeAccount("clw", "Work", read, null, null, null)
        assertNull(staleSince(ClaudeReport(ms("2026-12-13T10:55:00Z"), listOf(account), 0L), account, now))
        // Published 20 minutes ago: the Mac is asleep or away.
        assertEquals(read, staleSince(ClaudeReport(ms("2026-12-13T10:40:00Z"), listOf(account), 0L), account, now))
        // Republished, but the login has not been read for half an hour.
        val old = account.copy(readAtMs = ms("2026-12-13T10:30:00Z"))
        assertEquals(old.readAtMs, staleSince(ClaudeReport(ms("2026-12-13T10:58:00Z"), listOf(old), 0L), old, now))
    }
}
