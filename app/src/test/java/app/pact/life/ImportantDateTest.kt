package app.pact.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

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
        assertEquals("the 31st again when the month has one", day("2027-07-31"), d.next(day("2027-07-01")))
    }

    @Test
    fun `every two weeks keeps its weekday, counted from the first day`() {
        val d = date("2027-03-02", Repeat.TWO_WEEKS)
        assertEquals(day("2027-03-02"), d.next(day("2027-02-20")))
        assertEquals(day("2027-03-16"), d.next(day("2027-03-03")))
        assertEquals("the day itself", day("2027-03-16"), d.next(day("2027-03-16")))
        assertEquals(day("2027-04-27"), d.next(day("2027-04-20")))
        assertEquals(day("2027-04-27"), d.next(day("2027-04-27")))
        assertEquals(day("2027-05-11"), d.next(day("2027-04-28")))
    }

    @Test
    fun `every day and every week`() {
        assertEquals(day("2027-03-20"), date("2027-03-01", Repeat.DAILY).next(day("2027-03-20")))
        assertEquals("not before it starts", day("2027-03-01"), date("2027-03-01", Repeat.DAILY).next(day("2027-02-01")))
        val weekly = date("2027-03-01", Repeat.WEEKLY)
        assertEquals(day("2027-03-08"), weekly.next(day("2027-03-02")))
        assertEquals(day("2027-03-08"), weekly.next(day("2027-03-08")))
        assertEquals(day("2027-03-15"), weekly.next(day("2027-03-09")))
    }

    @Test
    fun `reminders, the next to ring first`() {
        fun reminder(title: String, on: String, time: String, repeat: Repeat = Repeat.NEVER) =
            date(on, repeat, title).copy(time = LocalTime.parse(time))
        val now = LocalDateTime.parse("2027-03-20T15:00")
        val all = listOf(
            reminder("Call the bank", "2027-03-20", "10:00"),
            reminder("Read", "2027-03-01", "23:00", Repeat.DAILY),
            reminder("Gym", "2027-03-01", "07:30", Repeat.DAILY),
            reminder("Pay rent", "2027-04-05", "10:00", Repeat.MONTHLY),
            reminder("Old one", "2027-03-10", "10:00"),
            date("2027-03-25", title = "A date, not a reminder"),
        )
        assertEquals(
            listOf(
                Triple("Read", "2027-03-20T23:00", false),
                Triple("Gym", "2027-03-21T07:30", false),
                Triple("Pay rent", "2027-04-05T10:00", false),
                // Rang this morning and doesn't come back: stays for today, after the rest.
                Triple("Call the bank", "2027-03-20T10:00", true),
            ),
            Dates.rings(all, now).map { Triple(it.date.title, it.at.toString(), it.rang) },
        )
        assertEquals(listOf("Old one"), Dates.past(all.filter { it.isReminder }, now.toLocalDate()).map { it.title })
    }

    @Test
    fun `how much time is left, in the unit that says something`() {
        assertEquals(
            listOf("" to "Today", "" to "Tomorrow", "2" to "days", "59" to "days", "2" to "months", "8" to "months", "12" to "months", "23" to "months", "2" to "years", "5" to "years"),
            listOf(0, 1, 2, 59, 60, 240, 365, 699, 700, 1826).map { Dates.timeLeft(it) },
        )
    }

    @Test
    fun `how a time reads`() {
        assertEquals(listOf("11:30 pm", "9:00 am", "12:05 am", "12:00 pm"), listOf("23:30", "09:00", "00:05", "12:00").map { Dates.clock(LocalTime.parse(it)) })
        assertEquals("1 day before · 11:30 pm", Dates.leadLine(Lead(1, LocalTime.of(23, 30))))
        assertEquals("On the day · 6:00 am", Dates.leadLine(Lead(0, LocalTime.of(6, 0))))
        assertEquals(listOf("Today", "Tomorrow", "Mon 22 Mar"), listOf(0L, 1L, 2L).map { Dates.dayWord(day("2027-03-20").plusDays(it), day("2027-03-20")) })
    }

    @Test
    fun `what a date asks for, and what a reminder does`() {
        val night = Lead(1, LocalTime.of(23, 30))
        val birthday = date("2027-06-21").copy(remindDays = listOf(30, 1), remindAt = listOf(night))
        assertEquals(listOf(Lead(30, ImportantDate.NINE), Lead(1, ImportantDate.NINE), night), birthday.leads())
        assertEquals("only its own time", listOf(Lead(0, LocalTime.of(16, 0))), birthday.copy(time = LocalTime.of(16, 0)).leads())
        assertEquals(
            listOf(Lead(2, LocalTime.of(8, 0)), night, Lead(0, LocalTime.of(6, 0))),
            Dates.normalLeads(listOf(night, Lead(0, LocalTime.of(6, 0)), Lead(-1, LocalTime.NOON), night, Lead(2, LocalTime.of(8, 0)))),
        )
    }

    @Test
    fun `every two years skips the year between`() {
        val d = date("2028-04-18", Repeat.TWO_YEARS)
        assertEquals(day("2028-04-18"), d.next(day("2027-01-01")))
        assertEquals(day("2030-04-18"), d.next(day("2028-04-19")))
        assertEquals(day("2030-04-18"), d.next(day("2029-06-01")))
        assertEquals(day("2030-04-18"), d.next(day("2030-04-18")))
        assertEquals(day("2032-04-18"), d.next(day("2030-04-19")))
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
            ImportantDate("c", "Read", day("2027-03-01"), repeat = Repeat.DAILY, remindDays = emptyList(), time = LocalTime.of(23, 0)),
            ImportantDate("d", "Mira's birthday", day("2020-06-21"), repeat = Repeat.YEARLY, remindAt = listOf(Lead(1, LocalTime.of(23, 30)))),
        )
        assertEquals(all, Dates.parse(Dates.write(all)))
        assertTrue("a plain date is written as it always was", "time" !in Dates.write(all.take(2)) && "remindAt" !in Dates.write(all.take(2)))
    }

    @Test
    fun `a time that can't be read leaves a date, and a bad timed reminder is dropped`() {
        val text = """[{"id":"a","title":"Kept","date":"2027-03-10","time":"late","remindAt":[{"days":1,"time":"23:30"},{"days":1,"time":"x"},7]}]"""
        val kept = Dates.parse(text)!!.single()
        assertNull(kept.time)
        assertEquals(listOf(Lead(1, LocalTime.of(23, 30))), kept.remindAt)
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
