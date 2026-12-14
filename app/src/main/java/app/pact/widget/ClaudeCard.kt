package app.pact.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import app.pact.ship.ClaudeAccount
import app.pact.ship.ClaudeReport
import app.pact.ship.TrendPoint
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

const val SESSION_MS = 5 * 3_600_000L
const val WEEK_MS = 7 * 86_400_000L

/** The days a week touches: where each piece starts (ms) and its cuts along the strip, 0 to 1. */
data class WeekDays(val days: List<Long>, val cuts: List<Double>)

/**
 * The week ending at [endMs], cut at each local midnight, as the Mac tile's `days(endingAt:)`.
 * A part day under three hours is too thin to read: it joins its neighbour.
 */
fun weekDays(endMs: Long, zone: ZoneId = ZoneId.systemDefault()): WeekDays {
    val start = endMs - WEEK_MS
    val days = mutableListOf(start)
    val cuts = mutableListOf(0.0)
    var date = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
    while (true) {
        date = date.plusDays(1)
        val midnight = date.atStartOfDay(zone).toInstant().toEpochMilli()
        if (midnight >= endMs) break
        days += midnight
        cuts += (midnight - start).toDouble() / WEEK_MS
    }
    val thin = 3 * 3_600_000.0 / WEEK_MS
    if (cuts.size > 1 && 1 - cuts.last() < thin) {
        days.removeAt(days.lastIndex)
        cuts.removeAt(cuts.lastIndex)
    }
    if (cuts.size > 1 && cuts[1] < thin) {
        // The merged piece is mostly the next day, so it keeps that day's name.
        days.removeAt(0)
        cuts.removeAt(1)
    }
    return WeekDays(days, cuts + 1.0)
}

