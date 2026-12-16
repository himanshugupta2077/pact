package app.pact.outbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxModelsTest {
    private val now = 1_800_000_000_000L
    private val nowS = now / 1000.0

    private val payload = """
        {
          "items": [
            {"id": "aaaaaaaaaaa1", "created": ${nowS - 7200}, "updated": ${nowS - 3600}, "channel": "slack",
             "to_name": "Ana K", "about": "the audit date", "their_message": "When is it?",
             "draft": "Next Tuesday.", "final": null, "status": "pending", "can_send": true,
             "category": "Audits", "task": "Prep the audit", "people": ["Ana K"], "told": ["shorter"]},
            {"id": "aaaaaaaaaaa2", "created": ${nowS - 600}, "channel": "email", "to_name": "Bo L",
             "about": "laptops", "draft": "Hi Bo,", "status": "pending", "stale": "Bo answered in Slack",
             "category": "Devices", "people": ["Bo L"]},
            {"id": "aaaaaaaaaaa3", "created": ${nowS - 900}, "channel": "slack", "to_name": "Ana K + Bo L",
             "about": "the plan", "draft": "Both of you", "status": "pending", "category": "Audits",
             "people": ["Bo L", "Ana K"]},
            {"id": "aaaaaaaaaaa4", "created": ${nowS - 900}, "channel": "teams", "to_name": "Bo L and Ana K",
             "about": "follow-up", "draft": "Again", "status": "pending", "category": "Audits",
             "people": ["ana k", "bo l"]},
            {"id": "aaaaaaaaaaa5", "created": ${nowS - 86400 * 2}, "updated": ${nowS - 86400}, "sent_at": ${nowS - 86400},
             "channel": "slack", "to_name": "Ana K", "draft": "Done", "final": "Done!", "edited": true, "status": "sent",
             "origin": "seed", "file": "/some/dir/notes.md"},
            {"id": "aaaaaaaaaaa6", "channel": "email", "to_name": "Bo L", "draft": "No", "status": "dismissed",
             "updated": ${nowS - 60}},
            {"no_id": true}
          ],
          "stats": {"sent": 12, "edited": 5, "lessons_at": ${nowS - 3 * 3600}, "watcher_at": null},
          "live": {"working": "aaaaaaaaaaa1", "answers": {"aaaaaaaaaaa2": "Still needed."}, "problems": {}}
        }
    """.trimIndent()

    private val state = OutboxState.parse(payload)

    @Test
    fun parsesState() {
        assertEquals(6, state.items.size)
        val ana = state.items[0]
        assertEquals("Ana K", ana.who)
        assertEquals("the audit date", ana.about)
        assertEquals("When is it?", ana.theirMessage)
        assertNull(ana.final)
        assertEquals("Next Tuesday.", ana.text)
        assertTrue(ana.canSend)
        assertEquals(listOf("shorter"), ana.told)
        assertEquals("Slack", ana.channelName)
        assertEquals(12, state.stats.sent)
        assertEquals(5, state.stats.edited)
        assertNull(state.stats.watcherAt)
        assertEquals("aaaaaaaaaaa1", state.live.working)
        assertEquals("Still needed.", state.live.answers["aaaaaaaaaaa2"])
        assertTrue(state.live.problems.isEmpty())
        val sent = state.items[4]
        assertEquals("Done!", sent.text)
        assertTrue(sent.edited)
        assertFalse(sent.pending)
    }

    @Test
    fun staleDraftsComeFirst() {
        assertEquals(listOf("aaaaaaaaaaa2", "aaaaaaaaaaa1", "aaaaaaaaaaa3", "aaaaaaaaaaa4"), state.pending.map { it.id })
    }

    @Test
    fun samePeopleInAnyOrderShareARow() {
        assertEquals(state.items[2].personKey, state.items[3].personKey)
        assertEquals("ana k+bo l", state.items[2].personKey)
        val groups = state.groups(OutboxTab.REVIEW, null)
        // Bo has a may-not-be-needed draft, so Bo comes first.
        assertEquals(listOf("bo l", "ana k", "ana k+bo l"), groups.map { it.id })
        val pair = groups[2]
        assertEquals(2, pair.drafts.size)
        assertEquals("Slack · Teams", pair.channels)
        assertEquals("Slack · Teams · the plan; follow-up", pair.subtitle)
        assertTrue(groups[0].stale)
        assertEquals("Email · laptops", groups[0].subtitle)
    }

    @Test
    fun noPeopleFallsBackToTheName() {
        assertEquals("bo l", Draft(id = "x", toName = "Bo L").personKey)
        assertEquals("unknown", Draft(id = "x").personKey)
    }

    @Test
    fun tabsAndTags() {
        assertEquals(listOf("aaaaaaaaaaa5"), state.inTab(OutboxTab.SENT).map { it.id })
        assertEquals(listOf("aaaaaaaaaaa6"), state.inTab(OutboxTab.DROPPED).map { it.id })
        assertEquals("Email · dropped", state.groups(OutboxTab.DROPPED, null).single().subtitle)
        val ana = Tag(Tag.Kind.PERSON, "ana k")
        assertEquals(listOf("ana k", "ana k+bo l"), state.groups(OutboxTab.REVIEW, ana).map { it.id })
        val audits = Tag(Tag.Kind.CATEGORY, "audits")
        assertEquals(3, state.groups(OutboxTab.REVIEW, audits).sumOf { it.drafts.size })
    }

    @Test
    fun categoriesMostDraftsFirst() {
        assertEquals(listOf("Audits" to 3, "Devices" to 1), state.categories(OutboxTab.REVIEW))
        assertTrue(state.categories(OutboxTab.SENT).isEmpty())
    }

    @Test
    fun chatRunsGroupBySenderWithinAnHour() {
        val lines = listOf(
            ChatLine(me = false, ts = 1000.0, text = "a"),
            ChatLine(me = false, ts = 1100.0, text = "b"),
            ChatLine(me = true, ts = 1200.0, text = "c"),
            ChatLine(me = true, ts = 1200.0 + 3600, text = "d"),
            ChatLine(me = false, ts = 9000.0, text = "e", name = "Bo L"),
            ChatLine(me = false, ts = 9001.0, text = "f"),
        )
        val runs = ChatRun.group(lines, "Ana K")
        assertEquals(listOf("Ana K", "You", "You", "Bo L", "Ana K"), runs.map { it.name })
        assertEquals(listOf(2, 1, 1, 1, 1), runs.map { it.lines.size })
        assertEquals(1000.0, runs[0].ts, 0.0)
    }

    @Test
    fun agoIsShort() {
        assertEquals("", ago(null, now))
        assertEquals("1m", ago(nowS - 5, now))
        assertEquals("1m", ago(nowS + 60, now))
        assertEquals("59m", ago(nowS - 3599, now))
        assertEquals("1h", ago(nowS - 3600, now))
        assertEquals("23h", ago(nowS - 86399, now))
        assertEquals("2d", ago(nowS - 2 * 86400, now))
    }

    @Test
    fun metaLine() {
        assertEquals("drafted 2h ago", state.items[0].meta(now))
        assertEquals("drafted 2d ago · sent 1d ago · from the unsent list · notes.md", state.items[4].meta(now))
        assertEquals("dropped 1m ago", state.items[5].meta(now))
    }

    @Test
    fun footerAndWatcher() {
        assertEquals("12 sent · 5 edited · lessons 3h ago", state.stats.line(now))
        assertTrue(state.stats.watcherDown(now))
        assertFalse(OutboxStats(watcherAt = nowS - 599).watcherDown(now))
        assertTrue(OutboxStats(watcherAt = nowS - 601).watcherDown(now))
        assertEquals(
            "Message watcher stopped 10m ago: drafts and tasks aren't being kept current",
            OutboxStats(watcherAt = nowS - 601).watcherLine(now),
        )
        assertEquals("0 sent · 0 edited", OutboxStats().line(now))
    }

    @Test
    fun latestPerTab() {
        val g = state.groups(OutboxTab.REVIEW, null).first { it.id == "ana k" }
        assertEquals(nowS - 7200, g.latest(OutboxTab.REVIEW)!!, 0.001)
        val sent = state.groups(OutboxTab.SENT, null).single()
        assertEquals(nowS - 86400, sent.latest(OutboxTab.SENT)!!, 0.001)
    }

    @Test
    fun longChatMessages() {
        assertFalse(chatIsLong("short"))
        assertTrue(chatIsLong("x".repeat(601)))
        assertFalse(chatIsLong((1..9).joinToString("\n")))
        assertTrue(chatIsLong((1..10).joinToString("\n")))
    }

    @Test
    fun parsesPreview() {
        val lines = OutboxState.chat("""{"messages":[{"me":false,"ts":1.5,"name":"Ana K","text":"hi"},{"me":true,"ts":2,"text":"yo"},{"me":true}]}""")
        assertEquals(2, lines.size)
        assertEquals("Ana K", lines[0].name)
        assertTrue(lines[1].me)
        assertNull(lines[1].name)
    }
}
