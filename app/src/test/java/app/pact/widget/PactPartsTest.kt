package app.pact.widget

import app.pact.ship.MacNap
import app.pact.ship.MacRemote
import app.pact.ship.MacStatus
import app.pact.ship.steppedVolume
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PactPartsTest {
    private val zone = ZoneId.of("UTC")
    private val answered = """
        {"schema":1,"keys":true,"muted":false,"output":"MacBook Air Speakers","volume":0.875,"art_key":"ab12",
         "now":{"title":"Where Is My Mind?","artist":"Pixies","album":"Death to the Pixies","app":"Spotify","bundle":"com.spotify.client","playing":false}}
    """.trimIndent()

    @Test
    fun readsTheMacsAnswer() {
        val s = MacRemote.parse(answered, 7L)
        assertEquals(0.875f, s.volume!!, 0.0001f)
        assertFalse(s.muted)
        assertEquals("Where Is My Mind?", s.now!!.title)
        assertEquals("Spotify", s.now!!.app)
        assertEquals("ab12", s.artKey)
        val quiet = MacRemote.parse("""{"schema":1,"keys":false}""", 0L)
        assertNull(quiet.volume)
        assertNull(quiet.now)
        assertEquals("—", volumeLabel(quiet))
    }

    @Test
    fun volumeStepsLandOnSixteenths() {
        assertEquals(0.9375f, steppedVolume(0.875f, up = true), 0.0001f)
        assertEquals(0.8125f, steppedVolume(0.875f, up = false), 0.0001f)
        assertEquals(1f, steppedVolume(1f, up = true), 0.0001f)
        assertEquals(0f, steppedVolume(0.02f, up = false), 0.0001f)
        // An odd level from the Mac's slider snaps to the nearest step first.
        assertEquals(0.5625f, steppedVolume(0.5f + 0.01f, up = true), 0.0001f)
    }

    @Test
    fun partsGrowWithHeight() {
        assertEquals(setOf(PactPart.MEDIA, PactPart.VOLUME), pactParts(120f))
        assertTrue(PactPart.HEADER in pactParts(160f) && PactPart.STATS !in pactParts(160f))
        assertTrue(PactPart.STATS in pactParts(200f) && PactPart.GAUGES !in pactParts(200f))
        // His 4x3 widget is 241 dp tall; the gauges replace the stats line.
        assertTrue(PactPart.GAUGES in pactParts(241f) && PactPart.STATS !in pactParts(241f))
    }

    @Test
    fun mediaSaysWhenItIsOldOrUnreachable() {
        val s = MacRemote.parse(answered, 1_000_000L)
        val fresh = mediaText(s, configured = true, unreachable = false, nowMs = 1_030_000L, zone = zone)
        assertEquals("Pixies · Spotify", fresh.under.joinToString("") { it.text })
        assertFalse(fresh.grey)
        val old = mediaText(s, configured = true, unreachable = false, nowMs = 1_000_000L + REMOTE_OLD_MS + 1, zone = zone)
        assertTrue(old.grey)
        assertTrue(old.under.joinToString("") { it.text }.contains("as of"))
        val gone = mediaText(s, configured = true, unreachable = true, nowMs = 1_030_000L, zone = zone)
        assertTrue(gone.grey)
        assertTrue(gone.under.first().text.startsWith("Mac not reachable"))
        val noKeys = mediaText(s.copy(keys = false), configured = true, unreachable = false, nowMs = 1_030_000L, zone = zone)
        assertTrue(noKeys.under.first().text.contains("Accessibility"))
        assertEquals("Nothing playing", mediaText(s.copy(now = null), true, false, 1_030_000L, zone).title)
        assertEquals("Muted", volumeLabel(s.copy(muted = true)))
        assertEquals("88%", volumeLabel(s))
    }

    @Test
    fun headerShowsInternetAndBatteryOrLastHeard() {
        val sent = """{"schema":1,"name":"MacBook Air","published_at":"2026-12-20T13:31:30Z",
            "battery":{"percent":44,"state":"battery","minutes":200,"low_power":false},
            "network":{"online":true,"kind":"hotspot","name":"phone","rssi":-70}}"""
        val r = MacStatus.parse(sent, 0L)
        val at = Instant.parse("2026-12-20T13:31:30Z").toEpochMilli()
        val header = macHeader(r, at + 60_000, zone)
        assertEquals("● Hotspot", header.net.joinToString("") { it.text })
        assertEquals("44%", header.battery.joinToString("") { it.text })
        assertTrue(header.wifi)
        assertEquals(44, header.percent)
        assertEquals(listOf(emptyList<Piece>(), emptyList(), emptyList()), macStatColumns(r, at + 60_000))
        val old = macHeader(r, at + MAC_STALE_MS + 1, zone)
        assertTrue(old.battery.isEmpty() && !old.wifi)
        assertTrue(old.net.first().text.startsWith("last heard"))
        assertEquals("MacBook Air", macShortName("Himanshu’s MacBook Air"))
        assertEquals("MacBook Air", macShortName("MacBook Air"))
        assertEquals("Mac", macShortName(null))
    }

    @Test
    fun asleepSaysWhenItIsBack() {
        val nap = MacNap(0L, Instant.parse("2026-12-20T13:31:30Z").toEpochMilli())
        val now = Instant.parse("2026-12-20T13:01:30Z").toEpochMilli()
        assertEquals("Asleep", macHeader(null, now, zone, nap).net.joinToString("") { it.text })
        val media = mediaText(null, configured = true, unreachable = true, nowMs = now, zone = zone, nap = nap)
        assertTrue(media.grey)
        assertEquals("The Mac is asleep", media.title)
        assertEquals("Back at " + clockText(nap.wakeAtMs!!, now, zone), media.under.joinToString("") { it.text })
    }

    @Test
    fun gaugesReadLikeTheMacsSystemTile() {
        val at = Instant.parse("2026-12-20T13:31:30Z").toEpochMilli()
        fun sent(cpu: Int, used: Long, pressure: String, cpuTemp: Int, gpu: String) = MacStatus.parse(
            """{"schema":1,"published_at":"2026-12-20T13:31:30Z","cpu":{"percent":$cpu,"temp":$cpuTemp},$gpu
                "memory":{"used":$used,"total":34359738368,"pressure":"$pressure"}}""", 0L,
        )
        val calm = macGauges(sent(12, 26_285_199_852, "normal", 26, """"gpu":{"temp":27},"""), at + 1_000)
        // 76.5% rounds up, as on the Mac.
        assertEquals(listOf("12%", "77%", "26°", "27°"), calm.map { it.value })
        assertEquals(listOf("CPU load", "Memory 24 of 32 GB", "CPU temp", "GPU temp"), calm.map { "${it.title} ${it.detail}" })
        assertTrue(calm.all { it.level == 0 && !it.grey })
        val hot = macGauges(sent(91, 26_285_199_852, "warning", 96, """"gpu":{"temp":82},"""), at + 1_000)
        assertEquals(listOf(3, 2, 3, 2), hot.map { it.level })
        // A toolkit that doesn't send the GPU yet, and an old reading.
        val old = macGauges(sent(12, 26_285_199_852, "normal", 26, ""), at + MAC_STALE_MS + 1)
        assertEquals("–", old.last().value)
        assertTrue(old.all { it.grey })
        assertEquals(listOf("–", "–", "–", "–"), macGauges(null, at).map { it.value })
    }
}
