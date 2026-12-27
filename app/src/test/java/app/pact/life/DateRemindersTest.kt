package app.pact.life

import app.pact.life.DateReminders.Reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class DateRemindersTest {
    private fun day(text: String) = LocalDate.parse(text)

    private fun at(text: String) = LocalDateTime.parse(text)

    private fun date(id: String, on: String, remind: List<Int>, repeat: Repeat = Repeat.NEVER) =
        ImportantDate(id = id, title = id, date = day(on), repeat = repeat, remindDays = remind)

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
        assertEquals(listOf("tax" to 0, "visa" to 0), DateReminders.toShow(passed).map { it.date.id to it.lead }.sortedBy { it.first })
    }

    @Test
    fun `missed while the phone was off, shown once, as the closest one`() {
        // Off from the 12th to the 19th: the week-before and day-before reminders both passed.
        val passed = DateReminders.passed(listOf(visa), emptySet(), at("2027-03-19T18:00"))
        assertEquals(listOf(7, 1), passed.map { it.lead })
        assertEquals(listOf(1), DateReminders.toShow(passed).map { it.lead })
        val shown = passed.map { it.key }.toSet()
        assertTrue("not again", DateReminders.passed(listOf(visa), shown, at("2027-03-19T19:00")).isEmpty())
        assertEquals("the day itself still comes", listOf(0), DateReminders.passed(listOf(visa), shown, at("2027-03-20T09:00")).map { it.lead })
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
        val filter = date("filter", "2026-11-08", listOf(0), Repeat.TWO_WEEKS)
        assertEquals("2027-01-03T09:00", DateReminders.next(listOf(filter), at("2026-12-27T15:00")).toString())
        assertEquals("2027-01-17T09:00", DateReminders.next(listOf(filter), at("2027-01-03T09:00")).toString())
    }

    @Test
    fun `what was shown is forgotten once the date is over`() {
        val keep = Reminder(visa, day("2027-03-20"), 1).key
        val old = Reminder(visa, day("2027-03-01"), 0).key
        assertEquals(setOf(keep), DateReminders.prune(setOf(keep, old, "not a key"), day("2027-03-20")))
    }

    @Test
    fun `the notification's first line`() {
        assertEquals(
            listOf("Visa · today", "Visa · tomorrow", "Visa · in 7 days"),
            listOf(0, 1, 7).map { DateReminders.headline("Visa", it) },
        )
    }
}
