package app.pact.ui.home

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import app.pact.life.Finance
import app.pact.life.FinanceSync
import app.pact.life.Finances
import app.pact.life.Health
import app.pact.life.ImportantDate
import app.pact.life.Money
import app.pact.life.Ring
import app.pact.ui.finance.FundBar
import app.pact.ui.finance.HealthPill
import app.pact.ui.finance.asOfLine
import app.pact.ui.finance.healthColor
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Calm
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.Sage
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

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

/**
 * What is on the right of a reminder's row: its time when it rings today, otherwise how long is
 * left. The number and its word, as [Dates.timeLeft] gives them.
 */
fun ringLeft(ring: Ring, today: LocalDate): Pair<String, String> {
    val days = ChronoUnit.DAYS.between(today, ring.at.toLocalDate()).toInt()
    return if (days <= 0 || ring.rang) "" to Dates.clock(ring.at.toLocalTime()) else Dates.timeLeft(days)
}

/** One line of the dates cube. [daysLeft] is null for a reminder that already rang today. */
data class HomeRow(val id: String, val title: String, val left: Pair<String, String>, val daysLeft: Int?, val reminder: Boolean)

/**
 * The dates and the reminders as one list, the nearest first: a reminder is a date with a time.
 * A day comes before the times in it. Reminders that rang today and won't again are last.
 */
fun homeRows(all: List<ImportantDate>, now: LocalDateTime, area: Area? = null): List<HomeRow> {
    val today = now.toLocalDate()
    val shown = all.filter { area == null || it.area == area }
    val rings = Dates.rings(shown.filter { it.isReminder }, now)
    val coming = Dates.upcoming(shown.filter { !it.isReminder }, today).map {
        it.on.atStartOfDay() to HomeRow(it.date.id, it.date.title, Dates.timeLeft(it.daysLeft), it.daysLeft, reminder = false)
    } + rings.filter { !it.rang }.map {
        it.at to HomeRow(it.date.id, it.date.title, ringLeft(it, today), ChronoUnit.DAYS.between(today, it.at.toLocalDate()).toInt(), reminder = true)
    }
    return coming.sortedBy { it.first }.map { it.second } +
        rings.filter { it.rang }.map { HomeRow(it.date.id, it.date.title, ringLeft(it, today), null, reminder = true) }
}

/**
 * What Pact opens on: a dashboard of what matters, in two cubes. The important dates (with the
 * reminders inside) take the top half or more; finance takes what it needs, up to half. Each
 * shows the short form: a name and how much time or money is left. The rest is one tap in.
 */
@Composable
fun HomeScreen(
    permissionsMissing: Boolean,
    accessibilityMissingOnly: Boolean,
    onOpenSettings: () -> Unit,
    onOpenDate: (String) -> Unit,
    onNewDate: () -> Unit,
    onNewReminder: () -> Unit,
    onOpenFinance: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as PactApp
    val scheme = MaterialTheme.colorScheme
    var killOn by remember { mutableStateOf(KillSwitch.isOn(context)) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    val today = now.toLocalDate()
    var unsentSince by remember { mutableLongStateOf(DateSync.unsentSince(context)) }
    val all by app.dates.dates.collectAsStateWithLifecycle()
    val finance by app.finance.finance.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        killOn = KillSwitch.isOn(context)
        now = LocalDateTime.now()
        unsentSince = DateSync.unsentSince(context)
        // Picks up what the Mac left since the last look: dates, and newer finance numbers.
        app.scope.launch {
            runCatching { DateSync.run(app) }
            runCatching { FinanceSync.run(app) }
        }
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
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            val room = maxHeight
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DatesCube(
                    all = all,
                    now = now,
                    unsentSince = unsentSince,
                    onOpen = onOpenDate,
                    onNewDate = onNewDate,
                    onNewReminder = onNewReminder,
                    modifier = Modifier.weight(1f),
                )
                FinanceCube(finance, today, onOpenFinance, Modifier.heightIn(max = room * FINANCE_SHARE))
            }
        }
    }
}

