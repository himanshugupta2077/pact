package app.pact.ui.home

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pact.PactApp
import app.pact.enforce.KillSwitch
import app.pact.life.Area
import app.pact.life.DateSync
import app.pact.life.Dates
import app.pact.life.ImportantDate
import app.pact.life.Repeat
import app.pact.life.Ring
import app.pact.life.Upcoming
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Calm
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Paper
import app.pact.ui.theme.Rust
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The gear: blue while the payment switch has things off on purpose, red when something is really missing. */
enum class GearState { FINE, PAYMENT, MISSING }

fun gearState(permissionsMissing: Boolean, accessibilityMissingOnly: Boolean, killOn: Boolean): GearState = when {
    killOn && (!permissionsMissing || accessibilityMissingOnly) -> GearState.PAYMENT
    permissionsMissing -> GearState.MISSING
    else -> GearState.FINE
}

/** How soon: red for today and tomorrow, amber inside a week, grey after that. */
fun soonColor(daysLeft: Int): Color = when {
    daysLeft <= 1 -> Danger
    daysLeft <= 7 -> Amber
    else -> Color(0xFF8A8276)
}

/** "Sat 2 Jan · Job · every year"; without the part of life when [area] is off. */
fun dateLine(date: ImportantDate, on: LocalDate, today: LocalDate, area: Boolean = true): String = listOfNotNull(
    Dates.day(on, today),
    date.area.label.takeIf { area },
    date.repeat.takeIf { it != Repeat.NEVER }?.label?.lowercase(),
).joinToString(" · ")

/** "Tomorrow · every week": when a reminder next rings, beside its time. */
fun ringLine(ring: Ring, today: LocalDate): String = listOfNotNull(
    Dates.dayWord(ring.at.toLocalDate(), today),
    ring.date.repeat.takeIf { it != Repeat.NEVER }?.label?.lowercase(),
).joinToString(" · ")

/**
 * What Pact opens on: a dashboard of what matters. The important dates and the reminders share
 * the page; each takes its part of the room and scrolls inside it.
 */
@Composable
fun HomeScreen(
    permissionsMissing: Boolean,
    accessibilityMissingOnly: Boolean,
    onOpenSettings: () -> Unit,
    onOpenDate: (String) -> Unit,
    onNewDate: () -> Unit,
    onNewReminder: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as PactApp
    val scheme = MaterialTheme.colorScheme
    var killOn by remember { mutableStateOf(KillSwitch.isOn(context)) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    val today = now.toLocalDate()
    var unsentSince by remember { mutableLongStateOf(DateSync.unsentSince(context)) }
    val all by app.dates.dates.collectAsStateWithLifecycle()
    val dates = remember(all) { all.filter { !it.isReminder } }
    val reminders = remember(all) { all.filter { it.isReminder } }
    LifecycleResumeEffect(Unit) {
        killOn = KillSwitch.isOn(context)
        now = LocalDateTime.now()
        unsentSince = DateSync.unsentSince(context)
        // Picks up dates the Mac left since the last look.
        app.scope.launch { runCatching { DateSync.run(app) } }
        onPauseOrDispose { }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("PACT", style = MaterialTheme.typography.labelSmall, color = Rust)
            Text(
                "  ·  " + Dates.day(today, today).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onOpenSettings) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = when (gearState(permissionsMissing, accessibilityMissingOnly, killOn)) {
                        GearState.PAYMENT -> Calm
                        GearState.MISSING -> Danger
                        GearState.FINE -> scheme.onBackground
                    },
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val room = maxHeight
            Column {
                // The dates take the room the reminders leave. The reminders are as tall as they
                // need to be, up to a share of the page; with no dates, the page is theirs.
                DatesSection(
                    all = dates,
                    today = today,
                    unsentSince = unsentSince,
                    onOpenDate = onOpenDate,
                    onNewDate = onNewDate,
                    modifier = if (dates.isEmpty()) Modifier else Modifier.weight(1f),
                )
                RemindersSection(
                    all = reminders,
                    now = now,
                    onOpen = onOpenDate,
                    onNew = onNewReminder,
                    modifier = when {
                        reminders.isEmpty() -> Modifier
                        dates.isEmpty() -> Modifier.weight(1f)
                        else -> Modifier.heightIn(max = room * REMINDERS_SHARE)
                    },
                )
            }
        }
    }
}

