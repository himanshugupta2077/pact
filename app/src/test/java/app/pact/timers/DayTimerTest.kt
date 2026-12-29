package app.pact.timers

import app.pact.ship.AllDevices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DayTimerTest {
    private val day = "2026-03-05"

    private fun server(macAt: String = "2026-03-05T12:00:00+05:30", on: String = day) = AllDevices.parse(
        """
        {"day":"$on","screen_seconds":0,"classes":[{"id":"work","name":"Work","seconds":0},{"id":"personal","name":"Personal","seconds":0}],
         "devices":[
           {"id":"mac","label":"Mac","seconds":900,"updated_at":"$macAt","buckets":{"work-build":600,"business":200,"communication":50,"other":100}},
           {"id":"phone","label":"Phone","seconds":999,"updated_at":"$macAt","buckets":{"gaming":999}},
           {"id":"tab","label":"Tablet","seconds":30,"updated_at":"$macAt","buckets":{"entertainment":30}}],
         "buckets":[{"id":"work-build","name":"Engineering","class":"work","seconds":0},{"id":"business","name":"Business","class":"personal","seconds":0},
           {"id":"communication","name":"People","class":"personal","seconds":0},{"id":"other","name":"Mixed","class":"personal","seconds":0},
           {"id":"gaming","name":"Games","class":"time-pass","seconds":0},{"id":"entertainment","name":"Video","class":"time-pass","seconds":0},
           {"id":"work","name":"Work","class":"work","seconds":0},{"id":"personal","name":"Personal","class":"personal","seconds":0}],
         "category_buckets":{"app:chat":"work-build","whatsapp":"communication","youtube":"entertainment","app:notes":"business","app:mail":"work"}}
        """.trimIndent(),
        1L,
    )

    // 12:00:00+05:30 that day.
    private val noon = java.time.OffsetDateTime.parse("2026-03-05T12:00:00+05:30").toEpochSecond()

    private fun mac(at: Long, on: String = day, seconds: Boolean = true) = MacTimers.parse(
        """
        {"schema":1,"day":"$on","at":$at,"device_id":"mac","timers":[
          {"id":"work","name":"Acme","badge":"AC","limit_minutes":240${if (seconds) ",\"seconds\":700" else ""}},
          {"id":"business","name":"Side","badge":"SD","limit_minutes":90${if (seconds) ",\"seconds\":210" else ""}},
          {"id":"other","name":"Other","badge":"OTH","limit_minutes":30${if (seconds) ",\"seconds\":110" else ""}}]}
        """.trimIndent(),
    )

    private val phone = mapOf("app:chat" to 10.0, "whatsapp" to 500.0, "youtube" to 20.0, "app:notes" to 5.0, "app:mail" to 1.0, "app:new" to 2.0)

    private fun used(server: app.pact.ship.AllDevicesDay?, mac: MacTimers?) = timerSeconds(day, phone, "phone", server, mac)

    private fun assertUsed(work: Double, business: Double, other: Double, got: Map<DayTimer, Double>) =
        assertEquals(mapOf(DayTimer.WORK to work, DayTimer.BUSINESS to business, DayTimer.OTHER to other), got)

    @Test
    fun theServersCopyCountsEachDeviceOnceAndThePhoneLive() {
        assertUsed(611.0, 205.0, 152.0, used(server(), null))
    }

    @Test
    fun aNewerMacReadingReplacesTheServersMac() {
        assertUsed(711.0, 215.0, 162.0, used(server(), mac(noon + 60)))
        assertUsed(711.0, 215.0, 162.0, used(server(), mac(noon)))
    }

    @Test
    fun anOlderMacReadingIsLeftOut() {
        assertUsed(611.0, 205.0, 152.0, used(server(), mac(noon - 60)))
    }

    @Test
    fun yesterdayNeverCountsButStillSorts() {
        assertUsed(11.0, 5.0, 22.0, used(server(on = "2026-03-04"), mac(noon + 60, on = "2026-03-04")))
        assertUsed(711.0, 215.0, 132.0, used(server(on = "2026-03-04"), mac(noon + 60)))
    }

    @Test
    fun aMacWithoutAReadingGivesOnlyItsLimits() {
        val answer = mac(noon + 60, seconds = false)
        assertNull(answer.seconds)
        assertUsed(611.0, 205.0, 152.0, used(server(), answer))
        assertEquals(listOf(240 * 60, 90 * 60, 30 * 60), timerLines(emptyMap(), answer, null).map { it.limitS })
    }

    @Test
    fun nothingKnownYetCountsThePhoneAsOther() {
        assertUsed(0.0, 0.0, 538.0, used(null, null))
        assertEquals(listOf("Work", "Business", "Other"), timerLines(emptyMap(), null, null).map { it.name })
    }

    private fun lines(work: Double, business: Double, other: Double, running: DayTimer?) =
        timerLines(mapOf(DayTimer.WORK to work, DayTimer.BUSINESS to business, DayTimer.OTHER to other), null, running)

    @Test
    fun theRunningTimerCountsDownWithSeconds() {
        val card = timerCard(lines(2850.5, 60.0, 2520.0, DayTimer.WORK), DayTimer.OTHER)
        assertEquals("Work · 2h 12m left", card.title)
        assertEquals("Business 1h 59m left · Other 12m over", card.text)
        assertEquals("2:12", card.chip)
        assertEquals(7_949_500L, card.countdownMs)
        assertEquals(true, card.running)
    }

    @Test
    fun otherNeverShowsSeconds() {
        val card = timerCard(lines(0.0, 0.0, 600.0, DayTimer.OTHER), DayTimer.WORK)
        assertEquals("Other · 20m left", card.title)
        assertEquals("0:20", card.chip)
        assertNull(card.countdownMs)
    }

    @Test
    fun pastTheLimitItSaysSo() {
        val card = timerCard(lines(10800.0 + 750, 0.0, 0.0, DayTimer.WORK), DayTimer.WORK)
        assertEquals("Work · 12m over", card.title)
        assertEquals("+0:12", card.chip)
        assertNull(card.countdownMs)
        assertEquals(TimerStage.RED, card.stage)
        assertEquals(180, card.usedMinutes)
    }

    @Test
    fun withNothingRunningTheLastOneShowsPaused() {
        val card = timerCard(lines(0.0, 3600.0, 0.0, null), DayTimer.BUSINESS)
        assertEquals("Paused · Business 1h left", card.title)
        assertEquals("1:00", card.chip)
        assertEquals(false, card.running)
        assertNull(card.countdownMs)
    }

    @Test
    fun wordsAroundTheLimit() {
        assertEquals("under 1m left", timerWords(59))
        assertEquals("1m left", timerWords(60))
        assertEquals("used up", timerWords(0))
        assertEquals("used up", timerWords(-59))
        assertEquals("1h 1m over", timerWords(-3660))
        assertEquals("+0:00", timerClock(0))
        assertEquals("0:00", timerClock(59))
    }

    @Test
    fun stagesFollowTheMac() {
        fun stage(leftMinutes: Int) = TimerStage.of((180 - leftMinutes) * 60.0, 180 * 60)
        assertEquals(TimerStage.GREEN, stage(91))
        assertEquals(TimerStage.YELLOW, stage(90))
        assertEquals(TimerStage.ORANGE, stage(45))
        assertEquals(TimerStage.RED, stage(22))
    }

    @Test
    fun theNextRedrawIsWhenTheMinutesChange() {
        val line = lines(2850.5, 0.0, 0.0, DayTimer.WORK).first()
        // 7950 s left as shown: 2h 12m until 7919, which is 30.5 s away.
        assertEquals(30_550L, msToNextMinute(line))
        val last = lines(10800.0 - 20, 0.0, 0.0, DayTimer.WORK).first()
        assertEquals(20_050L, msToNextMinute(last))
        val over = lines(10800.0 + 750, 0.0, 0.0, DayTimer.WORK).first()
        // 12.5 minutes over: half a minute until 13.
        assertEquals(30_050L, msToNextMinute(over))
    }

    @Test
    fun aRedrawAlwaysFindsNewWords() {
        for (start in listOf(0.0, 10.3, 7139.9, 7140.0, 7199.2, 7200.0, 7259.5, 9000.7)) {
            val before = lines(0.0, start, 0.0, DayTimer.BUSINESS)[1]
            val after = lines(0.0, start + msToNextMinute(before) / 1000.0, 0.0, DayTimer.BUSINESS)[1]
            assertNotEquals("from $start", timerWords(before.leftS), timerWords(after.leftS))
        }
    }
}
