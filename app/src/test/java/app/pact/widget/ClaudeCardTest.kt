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
    fun theGraphsBarsAreTheSpeedInEachTwentyMinutes() {
        // 10 points in the first twenty minutes, nothing for an hour, then a reset and 6 more
        // points over forty minutes; half a point down in between is rounding, not a reset.
        val points = listOf(0 to 10.0, 20 to 20.0, 50 to 19.6, 80 to 20.0, 90 to 2.0, 130 to 8.0)
            .map { TrendPoint(at(it.first), it.second, null, null) }
        val rates = trendBars(points, at(140))
        assertEquals(72, rates.size)
        val last = rates.takeLast(7)
        assertEquals(30.0, last[0], 1e-6)
        assertEquals(0.0, last[1], 1e-6)
        assertEquals(0.4, last[2], 1e-6)
        assertEquals((2 + 1.5) * 3, last[4], 1e-6)
        assertEquals(9.0, last[5], 1e-6)
        assertEquals(4.5, last[6], 1e-6)
        assertEquals(4.5, trendRateNow(points, at(140))!!, 1e-6)
        assertNull(trendRateNow(points, at(151)))
        assertNull(trendRateNow(emptyList(), t0))
    }

    @Test
    fun whatTheMacSleptThroughIsSpreadOverTheSleep() {
        val points = listOf(TrendPoint(at(0), 10.0, null, null), TrendPoint(at(120), 40.0, null, null))
        trendBars(points, at(120)).takeLast(6).forEach { assertEquals(15.0, it, 1e-6) }
    }

    @Test
    fun theGraphsTopAndColours() {
        assertEquals(40.0, trendTop(listOf(0.0, 30.0)), 0.0)
        assertEquals(80.0, trendTop(listOf(0.0, 61.0)), 0.0)
        assertEquals(40.0, trendTop(emptyList()), 0.0)
        assertEquals(listOf(0, 0, 1, 2), listOf(0.0, 20.0, 20.5, 40.0).map { rateLevel(it) })
        // The labels go where the bars are lower.
        assertEquals(true, labelsOnLeft(listOf(0.0, 1.0, 9.0, 9.0, 9.0, 9.0, 9.0, 5.0)))
        assertEquals(false, labelsOnLeft(listOf(7.0, 1.0, 9.0, 9.0, 9.0, 9.0, 0.0, 5.0)))
    }

    @Test
    fun theGraphsHoursOfTheClock() {
        val start = ms("2026-12-13T07:35:00Z")
        val end = ms("2026-12-14T07:35:00Z")
        assertEquals(
            listOf("2026-12-13T12:00:00Z", "2026-12-13T18:00:00Z", "2026-12-14T00:00:00Z", "2026-12-14T06:00:00Z").map { ms(it) },
            clockHours(start, end, 6, utc),
        )
        assertEquals(listOf(ms("2026-12-13T12:00:00Z"), ms("2026-12-14T00:00:00Z")), clockHours(start, end, 12, utc))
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
