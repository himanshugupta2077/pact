package app.pact.ship

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AllDevicesTest {
    private val sample = """
        {"schema":1,"day":"2026-12-06","screen_seconds":5700,"unsorted_seconds":300,
         "time_pass_class":"time-pass","time_pass_limit_seconds":2700,
         "classes":[{"id":"work","name":"Work","seconds":3600},{"id":"personal","name":"Personal","seconds":900},
                    {"id":"time-pass","name":"Time-pass","seconds":1200}],
         "devices":[{"id":"m","label":"Mac","seconds":4200,"updated_at":"2026-12-06T12:00:00+05:30","classes":{}},
                    {"id":"p","label":"Phone","seconds":1500,"updated_at":null,"classes":{}}],
         "top":[{"category":"app:rex","name":"Rex","class":"work","seconds":3600}],
         "week":[{"day":"2026-12-05","seconds":100,"classes":{}},{"day":"2026-12-06","seconds":5700,"classes":{}}]}
    """.trimIndent()

    @Test
    fun readsTheReceiverSummary() {
        val day = AllDevices.parse(sample, 42L)
        assertEquals("2026-12-06", day.day)
        assertEquals(5700.0, day.totalSeconds, 0.0)
        assertEquals(1200.0, day.timePassSeconds!!, 0.0)
        assertEquals(2700.0, day.timePassLimitSeconds, 0.0)
        assertEquals(listOf("Mac", "Phone"), day.devices.map { it.label })
        assertNull(day.devices[1].updatedAt)
        assertEquals("Rex", day.top[0].name)
        assertEquals(listOf("2026-12-05" to 100.0, "2026-12-06" to 5700.0), day.week)
        assertEquals(42L, day.fetchedAtMs)
    }

    @Test
    fun noTimePassWithoutThatClass() {
        val day = AllDevices.parse(sample.replace("\"time_pass_class\":\"time-pass\"", "\"time_pass_class\":null"), 0L)
        assertNull(day.timePassSeconds)
    }

    @Test
    fun shortDurations() {
        assertEquals("0m", shortDuration(30.0))
        assertEquals("45m", shortDuration(2700.0))
        assertEquals("1h", shortDuration(3600.0))
        assertEquals("6h 12m", shortDuration(22320.0))
    }
}

class LocalPhoneTest {
    private val cached = AllDevices.parse(
        """
        {"day":"2026-12-06","screen_seconds":5000,"time_pass_class":"time-pass","time_pass_limit_seconds":3600,
         "classes":[{"id":"work","name":"Work","seconds":3600},{"id":"personal","name":"Personal","seconds":400},
                    {"id":"time-pass","name":"Time-pass","seconds":1000}],
         "devices":[{"id":"mac","label":"Mac","seconds":4000,"classes":{"work":3600,"personal":400,"time-pass":0}},
                    {"id":"phone","label":"Phone","seconds":1000,"classes":{"work":0,"personal":0,"time-pass":1000}}],
         "category_classes":{"app:brawl-stars":"time-pass","whatsapp":"personal"}}
        """.trimIndent(),
        7L,
    )

    @Test
    fun replacesThePhoneWithLiveUsage() {
        val live = withLocalPhone(cached, "phone", mapOf("app:brawl-stars" to 1500.0, "whatsapp" to 600.0, "app:new" to 60.0), "2026-12-06")
        assertEquals(4000.0 + 2160.0, live.totalSeconds, 0.001)
        assertEquals(1500.0, live.timePassSeconds!!, 0.001)
        assertEquals(400.0 + 660.0, live.classes.first { it.id == "personal" }.seconds, 0.001)
        assertEquals(listOf("Mac", "Phone"), live.devices.map { it.label })
        assertEquals(7L, live.fetchedAtMs)
    }

    @Test
    fun anEarlierDayKeepsOnlyThePhone() {
        val live = withLocalPhone(cached, "phone", mapOf("whatsapp" to 120.0), "2026-12-07")
        assertEquals(listOf("Phone"), live.devices.map { it.label })
        assertEquals(120.0, live.totalSeconds, 0.001)
        assertEquals("2026-12-07", live.day)
    }

    @Test
    fun worksWithNothingCached() {
        val live = withLocalPhone(null, "phone", mapOf("whatsapp" to 120.0), "2026-12-07")
        assertEquals(120.0, live.classes.first { it.id == "personal" }.seconds, 0.001)
        assertEquals(0.0, live.timePassSeconds!!, 0.001)
    }
}

class BucketTest {
    @Test
    fun phoneBucketsAreLiveAndOthersCached() {
        val cached = AllDevices.parse(
            """
            {"day":"2026-12-06","time_pass_class":"time-pass","classes":[{"id":"personal","name":"Personal","seconds":0},{"id":"time-pass","name":"Time-pass","seconds":0}],
             "devices":[{"id":"mac","label":"Mac","seconds":600,"classes":{"personal":600},"buckets":{"business":600}},
                        {"id":"phone","label":"Phone","seconds":10,"classes":{},"buckets":{"gaming":10}}],
             "buckets":[{"id":"business","name":"Business","class":"personal","seconds":600},{"id":"gaming","name":"Games","class":"time-pass","seconds":10},
                        {"id":"personal","name":"Personal","class":"personal","seconds":0}],
             "category_classes":{"app:brawl-stars":"time-pass"},"category_buckets":{"app:brawl-stars":"gaming"}}
            """.trimIndent(),
            1L,
        )
        val live = withLocalPhone(cached, "phone", mapOf("app:brawl-stars" to 900.0, "app:unknown" to 120.0), "2026-12-06")
        val byId = live.buckets.associate { it.id to it.seconds }
        assertEquals(600.0, byId["business"]!!, 0.001)
        assertEquals(900.0, byId["gaming"]!!, 0.001)
        assertEquals(120.0, byId["personal"]!!, 0.001)
        assertEquals(listOf("Games"), live.topBuckets("time-pass").map { it.name })
    }
}
