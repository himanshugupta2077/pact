package app.pact.calls

import app.pact.calls.NotRecorded.Entry
import app.pact.calls.NotRecorded.covers
import app.pact.ui.modules.Shelf
import app.pact.ui.modules.found
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotRecordedTest {
    private val list = listOf(Entry("Priya", listOf("+91 55501 00123"), since = 1_000_500), Entry("Sunday Football", since = 0))

    private fun on(vararg names: String, number: String = "", at: Long = 2_000_000) = covers(list, at, names.toList(), number)

    @Test
    fun `by the whole name or the number, never part of a name`() {
        assertTrue(on("priya "))
        assertTrue(on("Someone", number = "055501 00123"))
        assertTrue("a number shown as the name", on("+91 55501 00123"))
        for (other in listOf("Priya's Office", "Priya Sharma", "", "+91 55501 00124")) assertFalse(other, on(other))
    }

    @Test
    fun `a group by its name, or by someone it names`() {
        for (title in listOf("Sunday Football", "Priya, Dev", "Dev & Priya", "Dev, Priya & 2 others", "Priya and 3 others", "Priya +2")) assertTrue(title, on(title))
        assertTrue("named in the second line", on("Trip", "Dev, Priya"))
        assertFalse(on("Dev & 2 others"))
    }

    @Test
    fun `only calls from when they were added`() {
        assertFalse(on("Priya", at = 999_000))
        // The call's own time has no milliseconds.
        assertTrue(on("Priya", at = 1_000_000))
        assertFalse(covers(emptyList(), 0, listOf("Priya"), ""))
    }

    @Test
    fun `the list survives being saved`() {
        assertEquals(list, NotRecorded.parse(NotRecorded.write(list)))
        assertEquals(emptyList<Entry>(), NotRecorded.parse("nonsense"))
    }

    @Test
    fun `what a call notification says`() {
        val one = Caller.seen(listOf(null, "Priya", "Ongoing voice call"), "WhatsApp")!!
        assertEquals("Priya", one.who)
        assertFalse(one.group)
        val group = Caller.seen(listOf(null, "Trip", "Ongoing group voice call · Dev, Priya"), "WhatsApp")!!
        assertEquals("Trip", group.who)
        assertTrue(group.group)
        assertTrue(Caller.seen(listOf(null, "Dev & 2 others", null), "WhatsApp")!!.group)
        assertNull(Caller.seen(listOf(null, "Ongoing voice call", "WhatsApp"), "WhatsApp"))
        assertFalse("a foreign number is not a group", Caller.seen(listOf(null, "+91 55501 00123"), "WhatsApp")!!.group)
    }

    @Test
    fun `no name gets in the log`() {
        assertEquals("x, x & 2 others", Caller.shape("Priya, Dev & 2 others"))
        assertEquals("Ongoing group voice call · x x", Caller.shape("Ongoing group voice call · Priya Dev"))
        assertEquals("none", Caller.shape(null))
    }

    @Test
    fun `filters and search`() {
        val call = CallBook.Call("2026-12-25-10-24-37", app = "WhatsApp", who = "Priya", category = "Friends", comment = "about the trip")
        assertEquals(listOf(Shelf.ALL, Shelf.FRIENDS), Shelf.entries.filter { it.holds(call) })
        assertEquals(listOf(Shelf.ALL, Shelf.GROUPS, Shelf.UNSORTED), Shelf.entries.filter { it.holds(call.copy(category = "", group = true)) })
        for (words in listOf("", "pri", "TRIP", "whats")) assertTrue(words, found(call, words))
        assertFalse(found(call, "dev"))
    }

    @Test
    fun `a group or a nameless call waits for you, a work call does not`() {
        val call = CallBook.Call("2026-12-25-10-24-37", app = "WhatsApp", who = "Trip", group = true)
        assertTrue(CallBook.held(call))
        assertTrue(CallBook.held(call.copy(who = "", group = false)))
        for (other in listOf(call.copy(group = false), call.copy(category = "Friends"), call.copy(sent = true), call.copy(app = "Teams"), call.copy(app = "Phone"))) assertFalse(CallBook.held(other))
    }

    @Test
    fun `both sides in one channel, held at full scale`() {
        assertArrayEquals(shortArrayOf(3, Short.MAX_VALUE, Short.MIN_VALUE), both(shortArrayOf(1, 2, 30_000, 30_000, -30_000, -30_000), 2))
    }
}