/** "3d 20h", "12h 56m" or "8m". */
fun timeLeftText(endMs: Long, nowMs: Long): String {
    val seconds = max(0L, (endMs - nowMs) / 1000)
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3600
    val minutes = (seconds % 3600) / 60
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

private val clockFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
private val dayFormat = DateTimeFormatter.ofPattern("EEE", Locale.US)
private val hourFormat = DateTimeFormatter.ofPattern("h a", Locale.US)

/** "Tue" */
fun dayName(atMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(atMs).atZone(zone).format(dayFormat)

/** "1:30 am" for today, "Tue 1:30 am" for another day. */
fun clockText(atMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(atMs).atZone(zone)
    val time = at.format(clockFormat).lowercase(Locale.US)
    return if (at.toLocalDate() == Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()) time
    else "${dayName(atMs, zone)} $time"
}

/** 0 as usual, 1 orange from 70% used, 2 red from 90%. */
fun usedLevel(percent: Int?): Int = when {
    percent == null -> 0
    percent >= 90 -> 2
    percent >= 70 -> 1
    else -> 0
}

/** "67% left", or a dash with no reading. */
fun percentLeftText(percent: Int?): String = percent?.let { "${max(100 - it, 0)}% left" } ?: "–"

/** How far through its time a window is now, 0 to 1; null when there is no line to draw. */
fun throughFraction(endMs: Long?, lengthMs: Long, nowMs: Long): Double? =
    endMs?.let { 1 - (it - nowMs).toDouble() / lengthMs }?.takeIf { it > 0 && it < 1 }

/** "$50" or "$2.91". */
fun dollars(amount: Double): String =
    if (amount == Math.rint(amount)) String.format(Locale.US, "$%.0f", amount)
    else String.format(Locale.US, "$%.2f", amount)

/**
 * A footer's two texts, left and right, so they never overlap: "4d 3h left" and
 * "resets Tue 1:30 am", then without "resets", then the clock alone.
 */
fun footerTexts(left: String, clock: String, width: Float, gap: Float, measure: (String) -> Float): Pair<String?, String?> {
    val long = "resets $clock"
    return when {
        measure(left) + gap + measure(long) <= width -> left to long
        measure(left) + gap + measure(clock) <= width -> left to clock
        measure(clock) <= width -> null to clock
        else -> null to null
    }
}

/** A day name that fits its piece: "Tue", then "T", then nothing. [short] starts at "T". */
fun dayLabel(name: String, width: Float, short: Boolean, measure: (String) -> Float): String? = when {
    !short && measure(name) + 1 <= width -> name
    measure(name.take(1)) + 1 <= width -> name.take(1)
    else -> null
}

/**
 * One letter for every day when a whole day's piece is too narrow for its name, so the row
 * reads evenly. Part days are left out: they fall back on their own.
 */
fun shortDayNames(names: List<Float>, widths: List<Float>, dayWidth: Float): Boolean =
    names.indices.any { widths[it] >= 0.95f * dayWidth && names[it] + 1 > widths[it] }

/**
 * When the reading is old, the time to show for it: the Mac sends at least every 10 minutes
 * while awake, so 15 minutes since it published (or 25 since it read) means it is asleep or away.
 */
fun staleSince(report: ClaudeReport, account: ClaudeAccount, nowMs: Long): Long? {
    val published = report.publishedAtMs
    val read = account.readAtMs
    val old = (published != null && nowMs - published > 15 * 60_000L) ||
        (read != null && nowMs - read > 25 * 60_000L) ||
        (published == null && read == null)
    return if (old) read ?: published ?: report.fetchedAtMs.takeIf { it > 0 } else null
}

/** The graph: the last day in bars of twenty minutes, as the Mac tile's `Trend`. */
const val TREND_WINDOW_MS = 24 * 3_600_000L
const val TREND_STEP_MS = 20 * 60_000L

/**
 * Speed is in percent of the five-hour limit an hour, the limit that moves most for the
 * same work. At this speed the five hours last exactly five hours.
 */
const val TREND_PACE = 20.0

/** What was used between one reading and the next, in percent of the five hours. */
data class Used(val fromMs: Long, val toMs: Long, val percent: Double)

/**
 * A fall is a reset, so all the new session holds was used since. A fall of half a point
 * is only Claude rounding the number.
 */
fun trendUsed(points: List<TrendPoint>): List<Used> {
    val spans = mutableListOf<Used>()
    var last: Pair<Long, Double>? = null
    for (point in points) {
        val percent = point.session ?: continue
        val before = last
        if (before != null && point.atMs > before.first) {
            val used = if (percent < before.second - 0.5) percent else percent - before.second
            if (used > 0) spans += Used(before.first, point.atMs, used)
        }
        last = point.atMs to percent
    }
    return spans
}

/**
 * How much of that fell between two times. Use between two readings counts as even, so
 * what the Mac slept through is spread over the sleep.
 */
fun usedBetween(spans: List<Used>, fromMs: Long, toMs: Long): Double = spans.sumOf { span ->
    val overlap = minOf(span.toMs, toMs) - maxOf(span.fromMs, fromMs)
    if (overlap > 0) span.percent * overlap / (span.toMs - span.fromMs) else 0.0
}

/**
 * The graph's bars, oldest first, each that time's speed in percent an hour. Bar i begins
 * at now - [TREND_WINDOW_MS] + i * [TREND_STEP_MS]; the last ends now.
 */
fun trendBars(points: List<TrendPoint>, nowMs: Long): List<Double> {
    val spans = trendUsed(points)
    val start = nowMs - TREND_WINDOW_MS
    return (0 until (TREND_WINDOW_MS / TREND_STEP_MS).toInt()).map { i ->
        val from = start + i * TREND_STEP_MS
        usedBetween(spans, from, from + TREND_STEP_MS) * 3_600_000.0 / TREND_STEP_MS
    }
}

/** The speed over the last twenty minutes, which is the last bar, or null with no reading that recent. */
fun trendRateNow(points: List<TrendPoint>, nowMs: Long): Double? {
    val last = points.lastOrNull() ?: return null
    if (nowMs - last.atMs > TREND_STEP_MS) return null
    return usedBetween(trendUsed(points), nowMs - TREND_STEP_MS, nowMs) * 3_600_000.0 / TREND_STEP_MS
}

/** The top of the graph: the tallest bar, and never less than twice the pace. */
fun trendTop(rates: List<Double>): Double =
    Math.ceil(max((rates.maxOrNull() ?: 0.0) / TREND_PACE, 2.0)) * TREND_PACE

/** 0 as usual, 1 orange over the pace, 2 red from twice it. */
fun rateLevel(rate: Double): Int = when {
    rate >= 2 * TREND_PACE -> 2
    rate > TREND_PACE -> 1
    else -> 0
}

/** Which side the graph's two labels go: the one with the lower bars in its quarter. */
fun labelsOnLeft(rates: List<Double>): Boolean {
    val quarter = max(rates.size / 4, 1)
    return (rates.take(quarter).maxOrNull() ?: 0.0) <= (rates.takeLast(quarter).maxOrNull() ?: 0.0)
}

/** Every [every]th hour of the clock after [startMs] and before [endMs]. */
fun clockHours(startMs: Long, endMs: Long, every: Int, zone: ZoneId = ZoneId.systemDefault()): List<Long> {
    val hours = mutableListOf<Long>()
    var hour = Instant.ofEpochMilli(startMs).atZone(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1)
    while (hour.toInstant().toEpochMilli() < endMs) {
        if (hour.hour % every == 0) hours += hour.toInstant().toEpochMilli()
        hour = hour.plusHours(1)
    }
    return hours
}

/**
 * Draws the Claude widget as one picture, like the Claude tile on the Mac: each account's
 * three limits as strips cut into pieces of time, filled as far as used, with a line at now.
 * An account in [graphs] shows the other side of its box: how fast it was used over the last
 * day, in bars. Two accounts sit side by side in a wide widget and one above the other in a
 * tall one. Everything is laid out in dp and scaled onto the bitmap.
 */
class ClaudeCard(
    private val nowMs: Long,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val graphs: Set<String> = emptySet(),
) {
    /** After [render]: the account in each box drawn, in order; null for one with no graph to turn to. */
    var boxes: List<String?> = emptyList()
        private set

    /** After [render]: the boxes sit side by side, not one above the other. */
    var sideBySide = false
        private set

    /** How much fits: footers go first, then day names, then credits and the note, then spacing. */
    private data class Detail(val footers: Boolean, val dayNames: Boolean, val extras: Boolean, val tight: Boolean, val extraGap: Float = 0f) {
        val pad get() = if (tight) 10f else 12f
        val boxPad get() = if (tight) 8f else 10f
        val boxGap get() = if (tight) 6f else 8f
        val gap get() = (if (tight) 6f else 10f) + extraGap
    }

    private val levels = listOf(
        Detail(footers = true, dayNames = true, extras = true, tight = false),
        Detail(footers = false, dayNames = true, extras = true, tight = false),
        Detail(footers = false, dayNames = false, extras = true, tight = false),
        Detail(footers = false, dayNames = false, extras = false, tight = false),
        Detail(footers = false, dayNames = false, extras = false, tight = true),
    )

    private fun text(size: Float, color: Int, face: Typeface = Typeface.DEFAULT, digits: Boolean = false) =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size
            this.color = color
            typeface = face
            if (digits) fontFeatureSettings = "tnum"
        }

    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val semibold = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.DEFAULT_BOLD

    private val labelPaint = text(12.5f, CREAM, semibold)
    private val stalePaint = text(10f, DIM, digits = true)
    private val titlePaint = text(11.5f, TITLE, medium)
    private val percentPaint = text(13f, CREAM, semibold, digits = true)
    private val idlePaint = text(10.5f, SECONDARY)
    private val dayPaint = text(9f, SECONDARY)
    private val todayPaint = text(9f, CREAM, Typeface.DEFAULT_BOLD)
    private val footerPaint = text(10f, SECONDARY, digits = true)
    private val creditsPaint = text(10f, SECONDARY, digits = true)
    private val notePaint = text(10f, ORANGE)
    private val messagePaint = text(11.5f, SECONDARY)
    private val waitingPaint = text(13f, SECONDARY)
    private val axisPaint = text(8f, SECONDARY, digits = true)
    private val dashes = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.75f
        color = DIM
        pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f)
    }
    private val path = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun render(report: ClaudeReport?, widthPx: Int, heightPx: Int, density: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val w = widthPx / density
        val h = heightPx / density
        val accounts = report?.accounts?.map { it.current(nowMs) }.orEmpty()
        if (report == null || accounts.isEmpty()) {
            canvas.scale(density, density)
            val line = "Waiting for the Mac"
            canvas.drawText(line, (w - waitingPaint.measureText(line)) / 2, h / 2 - (waitingPaint.ascent() + waitingPaint.descent()) / 2, waitingPaint)
            return bitmap
        }
        // Side by side in a wide widget; one above the other in a narrow one or a tall one.
        val cols = if (w >= 260f && w >= h && accounts.size >= 2) 2 else 1
        sideBySide = cols > 1
        var detail = levels.firstOrNull { layout(null, report, accounts, cols, w, it) <= h } ?: levels.last()
        val natural = layout(null, report, accounts, cols, w, detail)
        val boxWidth = (w - 2 * detail.pad - (cols - 1) * detail.boxGap) / cols
        // Spare height scales everything up a little rather than leaving an empty band, as long
        // as a box stays wide enough for its footers and day names.
        // One above the other, the boxes are wide, so a tall widget may grow more.
        var zoom = if (natural <= h) minOf(if (cols == 1) 1.6f else 1.3f, h / natural, max(1f, boxWidth / 170f)) else max(0.6f, h / natural)
        var height = layout(null, report, accounts, cols, w / zoom, detail)
        if (height * zoom > h) {
            zoom = max(0.6f, h / height)
            height = layout(null, report, accounts, cols, w / zoom, detail)
        }
        // What is still spare opens up the spacing a little.
        val perGap = layout(null, report, accounts, cols, w / zoom, detail.copy(extraGap = 1f)) - height
        if (perGap > 0 && h / zoom > height) {
            detail = detail.copy(extraGap = minOf(8f, (h / zoom - height) / perGap))
            height = layout(null, report, accounts, cols, w / zoom, detail)
        }
        // Smaller than any real 2x2: a box that still does not fit is left out, not cut in half.
        height = layout(null, report, accounts, cols, w / zoom, detail, limit = h / zoom)
        canvas.scale(density * zoom, density * zoom)
        layout(canvas, report, accounts, cols, w / zoom, detail, top = ((h / zoom - height) / 2).coerceAtLeast(0f), limit = h / zoom)
        return bitmap
    }

    /**
     * Lays the accounts out in rows of [cols] boxes, after the first only while they fit in
     * [limit]; draws when [c] is set. Returns the height.
     */
    private fun layout(
        c: Canvas?, report: ClaudeReport, accounts: List<ClaudeAccount>, cols: Int, w: Float, d: Detail,
        top: Float = 0f, limit: Float = Float.MAX_VALUE,
    ): Float {
        val boxWidth = (w - 2 * d.pad - (cols - 1) * d.boxGap) / cols
        var y = top + d.pad
        val drawn = mutableListOf<String?>()
        for ((index, row) in accounts.chunked(cols).withIndex()) {
            val rowHeight = row.maxOf { account(null, report, it, 0f, 0f, boxWidth, d) }
            if (index > 0 && y - top + d.boxGap + rowHeight + d.pad > limit) break
            if (index > 0) y += d.boxGap
            if (c != null) row.forEachIndexed { i, account ->
                val x = d.pad + i * (boxWidth + d.boxGap)
                box(c, x, y, boxWidth, rowHeight)
                account(c, report, account, x, y, boxWidth, d, rowHeight)
                drawn += account.name.takeIf { account.message == null }
            }
            y += rowHeight
        }
        if (c != null) boxes = drawn
        return y + d.pad - top
    }

    private fun box(c: Canvas, x: Float, y: Float, w: Float, h: Float) {
        rect.set(x, y, x + w, y + h)
        fill.style = Paint.Style.FILL
        fill.color = BOX
        c.drawRoundRect(rect, 9f, 9f, fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 0.5f
        fill.color = BOX_EDGE
        rect.inset(0.25f, 0.25f)
        c.drawRoundRect(rect, 9f, 9f, fill)
        fill.style = Paint.Style.FILL
    }

    /**
     * One account in its box. Returns the height its limits need; drawn into a box [boxHeight]
     * tall, which its graph fills when that is the side showing.
     */
    private fun account(
        c: Canvas?, report: ClaudeReport, a: ClaudeAccount, x: Float, y: Float, w: Float, d: Detail, boxHeight: Float = 0f,
    ): Float {
        val left = x + d.boxPad
        val inner = w - 2 * d.boxPad
        var cy = y + d.boxPad
        if (c != null && a.message == null && a.name in graphs) {
            cy += labelRow(c, a.label, staleSince(report, a, nowMs), left, cy, inner)
            cy += d.gap
            graph(c, a, left, cy, inner, y + boxHeight - d.boxPad - cy, d)
            return boxHeight
        }
        cy += labelRow(c, a.label, staleSince(report, a, nowMs), left, cy, inner)
        cy += d.gap
        if (a.message != null) {
            cy += paragraph(c, a.message, messagePaint, left, cy, inner, 4)
        } else {
            cy += session(c, a, left, cy, inner, d)
            cy += d.gap
            cy += week(c, a, left, cy, inner, d)
            if (d.extras && a.creditsUsed != null && a.creditsLimit != null) {
                cy += d.gap
                cy += line(c, "${dollars(a.creditsUsed)} of ${dollars(a.creditsLimit)} credits", creditsPaint, left, cy, inner)
            }
            if (d.extras && a.note != null) {
                cy += d.gap
                cy += paragraph(c, a.note, notePaint, left, cy, inner, 2)
            }
        }
        return cy + d.boxPad - y
    }

    /** The label centred; with an old reading, the label on the left and the time it was read on the right. */
    private fun labelRow(c: Canvas?, label: String, stale: Long?, x: Float, y: Float, w: Float): Float {
        val height = labelPaint.descent() - labelPaint.ascent()
        if (c == null) return height
        val baseline = y - labelPaint.ascent()
        val time = stale?.let { clockText(it, nowMs, zone) }
        val timeWidth = time?.let { stalePaint.measureText(it) + 6 } ?: 0f
        if (time == null) {
            c.drawText(label, x + (w - labelPaint.measureText(label)) / 2, baseline, labelPaint)
        } else {
            c.drawText(ellipsize(label, labelPaint, w - timeWidth), x, baseline, labelPaint)
            c.drawText(time, x + w - stalePaint.measureText(time), baseline, stalePaint)
        }
        return height
    }

    /** The five hours, an hour to a piece. */
    private fun session(c: Canvas?, a: ClaudeAccount, x: Float, y: Float, w: Float, d: Detail): Float {
        val window = a.session
        val end = window?.resetsAtMs
        var h = heading(c, "5 hours", window?.percent, end == null && window?.percent == 0, x, y, w)
        h += 4
        strip(c, x, y + h, w, SESSION_CUTS, window?.percent, throughFraction(end, SESSION_MS, nowMs), BLUE)
        h += STRIP
        if (d.footers && end != null) h += 4 + footer(c, end, x, y + h, w)
        return h
    }

    /** The week cut at each midnight, with today's name in bold, and Fable's own week under it. */
    private fun week(c: Canvas?, a: ClaudeAccount, x: Float, y: Float, w: Float, d: Detail): Float {
        val end = a.week?.resetsAtMs ?: a.fable?.resetsAtMs
            ?: return heading(c, "Week", a.week?.percent, a.week?.percent == 0, x, y, w)
        val days = weekDays(end, zone)
        var h = heading(c, "Week", a.week?.percent, false, x, y, w)
        h += 4
        if (d.dayNames) {
            h += dayNames(c, days, x, y + h, w) + 3
        }
        strip(c, x, y + h, w, days.cuts, a.week?.percent, throughFraction(end, WEEK_MS, nowMs), BLUE)
        h += STRIP
        if (d.footers) h += 4 + footer(c, end, x, y + h, w)
        val fable = a.fable ?: return h
        val fableEnd = fable.resetsAtMs ?: end
        h += d.gap
        h += heading(c, "Fable", fable.percent, false, x, y + h, w)
        h += 4
        strip(c, x, y + h, w, weekDays(fableEnd, zone).cuts, fable.percent, throughFraction(fableEnd, WEEK_MS, nowMs), CLAY)
        h += STRIP
        if (d.footers && abs(fableEnd - end) > 3_600_000L) h += 4 + footer(c, fableEnd, x, y + h, w)
        return h
    }

    /** "Week" on the left, "67% left" on the right (or "not started"). */
    private fun heading(c: Canvas?, title: String, percent: Int?, idle: Boolean, x: Float, y: Float, w: Float): Float {
        val height = percentPaint.descent() - percentPaint.ascent()
        if (c == null) return height
        val baseline = y - percentPaint.ascent()
        c.drawText(title, x, baseline, titlePaint)
        val (text, paint) = if (idle) "not started" to idlePaint else {
            percentPaint.color = when {
                percent == null -> SECONDARY
                else -> levelColor(percent, CREAM)
            }
            percentLeftText(percent) to percentPaint
        }
        c.drawText(text, x + w - paint.measureText(text), baseline, paint)
        return height
    }

    private fun dayNames(c: Canvas?, days: WeekDays, x: Float, y: Float, w: Float): Float {
        val height = dayPaint.descent() - dayPaint.ascent()
        if (c == null) return height
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val dates = days.days.map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        val names = days.days.map { dayName(it, zone) }
        val widths = days.days.indices.map { w * (days.cuts[it + 1] - days.cuts[it]).toFloat() }
        val paints = dates.map { if (it == today) todayPaint else dayPaint }
        val short = shortDayNames(names.indices.map { paints[it].measureText(names[it]) }, widths, w * 86_400_000f / WEEK_MS)
        for (i in days.days.indices) {
            val paint = paints[i]
            if (paint === dayPaint) paint.color = if (dates[i] < today) TERTIARY else SECONDARY
            val name = dayLabel(names[i], widths[i], short, paint::measureText) ?: continue
            val centre = x + w * ((days.cuts[i] + days.cuts[i + 1]) / 2).toFloat()
            c.drawText(name, centre - paint.measureText(name) / 2, y - paint.ascent(), paint)
        }
        return height
    }

    /**
     * How fast the account was used over the last day: a bar for every twenty minutes, tall
     * while Claude is worked hard and gone while it is idle. The dashed line is the speed at
     * which the five hours last five hours; bars over it are orange, and red from twice that.
     * Above, the speed now.
     */
    private fun graph(c: Canvas, a: ClaudeAccount, x: Float, y: Float, w: Float, h: Float, d: Detail) {
        val rates = trendBars(a.trend, nowMs)
        val now = trendRateNow(a.trend, nowMs)
        val headHeight = percentPaint.descent() - percentPaint.ascent()
        val baseline = y - percentPaint.ascent()
        c.drawText("Now", x, baseline, titlePaint)
        val value = now?.let { "${Math.round(it)}% an hour" } ?: "–"
        percentPaint.color = now?.let { rateColor(it, CREAM) } ?: SECONDARY
        c.drawText(value, x + w - percentPaint.measureText(value), baseline, percentPaint)

        val band = if (d.dayNames) dayPaint.descent() - dayPaint.ascent() + 3f else 0f
        val top = y + headHeight + 8f
        val floor = y + h - band
        if (floor - top < 12f) return
        val peak = trendTop(rates)
        fun tall(rate: Double) = (floor - top) * (rate / peak).coerceIn(0.0, 1.0).toFloat()
        val start = nowMs - TREND_WINDOW_MS
        fun px(atMs: Long) = x + w * (atMs - start).toFloat() / TREND_WINDOW_MS

        // A line at every sixth hour, or every twelfth where their names would touch.
        dayPaint.color = SECONDARY
        val every = if (dayPaint.measureText("12 pm") + 6f <= w / 4) 6 else 12
        val hours = clockHours(start, nowMs, every, zone)
        fill.color = GRID
        for (hour in hours) c.drawRect(px(hour) - 0.25f, top, px(hour) + 0.25f, floor + 3f, fill)
        c.drawRect(x, top - 0.25f, x + w, top + 0.25f, fill)
        fill.color = TRACK
        c.drawRect(x, floor - 0.25f, x + w, floor + 0.25f, fill)

        val slot = w / rates.size
        val gap = minOf(0.8f, slot / 4)
        for ((i, rate) in rates.withIndex()) {
            if (rate <= 0) continue
            val height = max(tall(rate), 1.5f)
            fill.color = rateColor(rate, BLUE)
            rect.set(x + slot * i + gap / 2, floor - height, x + slot * (i + 1) - gap / 2, floor)
            val radius = minOf(1.2f, rect.width() / 2, height / 2)
            c.drawRoundRect(rect, radius, radius, fill)
        }
        path.rewind()
        path.moveTo(x, floor - tall(TREND_PACE))
        path.lineTo(x + w, floor - tall(TREND_PACE))
        c.drawPath(path, dashes)
        // The two labels go on the side with the lower bars, clear of them.
        val left = labelsOnLeft(rates)
        for ((label, at) in listOf("${peak.toInt()}% an hour" to top + 2f - axisPaint.ascent(), "5 h pace" to floor - tall(TREND_PACE) - 2f - axisPaint.descent())) {
            c.drawText(label, if (left) x else x + w - axisPaint.measureText(label), at, axisPaint)
        }

        if (!d.dayNames) return
        for (hour in hours) {
            val name = Instant.ofEpochMilli(hour).atZone(zone).format(hourFormat).lowercase(Locale.US)
            val width = dayPaint.measureText(name)
            c.drawText(name, (px(hour) - width / 2).coerceIn(x, x + w - width), floor + 3f - dayPaint.ascent(), dayPaint)
        }
    }

    private fun rateColor(rate: Double, calm: Int): Int = when (rateLevel(rate)) {
        2 -> RED
        1 -> ORANGE
        else -> calm
    }

    /** "4d 3h left" on the left, "resets Tue 1:30 am" on the right. */
    private fun footer(c: Canvas?, end: Long, x: Float, y: Float, w: Float): Float {
        val height = footerPaint.descent() - footerPaint.ascent()
        if (c == null) return height
        val baseline = y - footerPaint.ascent()
        val (left, right) = footerTexts(timeLeftText(end, nowMs) + " left", clockText(end, nowMs, zone), w, 8f, footerPaint::measureText)
        if (left != null) c.drawText(left, x, baseline, footerPaint)
        if (right != null) c.drawText(right, x + w - footerPaint.measureText(right), baseline, footerPaint)
        return height
    }

    /**
     * Pieces with small gaps and rounded corners, filled as far as [percent], with a line at
     * [through]. Track, fill and line differ in brightness too, for a black-and-white screen.
     */
    private fun strip(c: Canvas?, x: Float, y: Float, w: Float, cuts: List<Double>, percent: Int?, through: Double?, tint: Int) {
        if (c == null) return
        fun pieces(color: Int) {
            fill.color = color
            for (i in 0 until cuts.size - 1) {
                val left = x + w * cuts[i].toFloat() + if (i == 0) 0f else 1f
                val right = x + w * cuts[i + 1].toFloat() - if (i == cuts.size - 2) 0f else 1f
                if (right <= left) continue
                rect.set(left, y, right, y + STRIP)
                val radius = minOf(2.5f, (right - left) / 2)
                c.drawRoundRect(rect, radius, radius, fill)
            }
        }
        pieces(TRACK)
        val used = (percent ?: 0).coerceIn(0, 100) / 100f
        if (used > 0) {
            c.save()
            c.clipRect(x, y - 1, x + w * used, y + STRIP + 1)
            pieces(levelColor(percent, tint))
            c.restore()
        }
        if (through != null) {
            val lx = x + w * through.toFloat()
            fill.color = EDGE
            c.drawRect(lx - 1.5f, y - 3f, lx + 1.5f, y + STRIP + 3f, fill)
            fill.color = CREAM
            c.drawRect(lx - 0.75f, y - 2.5f, lx + 0.75f, y + STRIP + 2.5f, fill)
        }
    }

    private fun line(c: Canvas?, text: String, paint: TextPaint, x: Float, y: Float, w: Float): Float {
        c?.drawText(ellipsize(text, paint, w), x, y - paint.ascent(), paint)
        return paint.descent() - paint.ascent()
    }

    private fun paragraph(c: Canvas?, text: String, paint: TextPaint, x: Float, y: Float, w: Float, maxLines: Int): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, w.toInt().coerceAtLeast(1))
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        if (c != null) {
            c.save()
            c.translate(x, y)
            layout.draw(c)
            c.restore()
        }
        return layout.height.toFloat()
    }

    private fun ellipsize(text: String, paint: TextPaint, w: Float): String =
        TextUtils.ellipsize(text, paint, w.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()

    private fun levelColor(percent: Int?, tint: Int): Int = when (usedLevel(percent)) {
        2 -> RED
        1 -> ORANGE
        else -> tint
    }

    private companion object {
        const val STRIP = 8f
        val SESSION_CUTS = (0..5).map { it / 5.0 }

        const val CREAM = 0xFFF4EFE6.toInt()
        const val TITLE = 0xE6F4EFE6.toInt()
        const val SECONDARY = 0x99F4EFE6.toInt()
        const val TERTIARY = 0x59F4EFE6.toInt()
        const val DIM = 0x80F4EFE6.toInt()
        const val TRACK = 0x24F4EFE6
        const val BOX = 0x0DF4EFE6
        const val BOX_EDGE = 0x12F4EFE6
        const val GRID = 0x14F4EFE6
        const val EDGE = 0xE60E0D0B.toInt()
        /** A Mac-like blue for the five hours and the week; Claude's clay for Fable. */
        const val BLUE = 0xFF4C8DF6.toInt()
        const val CLAY = 0xFFD97857.toInt()
        const val ORANGE = 0xFFFF9F0A.toInt()
        const val RED = 0xFFFF453A.toInt()
    }
}
