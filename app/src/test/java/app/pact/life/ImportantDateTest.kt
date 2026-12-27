package app.pact.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ImportantDateTest {
    private fun day(text: String) = LocalDate.parse(text)

    private fun date(on: String, repeat: Repeat = Repeat.NEVER, title: String = "Passport renewal", area: Area = Area.PERSONAL) =
        ImportantDate(id = title, title = title, date = day(on), repeat = repeat, area = area)

    @Test
    fun `a one-off is its own day, and gone once it has passed`() {
        val d = date("2027-03-10")
        assertEquals(day("2027-03-10"), d.next(day("2027-03-01")))
        assertEquals("the day itself still counts", day("2027-03-10"), d.next(day("2027-03-10")))
        assertNull(d.next(day("2027-03-11")))
    }

    @Test
    fun `every year comes round on the same day`() {
        val d = date("2020-03-10", Repeat.YEARLY)
        assertEquals(day("2027-03-10"), d.next(day("2027-01-01")))
        assertEquals(day("2027-03-10"), d.next(day("2027-03-10")))
        assertEquals(day("2028-03-10"), d.next(day("2027-03-11")))
        assertEquals("not before it first happens", day("2030-06-01"), date("2030-06-01", Repeat.YEARLY).next(day("2027-01-01")))
    }

    @Test
    fun `29 February falls on the 28th in a short year and goes back to the 29th`() {
        val d = date("2024-02-29", Repeat.YEARLY)
        assertEquals(day("2027-02-28"), d.next(day("2027-01-01")))
        assertEquals(day("2028-02-29"), d.next(day("2027-03-01")))
    }

    @Test
    fun `every month keeps the 31st, on the last day of a short month`() {
        val d = date("2026-01-31", Repeat.MONTHLY)
        assertEquals(day("2027-02-28"), d.next(day("2027-02-01")))
        assertEquals(day("2027-03-31"), d.next(day("2027-03-01")))
        assertEquals(day("2027-04-30"), d.next(day("2027-04-01")))
        assertEquals("the day itself", day("2027-04-30"), d.next(day("2027-04-30")))
        assertEquals("the day after, next month's", day("2027-05-31"), d.next(day("2027-05-01")))
    }

    @Test
    fun `every two weeks keeps its weekday, counted from the first day`() {
        val d = date("2026-11-08", Repeat.TWO_WEEKS)
        assertEquals(day("2026-11-08"), d.next(day("2026-11-01")))
        assertEquals(day("2026-11-22"), d.next(day("2026-11-09")))
        assertEquals("the day itself", day("2026-11-22"), d.next(day("2026-11-22")))
        assertEquals(day("2027-01-03"), d.next(day("2026-12-27")))
        assertEquals(day("2027-01-03"), d.next(day("2027-01-03")))
        assertEquals(day("2027-01-17"), d.next(day("2027-01-04")))
    }

    @Test
    fun `every two years skips the year between`() {
        val d = date("2028-02-10", Repeat.TWO_YEARS)
        assertEquals(day("2028-02-10"), d.next(day("2027-01-01")))
        assertEquals(day("2030-02-10"), d.next(day("2028-02-11")))
        assertEquals(day("2030-02-10"), d.next(day("2029-06-01")))
        assertEquals(day("2030-02-10"), d.next(day("2030-02-10")))
        assertEquals(day("2032-02-10"), d.next(day("2030-02-11")))
        assertEquals("29 February every other leap year", day("2032-02-29"), date("2024-02-29", Repeat.TWO_YEARS).next(day("2030-03-01")))
        assertEquals(day("2026-02-28"), date("2024-02-29", Repeat.TWO_YEARS).next(day("2025-01-01")))
    }

    @Test
    fun `soonest first, one area at a time, passed ones apart`() {
        val today = day("2027-01-10")
        val all = listOf(
            date("2027-02-01", title = "Tax filing", area = Area.JOB),
            date("2020-01-12", Repeat.YEARLY, title = "Asha's birthday"),
            date("2027-01-05", title = "Old thing"),
            date("2026-12-01", title = "Older thing", area = Area.JOB),
            date("2027-01-10", title = "Rent agreement"),
        )
        assertEquals(listOf("Rent agreement" to 0, "Asha's birthday" to 2, "Tax filing" to 22), Dates.upcoming(all, today).map { it.date.title to it.daysLeft })
        assertEquals(listOf("Tax filing"), Dates.upcoming(all, today, Area.JOB).map { it.date.title })
        assertEquals("the latest first", listOf("Old thing", "Older thing"), Dates.past(all, today).map { it.title })
        assertEquals(listOf("Older thing"), Dates.past(all, today, Area.JOB).map { it.title })
    }

    @Test
    fun `how the days read`() {
        assertEquals(listOf("Today", "Tomorrow", "2 days", "40 days"), listOf(0, 1, 2, 40).map { Dates.countdown(it) })
        assertEquals("Wed 10 Mar", Dates.day(day("2027-03-10"), day("2027-01-01")))
        assertEquals("next month is next year, and still needs no year", "Fri 8 Jan", Dates.day(day("2027-01-08"), day("2026-12-27")))
        assertEquals("more than eleven months off", "Fri 10 Mar 2028", Dates.day(day("2028-03-10"), day("2027-01-01")))
        assertEquals("a past year", "Sun 20 Dec 2026", Dates.day(day("2026-12-20"), day("2027-01-05")))
        assertEquals("Fri 8 Jan 2027", Dates.dayWithYear(day("2027-01-08")))
        assertEquals(
            listOf("On the day", "1 day before", "3 days before", "1 week before", "2 weeks before", "1 month before"),
            ImportantDate.REMIND_CHOICES.map { Dates.lead(it) },
        )
    }

    @Test
    fun `a date's own leads are offered beside the usual ones`() {
        assertEquals(ImportantDate.REMIND_CHOICES, Dates.remindChoices(listOf(7, 1, 0)))
        assertEquals(listOf(0, 1, 2, 3, 7, 14, 15, 30, 60), Dates.remindChoices(listOf(60, 15, 2, 0, -1)))
        assertEquals(listOf("2 days before", "15 days before", "60 days before"), listOf(2, 15, 60).map { Dates.lead(it) })
    }

    @Test
    fun `written and read back the same`() {
        val all = listOf(
            ImportantDate("a", "Asha's birthday", day("2020-01-12"), Area.PERSONAL, Repeat.YEARLY, "Cake.\nCall at 9.", listOf(7, 0), "ticktick:123"),
            ImportantDate("b", "Audit \"window\" ends", day("2027-03-31"), Area.JOB, remindDays = emptyList()),
        )
        assertEquals(all, Dates.parse(Dates.write(all)))
    }

    @Test
    fun `one bad entry doesn't lose the rest, and rubbish isn't an empty list`() {
        val text = """[{"id":"a","title":"Kept","date":"2027-03-10"},{"id":"b","title":"No date"},{"id":"c","title":"Bad date","date":"soon"}]"""
        val kept = Dates.parse(text)!!
        assertEquals(listOf("Kept"), kept.map { it.title })
        assertEquals("what an entry doesn't say", ImportantDate("a", "Kept", day("2027-03-10")), kept.single())
        assertNull(Dates.parse("half a fi"))
        assertNull(Dates.parse(""))
        assertEquals(emptyList<ImportantDate>(), Dates.parse("[]"))
    }
}
