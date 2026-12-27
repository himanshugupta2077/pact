package app.pact.life

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Which part of life a date belongs to. The dashboard filters on it. */
enum class Area(val id: String, val label: String) {
    PERSONAL("personal", "Personal"),
    JOB("job", "Job"),
    ;

    companion object {
        fun byId(id: String?): Area? = entries.firstOrNull { it.id == id }
    }
}

enum class Repeat(val id: String, val label: String) {
    NEVER("never", "Never"),
    DAILY("daily", "Every day"),
    WEEKLY("weekly", "Every week"),
    TWO_WEEKS("2weeks", "Every 2 weeks"),
    MONTHLY("monthly", "Every month"),
    YEARLY("yearly", "Every year"),
    TWO_YEARS("2years", "Every 2 years"),
    ;

    companion object {
        fun byId(id: String?): Repeat = entries.firstOrNull { it.id == id } ?: NEVER

        /** What is offered for a day that matters, and for a reminder with a time. */
        val FOR_DATES = listOf(NEVER, TWO_WEEKS, MONTHLY, YEARLY, TWO_YEARS)
        val FOR_REMINDERS = listOf(NEVER, DAILY, WEEKLY, TWO_WEEKS, MONTHLY, YEARLY)
    }
}

/** One reminder: [days] before the day, at [time]. */
data class Lead(val days: Int, val time: LocalTime)

/**
 * A date that matters (a birthday, a deadline, a renewal), or, when it has a [time], a reminder:
 * something to do at that time on that day.
 */
data class ImportantDate(
    val id: String,
    val title: String,
    val date: LocalDate,
    val area: Area = Area.PERSONAL,
    val repeat: Repeat = Repeat.NEVER,
    /** What he wants to do for it. */
    val note: String = "",
    /** A reminder comes this many days before, at nine in the morning; 0 is the day itself. */
    val remindDays: List<Int> = DEFAULT_REMIND,
    /** Where an imported date came from, so a refresh can find it again. */
    val source: String = "",
    /** Only a reminder has one: the time it rings. A date lasts its whole day. */
    val time: LocalTime? = null,
    /** A date's reminders at another time than nine in the morning, such as 11:30 pm the night before. */
    val remindAt: List<Lead> = emptyList(),
) {
    val isReminder: Boolean get() = time != null

    /** Every notification it asks for. A reminder rings once, at its time. */
    fun leads(): List<Lead> = time?.let { listOf(Lead(0, it)) } ?: (remindDays.map { Lead(it, NINE) } + remindAt)

    /**
     * The next time it comes round on or after [today]; null for a one-off that has passed.
     * The 31st in a short month, and 29 February in a short year, fall on the month's last day.
     */
    fun next(today: LocalDate): LocalDate? {
        if (!date.isBefore(today)) return date
        return when (repeat) {
            Repeat.NEVER -> null
            Repeat.DAILY -> today
            Repeat.WEEKLY -> everyDays(7, today)
            Repeat.TWO_WEEKS -> everyDays(14, today)
            Repeat.TWO_YEARS -> {
                val years = (today.year - date.year).toLong() / 2 * 2
                date.plusYears(years).takeIf { !it.isBefore(today) } ?: date.plusYears(years + 2)
            }
            Repeat.YEARLY -> {
                val years = (today.year - date.year).toLong()
                date.plusYears(years).takeIf { !it.isBefore(today) } ?: date.plusYears(years + 1)
            }
            Repeat.MONTHLY -> {
                val months = ChronoUnit.MONTHS.between(date.withDayOfMonth(1), today.withDayOfMonth(1))
                date.plusMonths(months).takeIf { !it.isBefore(today) } ?: date.plusMonths(months + 1)
            }
        }
    }

    private fun everyDays(step: Long, today: LocalDate): LocalDate =
        date.plusDays((ChronoUnit.DAYS.between(date, today) + step - 1) / step * step)

    companion object {
        /** When a date's reminders come unless they say another time. */
        val NINE: LocalTime = LocalTime.of(9, 0)

        /** Reminders a new date starts with: a week before, the day before, and on the day. */
        val DEFAULT_REMIND = listOf(7, 1, 0)

        /** The lead times offered, in days. */
        val REMIND_CHOICES = listOf(0, 1, 3, 7, 14, 30)
    }
}

/** A date with when it next falls. */
data class Upcoming(val date: ImportantDate, val on: LocalDate, val daysLeft: Int)

/** A reminder with when it next rings. [rang] when that was earlier today and it doesn't come back. */
data class Ring(val date: ImportantDate, val at: LocalDateTime, val rang: Boolean)

object Dates {
    private val SHORT = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val WITH_YEAR = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
    private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    /** Soonest first; [area] null shows every area. */
    fun upcoming(all: List<ImportantDate>, today: LocalDate, area: Area? = null): List<Upcoming> =
        all.filter { area == null || it.area == area }
            .mapNotNull { d -> d.next(today)?.let { Upcoming(d, it, ChronoUnit.DAYS.between(today, it).toInt()) } }
            .sortedWith(compareBy<Upcoming> { it.on }.thenBy { it.date.title.lowercase() })

    /** One-offs that have passed, the latest first. */
    fun past(all: List<ImportantDate>, today: LocalDate, area: Area? = null): List<ImportantDate> =
        all.filter { (area == null || it.area == area) && it.next(today) == null }
            .sortedWith(compareByDescending<ImportantDate> { it.date }.thenBy { it.title.lowercase() })

