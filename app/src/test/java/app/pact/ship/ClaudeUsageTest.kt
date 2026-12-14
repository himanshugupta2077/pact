package app.pact.ship

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeUsageTest {
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private val sample = """
        {"schema":1,"published_at":"2026-12-13T10:55:00Z","accounts":[
         {"name":"clw","label":"Work","read_at":"2026-12-13T10:40:00Z",
          "session":{"percent":5,"resets_at":"2026-12-13T13:00:00Z"},
          "week":{"percent":66,"resets_at":"2026-12-15T20:00:00Z"},
          "fable":{"percent":69,"resets_at":"2026-12-15T20:00:00Z"},
          "credits_used":2.91,"credits_limit":50},
         {"name":"clp","label":"Personal","read_at":"2026-12-13T10:40:00Z","session":{"percent":0},
          "week":{"percent":57,"resets_at":"2026-12-16T02:00:00Z"},"note":"Login idle. Run clp to update."}]}
    """.trimIndent()

    @Test
    fun readsBothAccounts() {
        val report = ClaudeUsage.parse(sample, 42L)
        assertEquals(ms("2026-12-13T10:55:00Z"), report.publishedAtMs)
        assertEquals(42L, report.fetchedAtMs)
        val (work, personal) = report.accounts
        assertEquals("Work", work.label)
        assertEquals("clw", work.name)
        assertEquals(ms("2026-12-13T10:40:00Z"), work.readAtMs)
        assertEquals(ClaudeWindow(5, ms("2026-12-13T13:00:00Z")), work.session)
        assertEquals(66, work.week!!.percent)
        assertEquals(69, work.fable!!.percent)
        assertEquals(2.91, work.creditsUsed!!, 0.0)
        assertEquals(50.0, work.creditsLimit!!, 0.0)
        assertNull(work.message)
        assertNull(work.note)
        assertEquals("Personal", personal.label)
        assertEquals(ClaudeWindow(0, null), personal.session)
        assertNull(personal.fable)
        assertNull(personal.creditsUsed)
        assertEquals("Login idle. Run clp to update.", personal.note)
    }

    @Test
    fun readsTheGraphsPoints() {
        // Minutes since 1970, then tenths of a percent; a limit the account does not have is null.
        val report = ClaudeUsage.parse(
            """{"schema":1,"accounts":[{"name":"clw","label":"Work","week":{"percent":68},
                "trend":[[29815432,174,682,700],[29815437,0,683,null],["bad"],[null,1,2,3]]}]}""",
            0L,
        )
        val trend = report.accounts.single().trend
        assertEquals(
            listOf(
                TrendPoint(29815432L * 60_000, 17.4, 68.2, 70.0),
                TrendPoint(29815437L * 60_000, 0.0, 68.3, null),
            ),
            trend,
        )
        // A Mac that has not been updated sends no points.
        assertTrue(ClaudeUsage.parse(sample, 0L).accounts.all { it.trend.isEmpty() })
    }

    @Test
    fun beforeTheMacsFirstSend() {
        val report = ClaudeUsage.parse("""{"schema":1,"accounts":[]}""", 0L)
        assertTrue(report.accounts.isEmpty())
        assertNull(report.publishedAtMs)
    }

    @Test
    fun messageInsteadOfLimits() {
        val report = ClaudeUsage.parse(
            """{"accounts":[{"name":"clw","label":"Work","message":"No login. Run clw and log in.","note":null,"week":null}]}""",
            0L,
        )
        val work = report.accounts.single()
        assertEquals("No login. Run clw and log in.", work.message)
        assertNull(work.note)
        assertNull(work.readAtMs)
        assertNull(work.session)
        assertNull(work.week)
        assertNull(work.fable)
    }

    @Test
    fun aWindowWithoutPercentIsMissing() {
        val report = ClaudeUsage.parse("""{"accounts":[{"name":"clw","session":{"resets_at":"2026-12-13T13:00:00Z"}}]}""", 0L)
        assertNull(report.accounts.single().session)
        assertEquals("clw", report.accounts.single().label)
    }

    @Test
    fun aPassedResetStartsAgainFromZero() {
        val end = ms("2026-12-13T13:00:00Z")
        val window = ClaudeWindow(40, end)
        assertEquals(window, window.current(end - 1))
        assertEquals(ClaudeWindow(0, null), window.current(end))
        assertEquals(ClaudeWindow(7, null), ClaudeWindow(7, null).current(end))
        val account = ClaudeUsage.parse(sample, 0L).accounts[0].current(ms("2026-12-14T00:00:00Z"))
        assertEquals(ClaudeWindow(0, null), account.session)
        assertEquals(66, account.week!!.percent)
    }
}