/** The most of the page the reminders take when there are dates too. */
private const val REMINDERS_SHARE = 0.45f

private fun prefs(context: Context) = context.getSharedPreferences("pact_dates", Context.MODE_PRIVATE)

@Composable
private fun DatesSection(
    all: List<ImportantDate>,
    today: LocalDate,
    unsentSince: Long,
    onOpenDate: (String) -> Unit,
    onNewDate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    // The filter stays as he left it.
    var area by remember { mutableStateOf(Area.byId(prefs(context).getString("area", null))) }
    var pastOpen by rememberSaveable { mutableStateOf(false) }
    val upcoming = remember(all, today, area) { Dates.upcoming(all, today, area) }
    val past = remember(all, today, area) { Dates.past(all, today, area) }
    // The part of life is on a row only when the rows differ in it: it is the first thing a
    // narrow row would otherwise cut the repeat for.
    val mixed = area == null && all.any { it.area != all.first().area }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Important dates",
                style = MaterialTheme.typography.headlineMedium,
                color = scheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onNewDate) {
                Icon(Icons.Outlined.Add, contentDescription = "Add a date", tint = Rust)
            }
        }
        if (all.isEmpty()) {
            NoDatesYet(onNewDate)
            return@Column
        }
        Row(
            modifier = Modifier.padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val counts = remember(all, today) {
                (listOf<Area?>(null) + Area.entries).associateWith { a -> all.count { a == null || it.area == a } }
            }
            for (choice in listOf<Area?>(null) + Area.entries) {
                FilterChip(
                    selected = area == choice,
                    onClick = {
                        area = choice
                        prefs(context).edit().putString("area", choice?.id).apply()
                    },
                    label = { Text("${choice?.label ?: "All"} ${counts[choice]}") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Rust.copy(alpha = 0.18f),
                        selectedLabelColor = scheme.onBackground,
                    ),
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        ) {
            if (upcoming.isEmpty()) item {
                Text(
                    "Nothing coming up${area?.let { " under ${it.label}" } ?: ""}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                )
            }
            upcoming.firstOrNull()?.let { next ->
                item(key = "next") {
                    NextDate(next, today, mixed, onClick = { onOpenDate(next.date.id) })
                    Spacer(Modifier.height(12.dp))
                }
            }
            val rest = upcoming.drop(1)
            itemsIndexed(rest, key = { _, it -> it.date.id }) { i, item ->
                DateRow(
                    title = item.date.title,
                    line = dateLine(item.date, item.on, today, mixed),
                    note = item.date.note,
                    daysLeft = item.daysLeft,
                    first = i == 0,
                    last = i == rest.lastIndex,
                    onClick = { onOpenDate(item.date.id) },
                )
            }
            if (past.isNotEmpty()) {
                item(key = "past") { PastToggle(past.size, pastOpen, "dates") { pastOpen = !pastOpen } }
                if (pastOpen) itemsIndexed(past, key = { _, it -> "past-" + it.id }) { i, date ->
                    DateRow(
                        title = date.title,
                        line = dateLine(date, date.date, today, mixed),
                        note = date.note,
                        daysLeft = null,
                        first = i == 0,
                        last = i == past.lastIndex,
                        onClick = { onOpenDate(date.id) },
                    )
                }
            }
            // Quiet unless a day has gone by with changes that exist only on this phone.
            if (unsentSince > 0L && System.currentTimeMillis() - unsentSince > 24 * 3_600_000L) item(key = "unsent") {
                val since = Instant.ofEpochMilli(unsentSince).atZone(ZoneId.systemDefault()).toLocalDate()
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Amber))
                    Spacer(Modifier.size(10.dp))
                    Text(
                        "Changes since ${Dates.day(since, today)} are only on this phone. Pact hasn't reached your server.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The reminders: things to do at a time, the next to ring first. */
@Composable
private fun RemindersSection(
    all: List<ImportantDate>,
    now: LocalDateTime,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val today = now.toLocalDate()
    var pastOpen by rememberSaveable { mutableStateOf(false) }
    val rings = remember(all, now) { Dates.rings(all, now) }
    val past = remember(all, today) { Dates.past(all, today) }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Reminders",
                style = MaterialTheme.typography.headlineMedium,
                color = scheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onNew) {
                Icon(Icons.Outlined.Add, contentDescription = "Add a reminder", tint = Rust)
            }
        }
        if (all.isEmpty()) {
            Text(
                "Things to do at a time: a call, a bill, a wish at midnight.",
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 24.dp),
            )
            return@Column
        }
        LazyColumn(
            // Only as tall as its rows, so a short list doesn't hold room the dates could use.
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            if (rings.isEmpty()) item {
                Text(
                    "Nothing left to ring.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                )
            }
            itemsIndexed(rings, key = { _, it -> it.date.id }) { i, ring ->
                DateRow(
                    title = ring.date.title,
                    line = ringLine(ring, today),
                    note = ring.date.note,
                    // One that rang and won't again is as quiet as a past date.
                    daysLeft = if (ring.rang) null else ChronoUnit.DAYS.between(today, ring.at.toLocalDate()).toInt(),
                    first = i == 0,
                    last = i == rings.lastIndex,
                    onClick = { onOpen(ring.date.id) },
                    trailing = Dates.clock(ring.at.toLocalTime()),
                )
            }
            if (past.isNotEmpty()) {
                item(key = "past") { PastToggle(past.size, pastOpen, "reminders") { pastOpen = !pastOpen } }
                if (pastOpen) itemsIndexed(past, key = { _, it -> "past-" + it.id }) { i, date ->
                    DateRow(
                        title = date.title,
                        line = Dates.day(date.date, today),
                        note = date.note,
                        daysLeft = null,
                        first = i == 0,
                        last = i == past.lastIndex,
                        onClick = { onOpen(date.id) },
                        trailing = date.time?.let { Dates.clock(it) },
                    )
                }
            }
        }
    }
}

/** "Past 3": opens and closes the ones that are over. */
@Composable
private fun PastToggle(count: Int, open: Boolean, what: String, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .padding(top = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Past $count",
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (open) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
            contentDescription = if (open) "Hide past $what" else "Show past $what",
            tint = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NoDatesYet(onNewDate: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
        Text(
            "Birthdays, deadlines, renewals: the days I don't want to arrive unprepared for.",
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onNewDate,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Rust, contentColor = Paper),
        ) {
            Text("Add the first date", color = Paper)
        }
    }
}

/** The next date, large: the day count is the one thing to read from across the room. */
@Composable
private fun NextDate(next: Upcoming, today: LocalDate, area: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val soon = next.daysLeft <= 1
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(soonColor(next.daysLeft)))
            Spacer(Modifier.size(8.dp))
            Text("NEXT", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                if (next.daysLeft > 1) next.daysLeft.toString() else Dates.countdown(next.daysLeft),
                style = MaterialTheme.typography.displayLarge,
                color = if (soon) Rust else scheme.onBackground,
            )
            if (next.daysLeft > 1) {
                Text(
                    "days",
                    style = MaterialTheme.typography.titleLarge,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, bottom = 9.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(next.date.title, style = MaterialTheme.typography.titleLarge, color = scheme.onBackground)
        Spacer(Modifier.height(2.dp))
        Text(dateLine(next.date, next.on, today, area), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        if (next.date.note.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                next.date.note.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onBackground,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * One date or reminder in a list. [daysLeft] is null for one that is over. On the right is the
 * count of days, or [trailing] when given (a reminder's time).
 */
@Composable
private fun DateRow(
    title: String,
    line: String,
    note: String,
    daysLeft: Int?,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
    trailing: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(scheme.surface)
            .clickable(onClick = onClick),
    ) {
        if (!first) {
            Box(Modifier.padding(start = 44.dp).fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
        }
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (daysLeft == null) scheme.outlineVariant else soonColor(daysLeft)),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (daysLeft == null) scheme.onSurfaceVariant else scheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                // Cut with dots, never by dropping a whole word: "every" alone reads wrong.
                Text(
                    line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                if (note.isNotBlank()) {
                    Text(
                        note.trim().lineSequence().first(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Text(
                    trailing,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (daysLeft == null) scheme.onSurfaceVariant else scheme.onBackground,
                    maxLines = 1,
                )
            } else if (daysLeft != null) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = scheme.onBackground)) {
                            append(if (daysLeft > 1) daysLeft.toString() else Dates.countdown(daysLeft))
                        }
                        if (daysLeft > 1) append(" days")
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