    /**
     * Reminders, the next to ring first. One that already rang today shows its next time; one
     * that doesn't come back stays for the rest of the day, after the others.
     */
    fun rings(all: List<ImportantDate>, now: LocalDateTime): List<Ring> {
        val today = now.toLocalDate()
        return all.mapNotNull { d ->
            val time = d.time ?: return@mapNotNull null
            val on = d.next(today) ?: return@mapNotNull null
            if (!on.atTime(time).isBefore(now)) return@mapNotNull Ring(d, on.atTime(time), false)
            val later = if (d.repeat == Repeat.NEVER) null else d.next(today.plusDays(1))
            if (later != null) Ring(d, later.atTime(time), false) else Ring(d, on.atTime(time), true)
        }.sortedWith(compareBy<Ring> { it.rang }.thenBy { it.at }.thenBy { it.date.title.lowercase() })
    }

    /** "11:30 pm". */
    fun clock(time: LocalTime): String = time.format(CLOCK).lowercase(Locale.ENGLISH)

    /** "Today", "Tomorrow", or the day. */
    fun dayWord(on: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, on)) {
        0L -> "Today"
        1L -> "Tomorrow"
        else -> day(on, today)
    }

    /** "1 day before · 11:30 pm". */
    fun leadLine(lead: Lead): String = "${lead(lead.days)} · ${clock(lead.time)}"

    /** "Today", "Tomorrow", "12 days". */
    /**
     * How long is left, as a number and its word: ("7", "days"), ("8", "months"), ("", "Today").
     * Days up to two months, then months, then years: far off, the exact count says nothing.
     */
    fun timeLeft(daysLeft: Int): Pair<String, String> = when {
        daysLeft <= 0 -> "" to "Today"
        daysLeft == 1 -> "" to "Tomorrow"
        daysLeft < 60 -> daysLeft.toString() to "days"
        daysLeft < 700 -> ((daysLeft + 15) / 30).toString() to "months"
        else -> ((daysLeft + 182) / 365).toString() to "years"
    }

    fun countdown(daysLeft: Int): String = when (daysLeft) {
        0 -> "Today"
        1 -> "Tomorrow"
        else -> "$daysLeft days"
    }

    /** "Sat 2 Jan". The year is added only where it could be mistaken: a past year, or more than eleven months off. */
    fun day(on: LocalDate, today: LocalDate): String {
        val soon = !on.isBefore(today) && on.isBefore(today.plusMonths(11))
        return on.format(if (soon || on.year == today.year) SHORT else WITH_YEAR)
    }

    /** "Sat 2 Jan 2027": where the year matters, as when setting the date. */
    fun dayWithYear(on: LocalDate): String = on.format(WITH_YEAR)

    /** "1 week before", "On the day". */
    fun lead(days: Int): String = when {
        days == 0 -> "On the day"
        days == 1 -> "1 day before"
        days == 30 -> "1 month before"
        days % 7 == 0 -> if (days == 7) "1 week before" else "${days / 7} weeks before"
        else -> "$days days before"
    }

    fun write(dates: List<ImportantDate>): String = JSONArray(
        dates.map {
            JSONObject()
                .put("id", it.id)
                .put("title", it.title)
                .put("date", it.date.toString())
                .put("area", it.area.id)
                .put("repeat", it.repeat.id)
                .put("note", it.note)
                .put("remind", JSONArray(it.remindDays))
                .put("source", it.source)
                .apply {
                    // Left out when there is nothing to say, so a plain date reads as it always did.
                    it.time?.let { time -> put("time", time.toString()) }
                    if (it.remindAt.isNotEmpty()) {
                        put("remindAt", JSONArray(it.remindAt.map { lead -> JSONObject().put("days", lead.days).put("time", lead.time.toString()) }))
                    }
                }
        },
    ).toString(1)

    /** Null when [text] isn't a list at all. An entry that can't be read is left out, the rest are kept. */
    fun parse(text: String): List<ImportantDate>? {
        val list = runCatching { JSONArray(text) }.getOrNull() ?: return null
        return (0 until list.length()).mapNotNull { i ->
            runCatching {
                val o = list.getJSONObject(i)
                val remind = o.optJSONArray("remind")
                val timed = o.optJSONArray("remindAt")
                ImportantDate(
                    id = o.getString("id"),
                    title = o.getString("title"),
                    date = LocalDate.parse(o.getString("date")),
                    area = Area.byId(o.optString("area")) ?: Area.PERSONAL,
                    repeat = Repeat.byId(o.optString("repeat")),
                    note = o.optString("note"),
                    remindDays = if (remind == null) ImportantDate.DEFAULT_REMIND else normalRemind(List(remind.length()) { remind.getInt(it) }),
                    source = o.optString("source"),
                    time = time(o.optString("time")),
                    remindAt = if (timed == null) emptyList() else normalLeads(
                        List(timed.length()) { timed.optJSONObject(it) }.mapNotNull { lead ->
                            time(lead?.optString("time"))?.let { time -> Lead(lead!!.optInt("days"), time) }
                        },
                    ),
                )
            }.getOrNull()
        }
    }

    private fun time(text: String?): LocalTime? =
        text?.takeIf { it.isNotEmpty() }?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

    /** Longest lead first, no repeats, nothing negative. */
    fun normalLeads(leads: List<Lead>): List<Lead> =
        leads.filter { it.days >= 0 }.distinct().sortedWith(compareByDescending<Lead> { it.days }.thenBy { it.time })

    /** Longest lead first, no repeats, nothing negative. */
    fun normalRemind(days: List<Int>): List<Int> = days.filter { it >= 0 }.distinct().sortedDescending()

    /**
     * The leads to offer for a date: the usual ones, and any others it already has (an import can
     * bring "2 days" or "60 days"), so every reminder it will fire can be seen and switched off.
     */
    fun remindChoices(own: List<Int>): List<Int> = (ImportantDate.REMIND_CHOICES + own.filter { it >= 0 }).distinct().sorted()
}
