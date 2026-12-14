package app.pact.widget

import app.pact.ship.AllDevicesDay

/** One line of the screen-time widget, under the total. */
data class ScreenRow(
    val kind: Kind,
    val id: String,
    val name: String,
    val seconds: Double,
    /** For a class: its sub-buckets are showing. */
    val open: Boolean = false,
    /** For a class: it has sub-buckets to show. */
    val canOpen: Boolean = false,
    /** For a sub-bucket: the class it sits under. */
    val classId: String = "",
) {
    enum class Kind { DEVICE, DIVIDER, CLASS, SUB }
}

/** Row heights in dp, at the phone's font size. */
data class RowHeights(val device: Float, val divider: Float, val klass: Float, val sub: Float)

/**
 * One class's sub-buckets with a minute or more today, biggest first. Time sorted onto the
 * class itself, not a sub-bucket, reads "Other".
 */
fun subBuckets(day: AllDevicesDay, classId: String): List<AllDevicesDay.Bucket> =
    day.buckets.filter { it.classId == classId && it.seconds >= 60 }
        .sortedByDescending { it.seconds }
        .map { if (it.id == classId) it.copy(name = "Other") else it }

/**
 * The lines under the total: each device, then each class, with the open class's sub-buckets
 * under it. [room] is the height left for them in dp; 0 means unknown, so everything shows.
 * When the open class does not fit, the devices step aside first, then the smallest
 * sub-buckets fold into one "N more" line. Nothing is ever cut off mid-row.
 */
fun screenRows(day: AllDevicesDay, openClass: String?, room: Float, heights: RowHeights): List<ScreenRow> {
    val unlimited = room <= 0f
    val classesHeight = day.classes.size * heights.klass
    if (!unlimited && classesHeight > room) return emptyList()
    val devicesHeight = if (day.devices.isEmpty()) 0f else day.devices.size * heights.device + heights.divider
    val subs = openClass?.takeIf { id -> day.classes.any { it.id == id } }?.let { subBuckets(day, it) }.orEmpty()

    fun subsThatFit(withDevices: Boolean): Int =
        if (unlimited) subs.size
        else ((room - classesHeight - (if (withDevices) devicesHeight else 0f)) / heights.sub).toInt()

    var showDevices = day.devices.isNotEmpty() && (unlimited || classesHeight + devicesHeight <= room)
    if (showDevices && subsThatFit(true) < subs.size) showDevices = false
    val shownSubs = fold(subs, subsThatFit(showDevices))

    val rows = ArrayList<ScreenRow>()
    if (showDevices) {
        day.devices.forEach { rows += ScreenRow(ScreenRow.Kind.DEVICE, it.id, it.label, it.seconds) }
        rows += ScreenRow(ScreenRow.Kind.DIVIDER, "", "", 0.0)
    }
    for (part in day.classes) {
        val open = part.id == openClass && shownSubs.isNotEmpty()
        val canOpen = open || day.buckets.any { it.classId == part.id && it.seconds >= 60 }
        rows += ScreenRow(ScreenRow.Kind.CLASS, part.id, part.name, part.seconds, open = open, canOpen = canOpen)
        if (open) shownSubs.forEach {
            rows += ScreenRow(ScreenRow.Kind.SUB, it.id, it.name, it.seconds, classId = part.id)
        }
    }
    return rows
}

/** The first [fit] lines of [subs]; when some are left out, the last line sums them as "N more". */
private fun fold(subs: List<AllDevicesDay.Bucket>, fit: Int): List<AllDevicesDay.Bucket> {
    if (subs.size <= fit) return subs
    if (fit < 2) return subs.take(fit.coerceAtLeast(0))
    val rest = subs.drop(fit - 1)
    return subs.take(fit - 1) + AllDevicesDay.Bucket("", "${rest.size} more", subs.first().classId, rest.sumOf { it.seconds })
}
