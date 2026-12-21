package app.pact.widget

import app.pact.ship.AllDevicesDay
import app.pact.ship.MacNap
import app.pact.ship.MacReport
import app.pact.ship.RemoteState
import app.pact.ship.napText
import app.pact.ship.shortDuration
import java.time.ZoneId

/** The parts of the Pact widget. A short widget keeps the remote; more height adds the rest. */
enum class PactPart { HEADER, STATS, MEDIA, VOLUME, SCREEN, CLASSES }

/** Heights (dp) from which each set of parts fits, at the phone's larger font. */
val PACT_STEPS: List<Pair<Float, Set<PactPart>>> = listOf(
    0f to setOf(PactPart.MEDIA, PactPart.VOLUME),
    142f to setOf(PactPart.HEADER, PactPart.MEDIA, PactPart.VOLUME),
    196f to setOf(PactPart.HEADER, PactPart.MEDIA, PactPart.VOLUME, PactPart.SCREEN),
    250f to PactPart.entries.toSet(),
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
        report.memory?.let { column("Memory", "${it.used * 100 / it.total}%", memoryLevel(it.pressure)) }.orEmpty(),
        report.disk?.let { column("Disk", diskText(it.free), diskLevel(it.free)) }.orEmpty(),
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

/** "Mac 3h 40m · Phone 1h 20m": devices with a minute or more, busiest first. */
fun devicesText(day: AllDevicesDay?): String {
    if (day == null) return "Waiting for the first sync"
    return day.devices.filter { it.seconds >= 60 }.sortedByDescending { it.seconds }
        .joinToString(" · ") { "${it.label} ${shortDuration(it.seconds)}" }
}

/** The split bar in thousandths: Work, then Work plus Personal; the rest is Time-pass. Null with nothing sorted yet. */
fun splitParts(day: AllDevicesDay?): Pair<Int, Int>? {
    val classes = day?.classes ?: return null
    val total = classes.sumOf { it.seconds }
    if (total < 60) return null
    val work = classes.filter { it.id == "work" }.sumOf { it.seconds }
    val personal = classes.filter { it.id == "personal" }.sumOf { it.seconds }
    return (work / total * 1000).toInt() to ((work + personal) / total * 1000).toInt()
}

/** One column per class, up to three: "■ Work" then its time on the next line. The square is the shade of its part of the bar. */
fun classColumns(day: AllDevicesDay?): List<List<Piece>> = day?.classes.orEmpty().take(3).map { part ->
    val shade = when (part.id) {
        "work" -> Piece.CREAM
        "personal" -> Piece.SECONDARY
        else -> Piece.FAINT
    }
    listOf(Piece("■\u2009", shade), Piece(part.name + "\n", Piece.DIM), Piece(shortDuration(part.seconds), Piece.CREAM))
}
