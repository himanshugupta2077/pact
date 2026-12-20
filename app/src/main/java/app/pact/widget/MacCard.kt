package app.pact.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import app.pact.ship.MacBattery
import app.pact.ship.MacNetwork
import app.pact.ship.MacReport
import java.time.ZoneId
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** A reading older than this is drawn greyed out: the Mac sends at least every 5 minutes while awake. */
const val MAC_STALE_MS = 12 * 60_000L

/** True when the numbers may no longer be true: old, never sent, or sent as the Mac went to sleep. */
fun macStale(report: MacReport, nowMs: Long): Boolean {
    val at = report.publishedAtMs ?: return true
    return report.sleeping || nowMs - at > MAC_STALE_MS
}

/** The battery's colour: 0 calm (plugged in, or plenty left), 1 amber, 2 orange, 3 red, -1 charging (blue). */
fun batteryLevel(b: MacBattery): Int = when {
    b.state == "charging" -> -1
    b.state != "battery" -> 0
    b.percent < 10 -> 3
    b.percent < 20 -> 2
    b.percent < 40 -> 1
    else -> 0
}

/** "On battery · 3h 25m left", or without the time when [short]. */
fun batteryStateText(b: MacBattery, short: Boolean = false): String {
    val time = b.minutes?.takeIf { !short }?.let { hoursText(it) }
    return when (b.state) {
        "charging" -> time?.let { "Charging · $it to full" } ?: "Charging"
        "plugged" -> if (short) "Plugged in" else if (b.percent >= 99) "Plugged in · full" else "Plugged in · not charging"
        else -> time?.let { "On battery · $it left" } ?: "On battery"
    }
}

/** "Health 99% · 77 cycles", with Low Power first when it is on; null with nothing to say. */
fun batteryDetailText(b: MacBattery): String? = listOfNotNull(
    "Low Power".takeIf { b.lowPower },
    b.health?.let { "Health $it%" },
    b.cycles?.let { "$it cycles" },
).joinToString(" · ").takeIf { it.isNotEmpty() }

/** "3h 25m", "45m". */
fun hoursText(minutes: Int): String = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

/** "good", "fair" or "weak", as the Mac steps it; null off Wi-Fi. */
fun signalText(rssi: Int?): String? = rssi?.let { if (it >= -60) "good" else if (it >= -72) "fair" else "weak" }

/** "Airtel", "Phone hotspot", "Wired" or "No network". */
fun networkName(n: MacNetwork): String = when (n.kind) {
    "hotspot" -> "Phone hotspot"
    "wifi" -> n.name ?: "Wi-Fi"
    "wired" -> "Wired"
    else -> "No network"
}

/** 0 online, 1 online on weak Wi-Fi, 3 offline. */
fun networkLevel(n: MacNetwork): Int = when {
    !n.online -> 3
    signalText(n.rssi) == "weak" -> 1
    else -> 0
}

/** "519 GB" in Finder's decimal gigabytes. */
fun diskText(bytes: Long): String = "${bytes / 1_000_000_000} GB"

/** "26 of 32 GB", memory in binary gigabytes as Activity Monitor shows it. */
fun memoryText(used: Long, total: Long): String {
    val gib = 1024.0 * 1024 * 1024
    return String.format(Locale.US, "%.0f of %.0f GB", used / gib, total / gib)
}

/** 0 calm, 1 amber (macOS memory warning), 3 red (critical). */
fun memoryLevel(pressure: String): Int = when (pressure) {
    "critical" -> 3
    "warning" -> 1
    else -> 0
}

/** 0 calm, 2 orange from 85° or 90% busy, 3 red from 95°. */
fun cpuLevel(percent: Int, temp: Int?): Int = when {
    temp != null && temp >= 95 -> 3
    (temp != null && temp >= 85) || percent >= 90 -> 2
    else -> 0
}

