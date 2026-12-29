package app.pact.timers

import app.pact.ship.AllDevicesDay
import java.time.OffsetDateTime
import org.json.JSONObject

/**
 * The three daily timers of the Mac's menu bar, on the phone. Whatever is in front counts
 * toward one of them, except time with people (calls and chats), which has no limit.
 * The names and limits come from the Mac; these are what shows until it has answered once.
 */
enum class DayTimer(val id: String, val defaultName: String, val defaultBadge: String, val defaultMinutes: Int) {
    /** Screen time's Work class. */
    WORK("work", "Work", "W", 180),
    /** Screen time's Business bucket: the person's own company. */
    BUSINESS("business", "Business", "B", 120),
    /** Everything else: time-pass, tools, life admin, learning. */
    OTHER("other", "Other", "OTH", 30),
    ;

    companion object {
        private const val PEOPLE = "communication"

        /** The timer a Screen time bucket counts toward, given the class it is under. */
        fun of(bucket: String, klass: String?): DayTimer? = when {
            klass == WORK.id || bucket == WORK.id -> WORK
            bucket == BUSINESS.id -> BUSINESS
            bucket == PEOPLE -> null
            else -> OTHER
        }
    }
}

/** How close a timer is to its limit, as a traffic light. The Mac's rule. */
enum class TimerStage {
    GREEN, YELLOW, ORANGE, RED;

    companion object {
        /** Yellow from half the limit, orange with a quarter left, red with an eighth left and past it. */
        fun of(usedS: Double, limitS: Int): TimerStage {
            val left = if (limitS > 0) (limitS - usedS) / limitS else 0.0
            return when {
                left <= 0.125 -> RED
                left <= 0.25 -> ORANGE
                left <= 0.5 -> YELLOW
                else -> GREEN
            }
        }
    }
}

/** What the Mac says at /remote?only=timers: names, limits, and its own seconds from a live reading. */
data class MacTimers(
    val specs: Map<DayTimer, Spec>,
    /** The day, time and device of the reading. Null [seconds] when the Mac had none. */
    val day: String?,
    val atMs: Long,
    val deviceId: String?,
    val seconds: Map<DayTimer, Double>?,
) {
    data class Spec(val name: String, val badge: String, val limitMinutes: Int)

    companion object {
        fun parse(text: String): MacTimers {
            val root = JSONObject(text)
            val rows = root.getJSONArray("timers")
            val specs = HashMap<DayTimer, Spec>()
            val seconds = HashMap<DayTimer, Double>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val timer = DayTimer.entries.firstOrNull { it.id == row.optString("id") } ?: continue
                specs[timer] = Spec(
                    name = row.optString("name").ifBlank { timer.defaultName },
                    badge = row.optString("badge").ifBlank { timer.defaultBadge },
                    limitMinutes = row.optInt("limit_minutes").takeIf { it > 0 } ?: timer.defaultMinutes,
                )
                if (row.has("seconds")) seconds[timer] = row.getDouble("seconds")
            }
            require(specs.isNotEmpty()) { "no timers" }
            return MacTimers(
                specs = specs,
                day = root.optString("day").ifBlank { null },
                atMs = root.optLong("at") * 1000,
                deviceId = root.optString("device_id").ifBlank { null },
                seconds = seconds.takeIf { it.size == DayTimer.entries.size },
            )
        }
    }
}

/**
 * Today's seconds on each timer: this phone's live time, plus every other device once. The
 * server's copy has the Mac too, up to 10 minutes old, so of the two readings of the Mac the
 * newer one counts and the other is left out.
 */
fun timerSeconds(
    today: String,
    phone: Map<String, Double>,
    phoneId: String,
    server: AllDevicesDay?,
    mac: MacTimers?,
): Map<DayTimer, Double> {
    val classOf = server?.buckets.orEmpty().associate { it.id to it.classId }
    val used = DayTimer.entries.associateWithTo(HashMap()) { 0.0 }
    fun add(bucket: String, seconds: Double) {
        val timer = DayTimer.of(bucket, classOf[bucket]) ?: return
        used[timer] = used.getValue(timer) + seconds
    }
    // Which bucket an app is in doesn't change with the day, so an older copy still sorts.
    for ((category, seconds) in phone) add(server?.categoryBuckets?.get(category) ?: "personal", seconds)

    val others = server?.takeIf { it.day == today }?.devices.orEmpty().filter { it.id != phoneId }
    val live = mac?.takeIf { it.day == today && it.seconds != null }?.takeIf { reading ->
        val copy = others.firstOrNull { it.id == reading.deviceId }
        val copyAt = copy?.updatedAt?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        copyAt == null || copyAt <= reading.atMs
    }
    for (device in others) {
        if (live != null && device.id == live.deviceId) continue
        device.buckets.forEach { (bucket, seconds) -> add(bucket, seconds) }
    }
    live?.seconds?.forEach { (timer, seconds) -> used[timer] = used.getValue(timer) + seconds }
    return used
}

