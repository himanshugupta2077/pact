package app.pact.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallerTest {
    @Test
    fun `a title that only says it is a call is not a name`() {
        for (title in listOf(null, " ", "WhatsApp", "Ongoing voice call", "Ongoing WhatsApp video call", "Ringing…")) assertNull(title, Caller.name(title, "WhatsApp"))
        assertEquals("Priya Sharma", Caller.name(" Priya Sharma ", "WhatsApp"))
    }

    @Test
    fun `the helper's answer may have no name`() {
        assertEquals(Pair("+15550100", "Priya, Work"), Caller.parse("caller +15550100\tPriya, Work"))
        assertEquals(Pair("+15550100", ""), Caller.parse("caller +15550100\t"))
        assertNull(Caller.parse("none"))
    }

    @Test
    fun `one person by number or by name`() {
        assertEquals(CallBook.keys("", "+91 555 010 0123"), CallBook.keys("", "05550100123"))
        assertEquals(listOf("t:5550100123", "n:priya"), CallBook.keys("Priya ", "+915550100123"))
        assertEquals(emptyList<String>(), CallBook.keys("", "121"))
    }

    @Test
    fun `a group with someone from work is a work call`() {
        val chosen = mapOf("n:priya" to "Work", "t:5550100123" to "Work", "n:papa" to "Family", "n:trip" to "Friends")
        fun of(who: String, number: String = "") = CallBook.sorted(who, number, "ACME", chosen::get)
        assertEquals("Work", of("Priya"))
        assertEquals("Work", of("Dev, Priya & 2 others"))
        assertEquals("Work", of("+1 555-010-0123 & 2 others"))
        assertEquals("Family", of("Papa"))
        assertEquals("Friends", of("Trip"))
        for (who in listOf("", "Dev", "Papa & 2 others", "Dev & 3 others", "Dev EX ACME", "Acmela")) assertEquals("", of(who))
        assertEquals("Work", of("Dev ACME"))
        assertEquals("Work", of("Dev Lead ACME, Papa & 2 others"))
        assertEquals("", CallBook.sorted("Dev", "", "") { null })
    }

    @Test
    fun `a file name starts with its stamp`() {
        assertEquals("2026-12-25-10-24-37", CallBook.stampOf("2026-12-25-10-24-37-WhatsApp.m4a"))
        assertNull(CallBook.stampOf("2026-13-25-10-24-37-WhatsApp.m4a"))
        assertNull(CallBook.stampOf("notes.m4a"))
    }
}
