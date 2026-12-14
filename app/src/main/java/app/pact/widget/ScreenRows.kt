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

    /** Stays the same between redraws, so the list keeps its place when it is refilled. */
    val stableId: Long get() = "${kind.ordinal}:$classId:$id".hashCode().toLong()
}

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
 * under it. The widget scrolls, so nothing is left out to make room.
 */
fun screenRows(day: AllDevicesDay, openClass: String?): List<ScreenRow> {
    val rows = ArrayList<ScreenRow>()
    if (day.devices.isNotEmpty()) {
        day.devices.forEach { rows += ScreenRow(ScreenRow.Kind.DEVICE, it.id, it.label, it.seconds) }
        rows += ScreenRow(ScreenRow.Kind.DIVIDER, "", "", 0.0)
    }
    for (part in day.classes) {
        val subs = subBuckets(day, part.id)
        val open = part.id == openClass && subs.isNotEmpty()
        rows += ScreenRow(ScreenRow.Kind.CLASS, part.id, part.name, part.seconds, open = open, canOpen = subs.isNotEmpty())
        if (open) subs.forEach {
            rows += ScreenRow(ScreenRow.Kind.SUB, it.id, it.name, it.seconds, classId = part.id)
        }
    }
    return rows
}
