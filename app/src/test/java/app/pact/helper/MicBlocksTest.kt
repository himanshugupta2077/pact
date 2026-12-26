package app.pact.helper

import org.junit.Assert.assertEquals
import org.junit.Test

class MicBlocksTest {
    private fun blocks(vararg looks: Pair<Long, String?>) = MicBlocks().apply { looks.forEach { add(it.first, it.second) } }.summary()

    @Test
    fun `a mic that works says nothing`() = assertEquals("", blocks(1L to null, 2L to null, 90L to null))

    @Test
    fun `a stretch runs from the last good second to the last bad one`() =
        assertEquals("18-189 blocked", blocks(*(1L..18L).map { it to null }.toTypedArray(), *(19L..189L).map { it to "blocked" }.toTypedArray(), 190L to null))

    @Test
    fun `short gaps are left out and a change of reason starts a new stretch`() =
        assertEquals(
            "10-20 silent, 20-40 blocked",
            blocks(*(0L..3L).map { it to "silent" }.toTypedArray(), 10L to null, *(11L..20L).map { it to "silent" }.toTypedArray(), *(21L..40L).map { it to "blocked" }.toTypedArray()),
        )
}
