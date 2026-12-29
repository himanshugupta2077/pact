package app.pact.ui.modules

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pact.timers.DayTimers
import app.pact.timers.TimerLine
import app.pact.timers.hoursMinutes
import app.pact.timers.timerWords

/** The three timers, each with what is left, what was used today, and its limit. */
@Composable
fun TimersContent() {
    val lines by DayTimers.lines.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) { lines.forEach { TimerRow(it) } }
    Spacer(Modifier.height(24.dp))
    Text(
        "Counted across the Mac, this phone and the tablet. Calls and chats with people have no timer. The limits are set on the Mac, in the menu bar.",
        style = MaterialTheme.typography.bodyMedium,
        color = scheme.onSurfaceVariant,
    )
}

@Composable
private fun TimerRow(line: TimerLine) {
    val scheme = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val tint = Color(DayTimers.stageColor(line.stage, dark))
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val shape = RoundedCornerShape(6.dp)
            Text(
                line.badge,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
                maxLines = 1,
                color = if (line.running) scheme.background else tint,
                modifier = Modifier
                    .width(48.dp)
                    .clip(shape)
                    .then(if (line.running) Modifier.background(tint) else Modifier.border(1.5.dp, tint, shape))
                    .padding(vertical = 4.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(line.name, style = MaterialTheme.typography.titleMedium, color = scheme.onBackground)
                Text(
                    "${timerWords(line.leftS)} · ${hoursMinutes((line.usedS / 60).toInt())} today",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (line.over) tint else scheme.onSurfaceVariant,
                )
            }
            Text(hoursMinutes(line.limitS / 60), style = MaterialTheme.typography.titleMedium, color = scheme.onBackground)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(scheme.outlineVariant)) {
            val part = (line.usedS / line.limitS).toFloat().coerceIn(0f, 1f)
            if (part > 0f) Box(Modifier.fillMaxWidth(part).height(6.dp).background(tint))
        }
    }
}
