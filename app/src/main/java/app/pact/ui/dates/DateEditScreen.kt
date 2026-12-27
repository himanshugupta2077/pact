package app.pact.ui.dates

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pact.PactApp
import app.pact.life.Area
import app.pact.life.DateBook
import app.pact.life.Dates
import app.pact.life.ImportantDate
import app.pact.life.Lead
import app.pact.life.Repeat
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.pactFieldColors
import app.pact.util.canShowNotifications
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * What is written to the book for [draft]: nothing while a new date has no title, and an
 * existing date keeps its last title when the field is emptied.
 */
fun toSave(draft: ImportantDate, saved: ImportantDate?): ImportantDate? = when {
    draft.title.isNotBlank() -> draft
    saved != null -> draft.copy(title = saved.title)
    else -> null
}

/** "in 12 days", "today", "tomorrow", or how long ago for a one-off that has passed. */
fun whenLine(date: ImportantDate, today: LocalDate): String {
    val next = date.next(today) ?: return "passed"
    val days = java.time.temporal.ChronoUnit.DAYS.between(today, next).toInt()
    val text = when (days) {
        0 -> "today"
        1 -> "tomorrow"
        else -> "in $days days"
    }
    return if (next == date.date) text else "next $text, ${Dates.day(next, today)}"
}

/** A new reminder starts at the next full hour, which after 11 pm is tomorrow's first. */
fun newReminder(id: String, now: LocalDateTime): ImportantDate {
    val at = now.truncatedTo(ChronoUnit.HOURS).plusHours(1)
    return ImportantDate(id = id, title = "", date = at.toLocalDate(), time = at.toLocalTime(), remindDays = emptyList())
}

/** What the line under a date's reminders says. */
fun remindHint(days: List<Int>, timed: List<Lead>): String = when {
    days.isEmpty() && timed.isEmpty() -> "No reminders for this one."
    timed.isEmpty() -> "A notification at ${Dates.clock(ImportantDate.NINE)} on each of these days."
    days.isEmpty() -> "A notification at each time I set."
    else -> "A notification at ${Dates.clock(ImportantDate.NINE)} on each of these days, and at each time I set."
}

/** The leads offered when a reminder is set for another time. */
private val TIMED_DAYS = listOf(0, 1, 2, 7)

