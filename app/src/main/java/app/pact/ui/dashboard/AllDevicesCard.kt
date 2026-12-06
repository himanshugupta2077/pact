package app.pact.ui.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pact.ship.AllDevicesDay
import app.pact.ship.shortDuration
import app.pact.ui.theme.Calm
import app.pact.ui.theme.InkLine
import app.pact.ui.theme.Rust
import app.pact.ui.theme.Sage
import java.text.DateFormat
import java.time.Duration
import java.time.OffsetDateTime
import java.util.Date

/** Today on every device that uploads: the total, the split by class, and each device. */
@Composable
fun AllDevicesCard(day: AllDevicesDay?) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .padding(horizontal = 20.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surface)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (day == null || day.isToday) "ALL DEVICES" else "ALL DEVICES · ${day.day}",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (day != null && day.fetchedAtMs > 0) {
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(day.fetchedAtMs)),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        if (day == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Nothing yet. It fills in after the next upload, when Tailscale is connected.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
            return@Column
        }
        Text(shortDuration(day.totalSeconds), style = MaterialTheme.typography.displayLarge, color = scheme.onSurface)

        val shown = day.classes.filter { it.seconds > 0 }
        val total = shown.sumOf { it.seconds }.coerceAtLeast(1.0)
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(scheme.surfaceVariant),
        ) {
            shown.forEach { part ->
                Box(Modifier.weight((part.seconds / total).toFloat().coerceAtLeast(0.001f)).fillMaxHeight().background(classColor(part.id)))
            }
        }
        Spacer(Modifier.height(10.dp))
        day.classes.forEach { part ->
            val isTimePass = part.id == "time-pass"
            val subs = day.topBuckets(part.id).filter { it.id != part.id }
            Row(modifier = Modifier.padding(top = 3.dp, bottom = if (subs.isEmpty()) 3.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(classColor(part.id)))
                Text(part.name, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, modifier = Modifier.padding(start = 10.dp).weight(1f))
                Text(
                    if (isTimePass) "${shortDuration(part.seconds)} of ${shortDuration(day.timePassLimitSeconds)}" else shortDuration(part.seconds),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isTimePass) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isTimePass && part.seconds > day.timePassLimitSeconds) Rust else scheme.onSurface,
                )
            }
            if (subs.isNotEmpty()) {
                Text(
                    subs.joinToString("  ·  ") { "${it.name} ${shortDuration(it.seconds)}" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 18.dp, bottom = 4.dp),
                )
            }
        }

        if (day.devices.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            day.devices.forEach { device ->
                Row(modifier = Modifier.padding(vertical = 2.dp)) {
                    Text(device.label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    val age = if (day.isToday) staleness(device.updatedAt) else null
                    Text(
                        shortDuration(device.seconds) + (age?.let { "  ·  $it" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun classColor(id: String): Color = when (id) {
    "work" -> Calm
    "time-pass" -> Rust
    "personal" -> Sage
    else -> InkLine
}

/** "updated 3h ago" once a device has been quiet for over an hour. */
private fun staleness(updatedAt: String?): String? {
    val at = updatedAt?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() } ?: return null
    val minutes = Duration.between(at, OffsetDateTime.now()).toMinutes()
    if (minutes < 60) return null
    return "updated ${shortDuration(minutes * 60.0)} ago"
}
