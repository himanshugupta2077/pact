package app.pact.widget

import app.pact.ship.MacBattery
import app.pact.ship.MacNetwork
import app.pact.ship.MacStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacCardTest {
    private val sent = """
        {"schema":1,"name":"MacBook Air","published_at":"2026-12-20T13:31:30Z",
         "battery":{"percent":44,"state":"plugged","low_power":false,"health":99,"cycles":77},
         "network":{"online":true,"kind":"hotspot","name":"phone","rssi":-70},
         "memory":{"used":27965816832,"total":34359738368,"pressure":"warning"},
         "cpu":{"percent":32,"temp":52},
         "disk":{"free":519183033975,"total":994610155520}}
    """.trimIndent()

    private fun battery(percent: Int, state: String, minutes: Int? = null) =
        MacBattery(percent, state, minutes, health = null, cycles = null, lowPower = false)

    @Test
    fun readsWhatTheMacSent() {
        val r = MacStatus.parse(sent, 5L)
        assertEquals("MacBook Air", r.name)
        assertEquals(java.time.Instant.parse("2026-12-20T13:31:30Z").toEpochMilli(), r.publishedAtMs)
        assertEquals(44, r.battery!!.percent)
        assertNull(r.battery!!.minutes)
        assertEquals("hotspot", r.network!!.kind)
        assertEquals(34359738368L, r.memory!!.total)
        assertEquals(52, r.cpu!!.temp)
        assertEquals(519183033975L, r.disk!!.free)
        assertFalse(r.sleeping)
        // Before the Mac's first send the receiver returns only the schema.
        assertNull(MacStatus.parse("""{"schema":1}""", 0L).publishedAtMs)
    }

    @Test
    fun anOldReadingIsStale() {
        val r = MacStatus.parse(sent, 0L)
        val at = r.publishedAtMs!!
        assertFalse(macStale(r, at + 11 * 60_000L))
        assertTrue(macStale(r, at + 13 * 60_000L))
        assertTrue(macStale(r.copy(sleeping = true), at))
        assertTrue(macStale(r.copy(publishedAtMs = null), at))
    }

    @Test
    fun aHeldChargeIsCalmAndOnlyBatteryUseIsColoured() {
        assertEquals(0, batteryLevel(battery(44, "plugged")))
        assertEquals(-1, batteryLevel(battery(44, "charging")))
        assertEquals(0, batteryLevel(battery(40, "battery")))
        assertEquals(1, batteryLevel(battery(39, "battery")))
        assertEquals(2, batteryLevel(battery(19, "battery")))
        assertEquals(3, batteryLevel(battery(9, "battery")))
    }

    @Test
    fun theBatteryLineSaysWhatIsHappening() {
        assertEquals("On battery · 3h 25m left", batteryStateText(battery(44, "battery", 205)))
        assertEquals("On battery", batteryStateText(battery(44, "battery", 205), short = true))
        assertEquals("Charging · 45m to full", batteryStateText(battery(80, "charging", 45)))
        assertEquals("Plugged in · not charging", batteryStateText(battery(44, "plugged")))
        assertEquals("Plugged in · full", batteryStateText(battery(100, "plugged")))
        assertEquals("Health 99% · 77 cycles", batteryDetailText(MacBattery(44, "battery", null, 99, 77, false)))
        assertEquals("Low Power · Health 99%", batteryDetailText(MacBattery(44, "battery", null, 99, null, true)))
        assertNull(batteryDetailText(battery(44, "battery")))
    }

    @Test
    fun theOtherRows() {
        assertEquals("Phone hotspot", networkName(MacNetwork(true, "hotspot", "nothing2", -50)))
        assertEquals("Airtel", networkName(MacNetwork(true, "wifi", "Airtel", -50)))
        assertEquals("Wi-Fi", networkName(MacNetwork(true, "wifi", null, -50)))
        assertEquals(1, networkLevel(MacNetwork(true, "wifi", null, -75)))
        assertEquals(0, networkLevel(MacNetwork(true, "wired", null, null)))
        assertEquals(3, networkLevel(MacNetwork(false, "wifi", null, -50)))
        assertEquals("26 of 32 GB", memoryText(27965816832L, 34359738368L))
        assertEquals("519 GB", diskText(519183033975L))
        assertEquals(2, diskLevel(15_000_000_000L))
        assertEquals(3, cpuLevel(50, 96))
        assertEquals(2, cpuLevel(92, 60))
        assertEquals(0, cpuLevel(32, 52))
    }
}
