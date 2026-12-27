package app.pact.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

class DateBookTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val changes = ArrayList<Set<String>>()

    private fun file() = File(folder.root, "life/dates.json")

    private fun book() = DateBook(file()) { changes += it }

    private fun date(id: String, title: String = id, on: String = "2027-03-20", source: String = "", note: String = "", remind: List<Int> = listOf(1)) =
        ImportantDate(id, title, LocalDate.parse(on), note = note, remindDays = remind, source = source)

    @Test
    fun `every change is on disk at once`() {
        val book = book()
        book.save(date("a", " Visa "))
        book.save(date("b"))
        book.save(date("a", "Visa appointment"))
        assertEquals(listOf("Visa appointment", "b"), book().dates.value.map { it.title })
        book.delete("b")
        assertEquals(listOf("a"), book().dates.value.map { it.id })
        assertEquals(listOf(setOf("a"), setOf("b"), setOf("a"), setOf("b")), changes.take(4))
    }

    @Test
    fun `saving the same again changes nothing`() {
        val book = book()
        book.save(date("a"))
        book.save(date("a"))
        book.delete("never there")
        assertEquals(1, changes.size)
    }

    @Test
    fun `an unreadable file is set aside, not written over`() {
        file().parentFile!!.mkdirs()
        file().writeText("half a fi")
        val book = book()
        assertTrue(book.dates.value.isEmpty())
        book.save(date("a"))
        val aside = file().parentFile!!.listFiles()!!.single { it.name.startsWith("dates.json.unreadable-") }
        assertEquals("half a fi", aside.readText())
    }

    @Test
    fun `after a reinstall the server's dates come back, and the phone's own stay`() {
        val book = book()
        book.save(date("new on the phone"))
        assertEquals(2, book.adopt(listOf(date("a"), date("b"), date("new on the phone", "the server's older copy"))))
        assertEquals(listOf("new on the phone", "a", "b"), book.dates.value.map { it.title })
        assertEquals(setOf("a", "b"), changes.last())
    }

    @Test
    fun `an import updates what came from the same place and keeps what I wrote`() {
        val book = book()
        book.save(date("mine", "Visa", source = "ticktick:1", note = "Carry photos", remind = listOf(14, 1)))
        val taken = book.merge(
            listOf(
                date("x1", "Visa appointment", on = "2027-04-02", source = "ticktick:1", note = "from the import", remind = listOf(0)),
                date("x2", "Tax filing", source = "ticktick:2", note = "from the import"),
            ),
        )
        assertEquals(2, taken)
        val visa = book.dates.value.first { it.source == "ticktick:1" }
        assertEquals(date("mine", "Visa appointment", on = "2027-04-02", source = "ticktick:1", note = "Carry photos", remind = listOf(14, 1)), visa)
        assertEquals("from the import", book.dates.value.first { it.source == "ticktick:2" }.note)
        assertEquals("the same import again takes nothing", 0, book.merge(listOf(date("x2", "Tax filing", source = "ticktick:2", note = "from the import"))))
    }

    @Test
    fun `an import can bring a reminder at a set time, beside the ones on the phone`() {
        val book = book()
        val morning = Lead(0, LocalTime.of(6, 0))
        val night = Lead(1, LocalTime.of(23, 30))
        book.save(date("mine", "Mira's birthday", source = "ticktick:1", remind = listOf(30, 1)).copy(remindAt = listOf(morning)))
        assertEquals(1, book.merge(listOf(date("x", "Mira's birthday", source = "ticktick:1", remind = listOf(0)).copy(remindAt = listOf(night)))))
        val kept = book.dates.value.single()
        assertEquals(listOf(30, 1), kept.remindDays)
        assertEquals(listOf(night, morning), kept.remindAt)
        assertEquals("again changes nothing", 0, book.merge(listOf(date("x", "Mira's birthday", source = "ticktick:1").copy(remindAt = listOf(night)))))
    }
}
