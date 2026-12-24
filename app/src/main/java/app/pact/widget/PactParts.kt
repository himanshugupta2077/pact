package app.pact.widget

import app.pact.ship.MacMemory
import app.pact.ship.MacNap
import app.pact.ship.MacReport
import app.pact.ship.RemoteState
import app.pact.ship.napText
import java.time.ZoneId

/** The parts of the Pact widget. A short widget keeps the remote; more height adds the rest. */
enum class PactPart { HEADER, STATS, GAUGES, MEDIA, VOLUME }

/** Heights (dp) from which each set of parts fits, at the phone's larger font. The stats line gives way to the gauges. */
val PACT_STEPS: List<Pair<Float, Set<PactPart>>> = listOf(
    0f to setOf(PactPart.MEDIA, PactPart.VOLUME),
    142f to setOf(PactPart.HEADER, PactPart.MEDIA, PactPart.VOLUME),
    172f to setOf(PactPart.HEADER, PactPart.STATS, PactPart.MEDIA, PactPart.VOLUME),
    232f to setOf(PactPart.HEADER, PactPart.GAUGES, PactPart.MEDIA, PactPart.VOLUME),
)

/** The parts for a widget [heightDp] tall. */
fun pactParts(heightDp: Float): Set<PactPart> = PACT_STEPS.last { heightDp >= it.first }.second

/**
 * A run of text and how it is coloured: [CREAM], [DIM] and [SECONDARY] for plain text; 1 amber,
 * 2 orange, 3 red, -1 blue, 4 green as in the Mac widget.
 */
data class Piece(val text: String, val tone: Int = SECONDARY) {
    companion object {
        const val CREAM = 10
        const val SECONDARY = 11
        const val DIM = 12
        const val FAINT = 13
        const val GREEN = 4
    }
}

/** What the media part says: the title line, the line under it, and whether it is greyed. */
data class MediaText(val title: String, val under: List<Piece>, val grey: Boolean)

/** Media and volume older than this are greyed with the time: the widget only redraws when Pact asks. */
const val REMOTE_OLD_MS = 2 * 60_000L

/**
 * The header: the network (status dot and name, or when the Mac was last heard), whether to show
 * the Wi-Fi icon, and the battery as a percentage with the level and charging for its icon.
 */
data class MacHeader(
    val net: List<Piece>,
    val wifi: Boolean = false,
    val battery: List<Piece> = emptyList(),
    val percent: Int? = null,
    val batteryTone: Int = Piece.CREAM,
    val charging: Boolean = false,
)

fun macHeader(report: MacReport?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), nap: MacNap? = null): MacHeader {
    if (nap != null) return MacHeader(listOf(Piece("Asleep", Piece.CREAM)))
    if (report?.publishedAtMs == null) return MacHeader(listOf(Piece("waiting for the Mac", Piece.DIM)))
    if (macStale(report, nowMs)) {
        val clock = clockText(report.publishedAtMs, nowMs, zone)
        return MacHeader(listOf(Piece(if (report.sleeping) "asleep since $clock" else "last heard $clock", 1)))
    }
    val net = ArrayList<Piece>()
    var wifi = false
    report.network?.let { n ->
        val level = networkLevel(n)
        wifi = n.kind == "wifi" || n.kind == "hotspot"
        net += Piece("● ", if (level == 3) 3 else if (level == 1) 1 else Piece.GREEN)
        val name = if (n.kind == "hotspot") "Hotspot" else networkName(n)
        net += Piece(if (n.online) name else "Offline", if (level == 3) 3 else Piece.SECONDARY)
    }
    val b = report.battery ?: return MacHeader(net, wifi)
    val level = batteryLevel(b)
    val tone = if (level == 0) Piece.CREAM else level
    return MacHeader(net, wifi, listOf(Piece("${b.percent}%", tone)), b.percent, tone, charging = b.state == "charging")
}

/** "MacBook Air" from "Himanshu’s MacBook Air": the owner's name adds nothing on his own phone. */
fun macShortName(name: String?): String {
    val full = name?.trim().orEmpty().ifEmpty { return "Mac" }
    val short = full.replace(Regex("^.+?[’']s\\s+"), "")
    return short.ifEmpty { full }
}