/** The most of the page finance takes; the dates have the rest, so half or more. */
private const val FINANCE_SHARE = 0.5f

private fun prefs(context: Context) = context.getSharedPreferences("pact_dates", Context.MODE_PRIVATE)

/** One block of the dashboard. */
@Composable
private fun Cube(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/** A cube's name, with what belongs beside it on the right. */
@Composable
private fun CubeTitle(title: String, end: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
        end()
    }
}

/**
 * The important dates, reminders among them: for each, its name and how long is left.
 * Everything else about one (the day, the repeat, the note) is on its own page.
 */
@Composable
private fun DatesCube(
    all: List<ImportantDate>,
    now: LocalDateTime,
    unsentSince: Long,
    onOpen: (String) -> Unit,
    onNewDate: () -> Unit,
    onNewReminder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val today = now.toLocalDate()
    // The filter stays as he left it, and is offered only when there are two parts of life to tell apart.
    var picked by remember { mutableStateOf(Area.byId(prefs(context).getString("area", null))) }
    val mixed = all.any { it.area != all.first().area }
    val area = picked.takeIf { mixed }
    var pastOpen by rememberSaveable { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val rows = remember(all, now, area) { homeRows(all, now, area) }
    val past = remember(all, today, area) { Dates.past(all, today, area) }

    Cube(modifier) {
        CubeTitle("Important dates") {
            Box {
                IconButton(onClick = { adding = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = "Add a date or a reminder", tint = Rust)
                }
                DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                    AddChoice("A date", "A birthday, a deadline, a renewal") {
                        adding = false
                        onNewDate()
                    }
                    AddChoice("A reminder", "Something to do at a time") {
                        adding = false
                        onNewReminder()
                    }
                }
            }
        }
        if (mixed) Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val counts = remember(all) {
                (listOf<Area?>(null) + Area.entries).associateWith { a -> all.count { a == null || it.area == a } }
            }
            for (choice in listOf<Area?>(null) + Area.entries) {
                FilterChip(
                    selected = area == choice,
                    onClick = {
                        picked = choice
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
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
            if (rows.isEmpty()) item(key = "nothing") {
                Hint(
                    when {
                        all.isEmpty() -> "Birthdays, deadlines, renewals, and things to do at a time. Tap + to add the first."
                        else -> "Nothing coming up${area?.let { " under ${it.label}" } ?: ""}."
                    },
                )
            }
            itemsIndexed(rows, key = { _, it -> it.id }) { i, row ->
                // One that rang and won't again is as quiet as a past date.
                ThingRow(row.title, row.left, row.daysLeft?.let { soonColor(it) }, hollow = row.reminder, divider = i > 0) { onOpen(row.id) }
            }
            if (past.isNotEmpty()) {
                item(key = "past") { PastToggle(past.size, pastOpen) { pastOpen = !pastOpen } }
                if (pastOpen) itemsIndexed(past, key = { _, it -> "past-" + it.id }) { i, date ->
                    ThingRow(date.title, "" to Dates.day(date.date, today), null, hollow = date.isReminder, divider = i > 0) { onOpen(date.id) }
                }
            }
            // Quiet unless a day has gone by with changes that exist only on this phone.
            if (unsentSince > 0L && System.currentTimeMillis() - unsentSince > 24 * 3_600_000L) item(key = "unsent") {
                val since = Instant.ofEpochMilli(unsentSince).atZone(ZoneId.systemDefault()).toLocalDate()
                Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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

/** One thing the + can add, with a line on what it is for. */
@Composable
private fun AddChoice(title: String, hint: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        onClick = onClick,
    )
}

/**
 * Money at a glance: one verdict, the emergency fund against its goal, and three numbers. The
 * page behind it has the rest. Numbers come from the Mac; with none yet, it says so.
 */
@Composable
private fun FinanceCube(finance: Finance?, today: LocalDate, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val verdict = finance?.let(Finances::verdict)
    Cube(modifier, onClick = onOpen) {
        CubeTitle("Finance") {
            verdict?.let { HealthPill(it.health, Modifier.padding(end = 12.dp)) }
        }
        if (finance == null) {
            Hint("No numbers yet. They come from the Mac after a statement check; nothing is typed here.")
            Spacer(Modifier.height(8.dp))
            return@Cube
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            verdict?.let { Text(it.reason, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant) }
            finance.emergency?.let { fund ->
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("EMERGENCY FUND", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Amount(Money.short(fund.balance), " of ${Money.short(fund.goal)}")
                }
                Spacer(Modifier.height(4.dp))
                FundBar(fund, healthColor(Finances.verdict(Finance(emergency = fund))?.health ?: Health.NORMAL))
                Spacer(Modifier.height(6.dp))
            }
            finance.savings?.let { MoneyRow("Cash after bills", Money.short(it.free), valueColor = Danger.takeIf { _ -> it.free < 0 }) }
            finance.investments?.let {
                val gain = (if (it.gain > 0) "+" else "") + Money.short(it.gain)
                MoneyRow("Investments", Money.short(it.worth), note = gain.takeIf { _ -> it.gain != 0L }, noteColor = if (it.gain < 0) Danger else Sage)
            }
            finance.budget?.let {
                val left = it.left(YearMonth.from(today))
                MoneyRow(if (left < 0) "Short each month" else "Left to save a month", Money.short(abs(left)), valueColor = Danger.takeIf { left < 0 })
            }
            Finances.planned(finance).firstOrNull()?.let {
                MoneyRow("Next: ${it.name}", Money.short(it.amount), note = it.month?.let { m -> Finances.month(m, today) })
            }
            asOfLine(finance, today).takeIf { it.isNotEmpty() }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = if (Finances.old(finance, today)) Amber else scheme.onSurfaceVariant)
            }
        }
    }
}

/** "₹20k of ₹1.5L": the number that matters, then what it is measured against. */
@Composable
private fun Amount(strong: String, rest: String = "", color: Color? = null) {
    val scheme = MaterialTheme.colorScheme
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = color ?: scheme.onBackground)) { append(strong) }
            append(rest)
        },
        style = MaterialTheme.typography.bodyLarge,
        color = scheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** One number of the finance cube: what it is, a small note, and the amount. */
@Composable
private fun MoneyRow(label: String, value: String, note: String? = null, noteColor: Color? = null, valueColor: Color? = null) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodyMedium, color = noteColor ?: scheme.onSurfaceVariant, maxLines = 1)
            Spacer(Modifier.size(10.dp))
        }
        Amount(value, color = valueColor)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/** "Past 3": opens and closes the dates and reminders that are over. */
@Composable
private fun PastToggle(count: Int, open: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "PAST $count",
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (open) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
            contentDescription = if (open) "Hide what is past" else "Show what is past",
            tint = scheme.onSurfaceVariant,
        )
    }
}

/**
 * One date or reminder: its name and, on the right, how long is left ([left] is the number and
 * its word; with no number the word stands alone). [dot] is null for one that is over. A
 * reminder's dot is a ring, which is all that sets it apart here.
 */
@Composable
private fun ThingRow(title: String, left: Pair<String, String>, dot: Color?, hollow: Boolean, divider: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (number, word) = left
    val color = dot ?: scheme.outlineVariant
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        if (divider) Box(Modifier.padding(start = 42.dp, end = 20.dp).fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(8.dp).then(if (hollow) Modifier.border(1.5.dp, color, CircleShape) else Modifier.clip(CircleShape).background(color)))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = if (dot == null) scheme.onSurfaceVariant else scheme.onBackground,
                // A long name takes a second line: the name is the row.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                buildAnnotatedString {
                    if (number.isEmpty()) {
                        if (dot == null) append(word)
                        else withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = scheme.onBackground)) { append(word) }
                    } else {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = scheme.onBackground)) { append(number) }
                        append(" $word")
                    }
                },
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
