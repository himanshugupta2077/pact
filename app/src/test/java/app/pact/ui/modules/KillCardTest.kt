package app.pact.ui.modules

import app.pact.data.GroupRule
import app.pact.data.WindowMode
import org.junit.Assert.assertEquals
import org.junit.Test

class KillCardTest {
    @Test
    fun choicesReadAsMinutesOrHours() {
        assertEquals("5 min", killChoice(5))
        assertEquals("20 min", killChoice(20))
        assertEquals("1 hour", killChoice(60))
    }

    @Test
    fun timeLeftRoundsUpToTheMinuteThenCountsSeconds() {
        assertEquals("5 min", killLeft(300_000L))
        assertEquals("5 min", killLeft(240_001L))
        assertEquals("1 min", killLeft(60_000L))
        assertEquals("59 sec", killLeft(59_999L))
        assertEquals("0 sec", killLeft(0L))
    }

    @Test
    fun theWeekLine() {
        assertEquals("Not used yet this week.", killWeek(0, 0))
        assertEquals("Used once this week, 4 min off.", killWeek(1, 4))
        assertEquals("Used 3 times this week, 27 min off.", killWeek(3, 27))
    }

    @Test
    fun thePromiseListsGroupsThatShareARuleOnOneLine() {
        val groups = listOf(
            group("Video", limit = 40, mode = WindowMode.ALLOW, start = 660, end = 1200),
            group("Social", limit = 30, mode = WindowMode.ALLOW, start = 660, end = 1200),
            group("games", limit = 40, mode = WindowMode.ALLOW, start = 660, end = 1200),
            group("Shopping", limit = 20, mode = WindowMode.BLOCK, start = 1320, end = 600),
            group("Maps"),
        )
        assertEquals(
            listOf(
                "games, Video · allowed only 11:00 AM – 8:00 PM, 40 min a day",
                "Shopping · blocked during 10:00 PM – 10:00 AM, 20 min a day",
                "Social · allowed only 11:00 AM – 8:00 PM, 30 min a day",
            ),
            killPromise(groups),
        )
    }

    @Test
    fun thePromiseShowsHoursOrLimitAlone() {
        assertEquals(
            listOf("Games · allowed only 11:00 AM – 8:00 PM", "News · 15 min a day"),
            killPromise(listOf(group("News", limit = 15), group("Games", mode = WindowMode.ALLOW, start = 660, end = 1200))),
        )
        assertEquals(emptyList<String>(), killPromise(emptyList()))
    }

    private fun group(name: String, limit: Int = 0, mode: WindowMode = WindowMode.NONE, start: Int = 0, end: Int = 0) =
        GroupRule(
            id = name,
            name = name,
            dailyLimitMinutes = limit,
            windowMode = mode.name,
            windowStartMinutes = start,
            windowEndMinutes = end,
            packages = emptySet(),
        )
}
