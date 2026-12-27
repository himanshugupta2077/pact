package app.pact.life

import app.pact.life.DateReminders.Reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class DateRemindersTest {
    private fun day(text: String) = LocalDate.parse(text)

    private fun at(text: String) = LocalDateTime.parse(text)

    private fun nine(days: Int) = Lead(days, ImportantDate.NINE)

    private fun date(id: String, on: String, remind: List<Int>, repeat: Repeat = Repeat.NEVER, timed: List<Lead> = emptyList()) =
        ImportantDate(id = id, title = id, date = day(on), repeat = repeat, remindDays = remind, remindAt = timed)

    private fun reminder(id: String, on: String, time: String, repeat: Repeat = Repeat.NEVER) =
        ImportantDate(id = id, title = id, date = day(on), repeat = repeat, remindDays = emptyList(), time = LocalTime.parse(time))

    private val visa = date("visa", "2027-03-20", listOf(7, 1, 0))

    @Test
    fun `nine in the morning, as many days ahead as asked`() {
        val all = DateReminders.all(listOf(visa), day("2027-03-01"))
        assertEquals(listOf("2027-03-13T09:00", "2027-03-19T09:00", "2027-03-20T09:00"), all.map { it.at.toString() })
        assertEquals("2027-03-13T09:00", DateReminders.next(listOf(visa), at("2027-03-01T12:00")).toString())
        assertEquals("the same morning, later", "2027-03-19T09:00", DateReminders.next(listOf(visa), at("2027-03-13T09:00")).toString())
        assertNull("nothing after the day itself", DateReminders.next(listOf(visa), at("2027-03-20T09:00")))
        assertNull(DateReminders.next(listOf(date("quiet", "2027-03-20", emptyList())), at("2027-03-01T12:00")))
    }

    @Test
    fun `two dates on one morning both come`() {
        val both = listOf(visa, date("tax", "2027-03-20", listOf(0)))
        val passed = DateReminders.passed(both, emptySet(), at("2027-03-20T09:00"))
        assertEquals(listOf("tax" to 0, "visa" to 0), DateReminders.toShow(passed).map { it.date.id to it.lead.days }.sortedBy { it.first })
    }

    @Test
    fun `missed while the phone was off, shown once, as the closest one`() {
        // Off from the 12th to the 19th: the week-before and day-before reminders both passed.
        val passed = DateReminders.passed(listOf(visa), emptySet(), at("2027-03-19T18:00"))
        assertEquals(listOf(7, 1), passed.map { it.lead.days })
        assertEquals(listOf(1), DateReminders.toShow(passed).map { it.lead.days })
        val shown = passed.map { it.key }.toSet()
        assertTrue("not again", DateReminders.passed(listOf(visa), shown, at("2027-03-19T19:00")).isEmpty())
        assertEquals("the day itself still comes", listOf(0), DateReminders.passed(listOf(visa), shown, at("2027-03-20T09:00")).map { it.lead.days })
    }

    @Test
    fun `nothing for a date that is over`() {
        assertTrue(DateReminders.passed(listOf(visa), emptySet(), at("2027-03-21T09:00")).isEmpty())
    }

    @Test
    fun `a yearly date is reminded each year, and a long lead reaches the time after next`() {
        val birthday = date("birthday", "2020-03-20", listOf(1), Repeat.YEARLY)
        assertEquals("2027-03-19T09:00", DateReminders.next(listOf(birthday), at("2027-01-01T00:00")).toString())
        assertEquals("2028-03-19T09:00", DateReminders.next(listOf(birthday), at("2027-03-19T09:00")).toString())
        // Rent on the 5th, reminded a month before: on the 5th, the reminder is for next month's.
        val rent = date("rent", "2027-01-05", listOf(30), Repeat.MONTHLY)
        val due = DateReminders.passed(listOf(rent), emptySet(), at("2027-03-06T09:00"))
        assertEquals(listOf(day("2027-04-05")), due.map { it.on })
        assertEquals("2027-04-05T09:00", DateReminders.next(listOf(rent), at("2027-03-06T09:00")).toString())
    }

    @Test
    fun `a fortnightly date is reminded every time`() {
        val filter = date("filter", "2027-03-02", listOf(0), Repeat.TWO_WEEKS)
        assertEquals("2027-04-27T09:00", DateReminders.next(listOf(filter), at("2027-04-20T15:00")).toString())
        assertEquals("2027-05-11T09:00", DateReminders.next(listOf(filter), at("2027-04-27T09:00")).toString())
    }

    @Test
    fun `a date can also ask for the night before, at its own time`() {
        val birthday = date("birthday", "2020-06-21", listOf(1), Repeat.YEARLY, timed = listOf(Lead(1, LocalTime.of(23, 30))))
        assertEquals("2027-06-20T09:00", DateReminders.next(listOf(birthday), at("2027-06-01T00:00")).toString())
        assertEquals("2027-06-20T23:30", DateReminders.next(listOf(birthday), at("2027-06-20T09:00")).toString())
        val night = DateReminders.passed(listOf(birthday), emptySet(), at("2027-06-20T23:30"))
        assertEquals("both passed, the late one is shown", listOf("23:30"), DateReminders.toShow(night).map { it.lead.time.toString() })
        // Off all night: it still comes in the morning, because the day itself isn't over.
        assertEquals(listOf("23:30"), DateReminders.toShow(DateReminders.passed(listOf(birthday), emptySet(), at("2027-06-21T08:00"))).map { it.lead.time.toString() })
        assertTrue(DateReminders.passed(listOf(birthday), emptySet(), at("2027-06-22T08:00")).isEmpty())
    }

    @Test
    fun `a reminder rings at its time and only then`() {
        val call = reminder("call", "2027-03-20", "16:00")
        assertEquals("2027-03-20T16:00", DateReminders.next(listOf(call), at("2027-03-20T09:00")).toString())
        assertTrue("not at nine", DateReminders.passed(listOf(call), emptySet(), at("2027-03-20T09:00")).isEmpty())
        assertEquals(listOf("16:00"), DateReminders.passed(listOf(call), emptySet(), at("2027-03-20T16:00")).map { it.lead.time.toString() })
        assertNull(DateReminders.next(listOf(call), at("2027-03-20T16:00")))
    }

    @Test
    fun `a daily reminder rings every day`() {
        val read = reminder("read", "2027-03-01", "23:00", Repeat.DAILY)
        assertEquals("2027-03-20T23:00", DateReminders.next(listOf(read), at("2027-03-20T09:00")).toString())
        assertEquals("2027-03-21T23:00", DateReminders.next(listOf(read), at("2027-03-20T23:00")).toString())
        assertEquals("2027-03-21T23:00", DateReminders.next(listOf(read), at("2027-03-21T00:30")).toString())
        val weekly = reminder("bins", "2027-03-01", "07:00", Repeat.WEEKLY)
        assertEquals("2027-03-22T07:00", DateReminders.next(listOf(weekly), at("2027-03-15T07:00")).toString())
    }

    @Test
    fun `a reminder missed overnight shows in the morning, once, and not a day late`() {
        val wish = reminder("wish", "2027-03-20", "23:30")
        val morning = DateReminders.passed(listOf(wish), emptySet(), at("2027-03-21T08:00"))
        assertEquals(listOf(day("2027-03-20")), morning.map { it.on })
        assertEquals("Sat 20 Mar · 11:30 pm", DateReminders.firstLine(morning.single(), day("2027-03-21")))
        assertTrue("twelve hours on it is too late", DateReminders.passed(listOf(wish), emptySet(), at("2027-03-21T11:30")).isEmpty())
        // Shown at 11:30 pm; midnight passes; it must not come again.
        val shown = DateReminders.prune(setOf(Reminder(wish, day("2027-03-20"), Lead(0, LocalTime.of(23, 30))).key), day("2027-03-21"))
        assertTrue(DateReminders.passed(listOf(wish), shown, at("2027-03-21T00:05")).isEmpty())
    }

    @Test
    fun `what was shown is forgotten once the day after is over`() {
        val keep = Reminder(visa, day("2027-03-20"), nine(1)).key
        val yesterday = Reminder(visa, day("2027-03-19"), nine(0)).key
        val old = Reminder(visa, day("2027-03-01"), nine(0)).key
        assertEquals(setOf(keep, yesterday), DateReminders.prune(setOf(keep, yesterday, old, "not a key"), day("2027-03-20")))
    }

    @Test
    fun `the notification's lines`() {
        assertEquals(
            listOf("Visa · today", "Visa · tomorrow", "Visa · in 7 days"),
            listOf(0, 1, 7).map { DateReminders.headline("Visa", it) },
        )
        assertEquals("Sat 20 Mar", DateReminders.firstLine(Reminder(visa, day("2027-03-20"), nine(7)), day("2027-03-13")))
        val call = reminder("call", "2027-03-20", "16:00")
        assertEquals("4:00 pm", DateReminders.firstLine(Reminder(call, day("2027-03-20"), Lead(0, LocalTime.of(16, 0))), day("2027-03-20")))
    }
}