/** 0 calm, 2 orange under 20 GB free, 3 red under 10 GB. */
fun diskLevel(free: Long): Int = when {
    free < 10_000_000_000L -> 3
    free < 20_000_000_000L -> 2
    else -> 0
}

/**
 * The Mac widget as one picture: the battery large on the left (or on top when narrow), and
 * Internet, Memory, CPU and Disk on the right. An old reading is drawn grey with the time it
 * was sent, so it never reads as now.
 */
class MacCard(private val nowMs: Long, private val zone: ZoneId = ZoneId.systemDefault()) {
    private fun text(size: Float, color: Int, face: Typeface = Typeface.DEFAULT, digits: Boolean = false) =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size
            this.color = color
            typeface = face
            if (digits) fontFeatureSettings = "tnum"
        }

    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val semibold = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.DEFAULT_BOLD

    private val namePaint = text(11.5f, TITLE, medium)
    private val timePaint = text(10f, DIM, digits = true)
    private val bigPaint = text(30f, CREAM, semibold, digits = true)
    private val statePaint = text(11f, SECONDARY, digits = true)
    private val detailPaint = text(10f, DIM, digits = true)
    private val labelPaint = text(10.5f, SECONDARY)
    private val valuePaint = text(11.5f, CREAM, medium, digits = true)
    private val waitingPaint = text(13f, SECONDARY)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var stale = false

    private data class Detail(val header: Boolean, val batteryDetail: Boolean)

    private val levels = listOf(Detail(true, true), Detail(true, false), Detail(false, false))

    fun render(report: MacReport?, widthPx: Int, heightPx: Int, density: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val w = widthPx / density
        val h = heightPx / density
        if (report?.publishedAtMs == null) {
            canvas.scale(density, density)
            val line = "Waiting for the Mac"
            canvas.drawText(line, (w - waitingPaint.measureText(line)) / 2, h / 2 - (waitingPaint.ascent() + waitingPaint.descent()) / 2, waitingPaint)
            return bitmap
        }
        stale = macStale(report, nowMs)
        val wide = w >= 220f && w >= h * 1.3f
        // An old reading keeps its header: "last heard" is what says the numbers are old.
        val allowed = if (stale) levels.filter { it.header } else levels
        val detail = allowed.firstOrNull { layout(null, report, w, wide, it) <= h } ?: allowed.last()
        val natural = layout(null, report, w, wide, detail)
        // Spare height scales up a little; too little scales down rather than cutting a box in half.
        var zoom = if (natural <= h) min(1.4f, h / natural) else max(0.5f, h / natural)
        val height = layout(null, report, w / zoom, wide, detail)
        if (height * zoom > h) zoom = max(0.5f, h / height)
        canvas.scale(density * zoom, density * zoom)
        layout(canvas, report, w / zoom, wide, detail, top = ((h / zoom - layout(null, report, w / zoom, wide, detail)) / 2).coerceAtLeast(0f))
        return bitmap
    }

    /** Lays the card out; draws when [c] is set. Returns the height. */
    private fun layout(c: Canvas?, r: MacReport, w: Float, wide: Boolean, d: Detail, top: Float = 0f): Float {
        var y = top + PAD
        if (d.header) {
            y += header(c, r, PAD, y, w - 2 * PAD) + GAP
        }
        val inner = w - 2 * PAD
        if (wide) {
            val left = inner * 0.46f
            val right = inner - left - GAP
            val boxH = max(batteryBox(null, r, 0f, 0f, left, d, 0f), statsBox(null, r, 0f, 0f, right, 0f))
            batteryBox(c, r, PAD, y, left, d, boxH)
            statsBox(c, r, PAD + left + GAP, y, right, boxH)
            y += boxH
        } else {
            val batteryH = batteryBox(null, r, 0f, 0f, inner, d, 0f)
            batteryBox(c, r, PAD, y, inner, d, batteryH)
            y += batteryH + GAP
            val statsH = statsBox(null, r, 0f, 0f, inner, 0f)
            statsBox(c, r, PAD, y, inner, statsH)
            y += statsH
        }
        return y + PAD - top
    }

    /** The Mac's name on the left; the time it sent on the right, as "last heard" once it is old. */
    private fun header(c: Canvas?, r: MacReport, x: Float, y: Float, w: Float): Float {
        val height = namePaint.descent() - namePaint.ascent()
        if (c == null) return height
        val baseline = y - namePaint.ascent()
        val clock = clockText(r.publishedAtMs ?: nowMs, nowMs, zone)
        val time = when {
            !stale -> clock
            r.sleeping -> "last heard $clock, going to sleep"
            else -> "last heard $clock"
        }
        timePaint.color = if (stale) AMBER else DIM
        val shown = ellipsize(time, timePaint, w * 0.7f)
        val timeWidth = timePaint.measureText(shown)
        c.drawText(shown, x + w - timeWidth, baseline, timePaint)
        c.drawText(ellipsize(r.name ?: "Mac", namePaint, w - timeWidth - 8f), x, baseline, namePaint)
        return height
    }

    private fun batteryBox(c: Canvas?, r: MacReport, x: Float, y: Float, w: Float, d: Detail, boxH: Float): Float {
        if (c != null) box(c, x, y, w, boxH)
        val left = x + BOX_PAD
        val inner = w - 2 * BOX_PAD
        var cy = y + BOX_PAD
        val b = r.battery
        if (b == null) {
            cy += line(c, "No battery reading", statePaint, left, cy, inner)
            return cy + BOX_PAD - y
        }
        val level = batteryLevel(b)
        val tint = when (level) {
            -1 -> BLUE
            1 -> AMBER
            2 -> ORANGE
            3 -> RED
            else -> GREEN
        }
        bigPaint.color = if (stale) TERTIARY else if (level >= 2) tint else CREAM
        cy += line(c, "${b.percent}%", bigPaint, left, cy, inner)
        cy += 4f
        if (c != null) {
            rect.set(left, cy, left + inner, cy + BAR)
            fill.color = TRACK
            c.drawRoundRect(rect, BAR / 2, BAR / 2, fill)
            rect.right = left + inner * (b.percent.coerceIn(0, 100) / 100f)
            fill.color = if (stale) TERTIARY else tint
            if (rect.width() > 0) c.drawRoundRect(rect, BAR / 2, BAR / 2, fill)
        }
        cy += BAR + 6f
        statePaint.color = if (stale) TERTIARY else SECONDARY
        val state = batteryStateText(b).takeIf { statePaint.measureText(it) <= inner } ?: batteryStateText(b, short = true)
        cy += line(c, state, statePaint, left, cy, inner)
        val more = batteryDetailText(b)
        if (d.batteryDetail && more != null) {
            cy += 3f
            detailPaint.color = if (stale) TERTIARY else DIM
            cy += line(c, more, detailPaint, left, cy, inner)
        }
        return cy + BOX_PAD - y
    }

    private data class Row(val label: String, val value: String, val short: String, val level: Int, val dot: Boolean = false)

    private fun rows(r: MacReport): List<Row> = listOfNotNull(
        r.network?.let { n ->
            val name = networkName(n)
            val short = if (n.kind == "hotspot") "Hotspot" else name
            when {
                !n.online -> Row("Internet", "Offline · $name", "Offline", 3, dot = true)
                networkLevel(n) == 1 -> Row("Internet", "$name · weak", short, 1, dot = true)
                else -> Row("Internet", name, short, 0, dot = true)
            }
        },
        r.memory?.let { m ->
            val percent = (m.used * 100 / m.total).toInt()
            Row("Memory", "$percent% · ${memoryText(m.used, m.total)}", "$percent%", memoryLevel(m.pressure))
        },
        r.cpu?.let { cpu ->
            val temp = cpu.temp?.let { " · $it°" } ?: ""
            Row("CPU", "${cpu.percent}%$temp", "${cpu.percent}%", cpuLevel(cpu.percent, cpu.temp))
        },
        r.disk?.let { disk -> Row("Disk", "${diskText(disk.free)} free", diskText(disk.free), diskLevel(disk.free)) },
    )

    private fun statsBox(c: Canvas?, r: MacReport, x: Float, y: Float, w: Float, boxH: Float): Float {
        val rows = rows(r)
        val rowH = max(labelPaint.descent() - labelPaint.ascent(), valuePaint.descent() - valuePaint.ascent())
        val natural = 2 * BOX_PAD + rows.size * rowH + (rows.size - 1).coerceAtLeast(0) * ROW_GAP
        if (c == null) return natural
        box(c, x, y, w, boxH)
        val left = x + BOX_PAD
        val inner = w - 2 * BOX_PAD
        // Rows spread out to fill a box made taller by the battery beside it.
        val gap = if (rows.size > 1) max(ROW_GAP, (boxH - 2 * BOX_PAD - rows.size * rowH) / (rows.size - 1)) else 0f
        var cy = y + BOX_PAD
        val labelWidth = rows.maxOfOrNull { labelPaint.measureText(it.label) } ?: 0f
        for (row in rows) {
            val baseline = cy - valuePaint.ascent()
            labelPaint.color = if (stale) TERTIARY else SECONDARY
            c.drawText(row.label, left, baseline, labelPaint)
            val color = if (stale) TERTIARY else when (row.level) {
                3 -> RED
                2 -> ORANGE
                1 -> AMBER
                else -> CREAM
            }
            valuePaint.color = color
            val room = inner - labelWidth - 10f - (if (row.dot) DOT + 5f else 0f)
            val value = if (valuePaint.measureText(row.value) <= room) row.value else ellipsize(row.short, valuePaint, room)
            val valueWidth = valuePaint.measureText(value)
            c.drawText(value, left + inner - valueWidth, baseline, valuePaint)
            if (row.dot) {
                fill.color = if (stale) TERTIARY else when (row.level) {
                    3 -> RED
                    1 -> AMBER
                    else -> GREEN
                }
                val cx = left + inner - valueWidth - 5f - DOT / 2
                val cyDot = baseline + (valuePaint.ascent() + valuePaint.descent()) / 2
                c.drawCircle(cx, cyDot, DOT / 2, fill)
            }
            cy += rowH + gap
        }
        return natural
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

    private fun line(c: Canvas?, text: String, paint: TextPaint, x: Float, y: Float, w: Float): Float {
        c?.drawText(ellipsize(text, paint, w), x, y - paint.ascent(), paint)
        return paint.descent() - paint.ascent()
    }

    private fun ellipsize(text: String, paint: TextPaint, w: Float): String =
        TextUtils.ellipsize(text, paint, w.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()

    private companion object {
        const val PAD = 12f
        const val BOX_PAD = 10f
        const val GAP = 8f
        const val ROW_GAP = 5f
        const val BAR = 6f
        const val DOT = 6f

        const val CREAM = 0xFFF4EFE6.toInt()
        const val TITLE = 0xE6F4EFE6.toInt()
        const val SECONDARY = 0x99F4EFE6.toInt()
        const val TERTIARY = 0x59F4EFE6.toInt()
        const val DIM = 0x80F4EFE6.toInt()
        const val TRACK = 0x24F4EFE6
        const val BOX = 0x0DF4EFE6
        const val BOX_EDGE = 0x12F4EFE6
        /** macOS system colours, as the Mac's own tiles use them. */
        const val GREEN = 0xFF30D158.toInt()
        const val AMBER = 0xFFFFD60A.toInt()
        const val BLUE = 0xFF4C8DF6.toInt()
        const val ORANGE = 0xFFFF9F0A.toInt()
        const val RED = 0xFFFF453A.toInt()
    }
}