/** One timer as it shows. */
data class TimerLine(
    val timer: DayTimer,
    val name: String,
    val badge: String,
    val usedS: Double,
    val limitS: Int,
    val running: Boolean,
) {
    /** Whole seconds left, negative past the limit. */
    val leftS: Int get() = limitS - usedS.toInt()
    val over: Boolean get() = leftS <= 0
    val stage: TimerStage get() = TimerStage.of(usedS, limitS)
}

fun timerLines(used: Map<DayTimer, Double>, mac: MacTimers?, running: DayTimer?): List<TimerLine> =
    DayTimer.entries.map { timer ->
        val spec = mac?.specs?.get(timer)
        TimerLine(
            timer = timer,
            name = spec?.name ?: timer.defaultName,
            badge = spec?.badge ?: timer.defaultBadge,
            usedS = used[timer] ?: 0.0,
            limitS = (spec?.limitMinutes ?: timer.defaultMinutes) * 60,
            running = timer == running,
        )
    }

/** "2:12", or past the limit "+0:12". The Mac's clock without seconds. */
fun timerClock(leftS: Int): String {
    val size = kotlin.math.abs(leftS)
    val clock = "%d:%02d".format(java.util.Locale.ROOT, size / 3600, size / 60 % 60)
    return if (leftS > 0) clock else "+$clock"
}

/** "2h 12m left", "12m over". In words, because the screen is mostly black and white. */
fun timerWords(leftS: Int): String {
    val minutes = kotlin.math.abs(leftS) / 60
    return when {
        minutes == 0 -> if (leftS > 0) "under 1m left" else "used up"
        leftS > 0 -> "${hoursMinutes(minutes)} left"
        else -> "${hoursMinutes(minutes)} over"
    }
}

fun hoursMinutes(minutes: Int): String = when {
    minutes < 60 -> "${minutes}m"
    minutes % 60 == 0 -> "${minutes / 60}h"
    else -> "${minutes / 60}h ${minutes % 60}m"
}

/** What the notification says. [countdownMs] set: the system ticks the seconds itself; else [chip] is the text. */
data class TimerCard(
    val title: String,
    val text: String,
    val badge: String,
    val running: Boolean,
    val chip: String,
    val countdownMs: Long?,
    val stage: TimerStage,
    val usedMinutes: Int,
    val limitMinutes: Int,
)

/**
 * The running timer, or the one that ran last, with the other two under it. Like the Mac, only
 * a running one shows seconds and Other never does. Past the limit the chip is text as well:
 * the system's clock would count up without the "+".
 */
fun timerCard(lines: List<TimerLine>, latest: DayTimer): TimerCard {
    val main = lines.firstOrNull { it.running } ?: lines.first { it.timer == latest }
    val left = timerWords(main.leftS)
    return TimerCard(
        title = if (main.running) "${main.name} · $left" else "Paused · ${main.name} $left",
        text = lines.filter { it.timer != main.timer }.joinToString(" · ") { "${it.name} ${timerWords(it.leftS)}" },
        badge = main.badge,
        running = main.running,
        chip = timerClock(main.leftS),
        countdownMs = (main.limitS * 1000L - (main.usedS * 1000).toLong())
            .takeIf { main.running && !main.over && main.timer != DayTimer.OTHER },
        stage = main.stage,
        usedMinutes = (main.usedS / 60).toInt().coerceAtMost(main.limitS / 60),
        limitMinutes = main.limitS / 60,
    )
}

/** How long until the running timer's words change, so the card is redrawn just then. */
fun msToNextMinute(line: TimerLine): Long {
    val left = line.leftS
    val seconds = when {
        left >= 60 -> left % 60 + 1
        left > 0 -> left
        else -> 60 - -left % 60
    }
    val fraction = line.usedS - kotlin.math.floor(line.usedS)
    return ((seconds - fraction) * 1000).toLong() + 50L
}