/** CPU, memory and disk, one column each ("CPU 12% · 48°"), values coloured as in the Mac widget; empty for a missing one. */
fun macStatColumns(report: MacReport?, nowMs: Long): List<List<Piece>> {
    if (report?.publishedAtMs == null) return listOf(emptyList(), emptyList(), emptyList())
    val stale = macStale(report, nowMs)
    fun column(label: String, value: String, level: Int) =
        listOf(Piece("$label ", Piece.DIM), Piece(value, if (stale) Piece.DIM else if (level == 0) Piece.CREAM else level))
    return listOf(
        report.cpu?.let { column("CPU", "${it.percent}%" + (it.temp?.let { t -> " · $t°" } ?: ""), cpuLevel(it.percent, it.temp)) }.orEmpty(),
        report.memory?.let { column("Memory", "${memoryPercent(it)}%", memoryLevel(it.pressure)) }.orEmpty(),
        report.disk?.let { column("Disk", diskText(it.free), diskLevel(it.free)) }.orEmpty(),
    )
}

/** Memory in use, rounded as the Mac's menu bar rounds it. */
fun memoryPercent(m: MacMemory): Int = Math.round(m.used * 100.0 / m.total).toInt()

/**
 * One gauge of the menu bar's System tile: a ring for a share, a thermometer for a temperature.
 * [fraction] is how full it is drawn; [level] is 0 calm, 2 orange, 3 red; [grey] for an old reading.
 */
data class Gauge(
    val value: String,
    val title: String,
    val detail: String,
    val fraction: Float,
    val level: Int,
    val thermometer: Boolean,
    val grey: Boolean,
)

/** CPU load, memory, CPU and GPU temperature, in the order, wording and colour steps of the Mac's System tile. */
fun macGauges(report: MacReport?, nowMs: Long): List<Gauge> {
    val grey = report == null || macStale(report, nowMs)
    fun ring(percent: Int?, title: String, detail: String, level: Int) =
        Gauge(percent?.let { "$it%" } ?: "–", title, detail, (percent ?: 0).coerceIn(0, 100) / 100f, level, false, grey)
    fun heat(temp: Int?, title: String) = Gauge(
        temp?.let { "$it°" } ?: "–", title, "temp",
        // 20° to 110°, where Apple chips throttle hard.
        temp?.let { ((it - 20) / 90f).coerceIn(0f, 1f) } ?: 0f,
        when { temp == null -> 0; temp >= 95 -> 3; temp >= 80 -> 2; else -> 0 }, true, grey,
    )
    val load = report?.cpu?.percent
    val memory = report?.memory
    val used = memory?.let { memoryPercent(it) }
    return listOf(
        ring(load, "CPU", "load", when { load == null -> 0; load >= 90 -> 3; load >= 70 -> 2; else -> 0 }),
        ring(
            used, "Memory", memory?.let { memoryText(it.used, it.total) } ?: "–",
            when {
                memory?.pressure == "critical" -> 3
                memory?.pressure == "warning" -> 2
                (used ?: 0) >= 90 -> 3
                else -> 0
            },
        ),
        heat(report?.cpu?.temp, "CPU"),
        heat(report?.gpu?.temp, "GPU"),
    )
}

/** The title and the line under it, from the remote's state and how the last ask went. */
fun mediaText(
    state: RemoteState?,
    configured: Boolean,
    unreachable: Boolean,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    nap: MacNap? = null,
): MediaText {
    if (nap != null) return MediaText("The Mac is asleep", listOf(Piece(napText(nap) { clockText(it, nowMs, zone) }, Piece.DIM)), grey = true)
    if (!configured) return MediaText("Mac remote", listOf(Piece("Not set up on this phone", Piece.DIM)), grey = true)
    if (state == null) {
        return if (unreachable) MediaText("Mac remote", listOf(Piece("Mac not reachable · tap to try again", 1)), grey = true)
        else MediaText("Mac remote", listOf(Piece("Asking the Mac…", Piece.DIM)), grey = true)
    }
    val now = state.now
    val title = now?.title ?: "Nothing playing"
    val by = when {
        now == null -> state.output ?: "The Mac is quiet"
        else -> listOfNotNull(now.artist, now.app).joinToString(" · ").ifEmpty { "Playing" }
    }
    if (unreachable) return MediaText(title, listOf(Piece("Mac not reachable · tap to try again", 1)), grey = true)
    if (nowMs - state.fetchedAtMs > REMOTE_OLD_MS) {
        return MediaText(title, listOf(Piece(by, Piece.DIM), Piece(" · as of ${clockText(state.fetchedAtMs, nowMs, zone)}", 1)), grey = true)
    }
    if (!state.keys && now != null) return MediaText(title, listOf(Piece("Media keys need Accessibility on the Mac", 1)), grey = false)
    return MediaText(title, listOf(Piece(by, Piece.SECONDARY)), grey = false)
}

/** "62%", "Muted", or a dash for an output without volume. */
fun volumeLabel(state: RemoteState?): String = when {
    state?.volume == null -> "—"
    state.muted -> "Muted"
    else -> "${Math.round(state.volume * 100)}%"
}