/**
 * Add, read, change or delete one date, or one reminder ([reminder] for a new one; an existing
 * one is a reminder when it has a time). Everything saves as it is typed.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DateEditScreen(dateId: String?, reminder: Boolean = false, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as PactApp
    val scheme = MaterialTheme.colorScheme
    val today = remember { LocalDate.now() }
    val existing = remember(dateId) { dateId?.let { app.dates.get(it) } }
    var draft by remember(dateId) {
        mutableStateOf(
            existing ?: if (reminder) newReminder(DateBook.newId(), LocalDateTime.now())
            else ImportantDate(id = DateBook.newId(), title = "", date = today),
        )
    }
    val time = draft.time
    val what = if (time != null) "reminder" else "date"
    // Fixed while the page is open, so a lead that is switched off stays there to switch back on.
    val leads = remember(dateId) { Dates.remindChoices(draft.remindDays) }
    val timed = remember(dateId) { draft.remindAt.toMutableStateList() }
    var deleted by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    var addingTimed by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val latest by rememberUpdatedState(draft)
    val all by app.dates.dates.collectAsStateWithLifecycle()
    val saved = all.firstOrNull { it.id == draft.id }

    fun commit() {
        if (deleted) return
        toSave(latest, app.dates.get(latest.id))?.let { app.dates.save(it) }
    }
    // Typing settles for a moment before it is written; leaving the page writes at once.
    LaunchedEffect(draft) {
        delay(500)
        commit()
    }
    DisposableEffect(Unit) { onDispose { commit() } }

    val titleFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (existing == null) runCatching { titleFocus.requestFocus() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState()),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = scheme.onBackground)
        }
        Column(Modifier.padding(horizontal = 24.dp)) {
            Label(if (time != null) "What should I remember?" else "What is it?")
            OutlinedTextField(
                value = draft.title,
                onValueChange = { draft = draft.copy(title = it.take(120)) },
                modifier = Modifier.fillMaxWidth().focusRequester(titleFocus),
                placeholder = { Text(if (time != null) "A call, a bill, a wish at midnight" else "A birthday, a deadline, a renewal") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                textStyle = MaterialTheme.typography.titleLarge,
                shape = RoundedCornerShape(14.dp),
                colors = pactFieldColors(),
            )

            Gap()
            Label(if (time != null) "When?" else "When is it?")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(scheme.surface)
                    .clickable { picking = true }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    Dates.dayWithYear(draft.date),
                    style = MaterialTheme.typography.titleLarge,
                    color = scheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Text(whenLine(draft, today), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
            if (time != null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.surface)
                        .clickable { pickingTime = true }
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        Dates.clock(time),
                        style = MaterialTheme.typography.titleLarge,
                        color = scheme.onBackground,
                        modifier = Modifier.weight(1f),
                    )
                    Text("change", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
                Hint("A notification at that time.")
                NoticesOff(context)
            }

            if (time == null) {
                Gap()
                Label("Which part of life?")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (area in Area.entries) {
                        Choice(area.label, draft.area == area) { draft = draft.copy(area = area) }
                    }
                }
            }

            Gap()
            Label("Does it come back?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // What suits its kind, and whatever it already has.
                val offered = if (time != null) Repeat.FOR_REMINDERS else Repeat.FOR_DATES
                for (repeat in if (draft.repeat in offered) offered else offered + draft.repeat) {
                    Choice(repeat.label, draft.repeat == repeat) { draft = draft.copy(repeat = repeat) }
                }
            }

            if (time == null) {
                Gap()
                Label("Remind me")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (days in leads) {
                        val on = days in draft.remindDays
                        Choice(Dates.lead(days), on) {
                            draft = draft.copy(remindDays = Dates.normalRemind(if (on) draft.remindDays - days else draft.remindDays + days))
                        }
                    }
                    for (lead in timed) {
                        val on = lead in draft.remindAt
                        Choice(Dates.leadLine(lead), on) {
                            draft = draft.copy(remindAt = Dates.normalLeads(if (on) draft.remindAt - lead else draft.remindAt + lead))
                        }
                    }
                    FilterChip(
                        selected = false,
                        onClick = { addingTimed = true },
                        label = { Text("At another time") },
                        leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    )
                }
                Hint(remindHint(draft.remindDays, draft.remindAt))
                if (draft.remindDays.isNotEmpty() || draft.remindAt.isNotEmpty()) NoticesOff(context)
            }

            Gap()
            Label(if (time != null) "Anything to add?" else "What do I want to do for it?")
            OutlinedTextField(
                value = draft.note,
                onValueChange = { draft = draft.copy(note = it.take(4_000)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(if (time != null) "What to say, what to bring" else "The plan, what to buy, who to call") },
                minLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                shape = RoundedCornerShape(14.dp),
                colors = pactFieldColors(),
            )
            Hint(if (time != null) "Shows on the home screen and in the notification." else "Shows under the date on the home screen and in its reminders.")

            if (saved != null) {
                Spacer(Modifier.height(28.dp))
                TextButton(onClick = { confirmDelete = true }) { Text("Delete this $what", color = Danger) }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = draft.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        draft = draft.copy(date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate())
                    }
                    picking = false
                }) { Text("Set", color = Rust) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel", color = scheme.onSurfaceVariant) } },
        ) {
            DatePicker(state = state)
        }
    }

    if (pickingTime && time != null) {
        TimeDialog(
            title = "What time?",
            initial = time,
            days = null,
            onSet = { _, at ->
                draft = draft.copy(time = at)
                pickingTime = false
            },
            onDismiss = { pickingTime = false },
        )
    }

    if (addingTimed) {
        TimeDialog(
            title = "Remind me at another time",
            // The night before, late: the time to wish someone at midnight.
            initial = LocalTime.of(23, 30),
            days = 1,
            onSet = { days, at ->
                val lead = Lead(days, at)
                if (lead !in timed) timed.add(lead)
                draft = draft.copy(remindAt = Dates.normalLeads(draft.remindAt + lead))
                addingTimed = false
            },
            onDismiss = { addingTimed = false },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${draft.title.ifBlank { saved?.title.orEmpty() }}”?") },
            text = { Text(if (time != null) "The reminder and what I wrote for it go." else "The date, what I wrote for it and its reminders go.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    deleted = true
                    app.dates.delete(draft.id)
                    onBack()
                }) { Text("Delete", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

/** A clock to set a time on; with [days], also how long before the day it is for. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TimeDialog(
    title: String,
    initial: LocalTime,
    days: Int?,
    onSet: (days: Int, time: LocalTime) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = false)
    var lead by rememberSaveable { mutableIntStateOf(days ?: 0) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = scheme.surface,
            modifier = Modifier.padding(horizontal = 16.dp).width(IntrinsicSize.Min),
        ) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
                Spacer(Modifier.height(16.dp))
                if (days != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (choice in TIMED_DAYS) Choice(Dates.lead(choice), lead == choice) { lead = choice }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                TimePicker(
                    state = state,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    colors = TimePickerDefaults.colors(
                        clockDialColor = scheme.surfaceVariant,
                        selectorColor = Rust,
                        containerColor = scheme.surface,
                        clockDialSelectedContentColor = scheme.onPrimary,
                        clockDialUnselectedContentColor = scheme.onSurface,
                        periodSelectorBorderColor = scheme.outline,
                        periodSelectorSelectedContainerColor = scheme.primaryContainer,
                        periodSelectorUnselectedContainerColor = Color.Transparent,
                        periodSelectorSelectedContentColor = scheme.onPrimaryContainer,
                        periodSelectorUnselectedContentColor = scheme.onSurfaceVariant,
                        timeSelectorSelectedContainerColor = scheme.primaryContainer,
                        timeSelectorUnselectedContainerColor = scheme.surfaceVariant,
                        timeSelectorSelectedContentColor = scheme.onPrimaryContainer,
                        timeSelectorUnselectedContentColor = scheme.onSurface,
                    ),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) }
                    TextButton(onClick = { onSet(lead, LocalTime.of(state.hour, state.minute)) }) {
                        Text(if (days != null) "Add" else "Set", color = Rust)
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Hint(text: String) {
    Spacer(Modifier.height(6.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Gap() = Spacer(Modifier.height(24.dp))

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Rust.copy(alpha = 0.18f),
            selectedLabelColor = MaterialTheme.colorScheme.onBackground,
        ),
    )
}

/** Says so when Android would swallow the reminders, with the way to allow them. */
@Composable
private fun NoticesOff(context: Context) {
    var allowed by remember { mutableStateOf(canShowNotifications(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = canShowNotifications(context)
        onPauseOrDispose { }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = canShowNotifications(context)
        // Android stops asking after two refusals; the app's notification page is the way left.
        if (!granted && !allowed) openNotificationSettings(context)
    }
    if (allowed) return
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Pact isn't allowed to show notifications, so these can't reach me.",
            style = MaterialTheme.typography.bodyMedium,
            color = Danger,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { askForNotifications(context) { ask.launch(it) } }) { Text("Allow", color = Rust) }
    }
}

/** Android 13 and later ask in a dialog; before that the switch is on the app's notification page. */
fun askForNotifications(context: Context, launch: (String) -> Unit) {
    if (Build.VERSION.SDK_INT >= 33) launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings(context)
}

fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
