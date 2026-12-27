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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pact.PactApp
import app.pact.life.Area
import app.pact.life.DateBook
import app.pact.life.DateReminders
import app.pact.life.Dates
import app.pact.life.ImportantDate
import app.pact.life.Repeat
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.pactFieldColors
import app.pact.util.canShowNotifications
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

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

/** Add, read, change or delete one date. Everything saves as it is typed. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DateEditScreen(dateId: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as PactApp
    val scheme = MaterialTheme.colorScheme
    val today = remember { LocalDate.now() }
    val existing = remember(dateId) { dateId?.let { app.dates.get(it) } }
    var draft by remember(dateId) {
        mutableStateOf(existing ?: ImportantDate(id = DateBook.newId(), title = "", date = today))
    }
    // Fixed while the page is open, so a lead that is switched off stays there to switch back on.
    val leads = remember(dateId) { Dates.remindChoices(draft.remindDays) }
    var deleted by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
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
            Label("What is it?")
            OutlinedTextField(
                value = draft.title,
                onValueChange = { draft = draft.copy(title = it.take(120)) },
                modifier = Modifier.fillMaxWidth().focusRequester(titleFocus),
                placeholder = { Text("A birthday, a deadline, a renewal") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                textStyle = MaterialTheme.typography.titleLarge,
                shape = RoundedCornerShape(14.dp),
                colors = pactFieldColors(),
            )

            Gap()
            Label("When is it?")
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

            Gap()
            Label("Which part of life?")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (area in Area.entries) {
                    Choice(area.label, draft.area == area) { draft = draft.copy(area = area) }
                }
            }

            Gap()
            Label("Does it come back?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (repeat in Repeat.entries) {
                    Choice(repeat.label, draft.repeat == repeat) { draft = draft.copy(repeat = repeat) }
                }
            }

            Gap()
            Label("Remind me")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (days in leads) {
                    val on = days in draft.remindDays
                    Choice(Dates.lead(days), on) {
                        draft = draft.copy(remindDays = Dates.normalRemind(if (on) draft.remindDays - days else draft.remindDays + days))
                    }
                }
            }
            Hint(
                if (draft.remindDays.isEmpty()) "No reminders for this one."
                else "A notification at ${DateReminders.HOUR}:00 am on each of these days.",
            )
            if (draft.remindDays.isNotEmpty()) NoticesOff(context)

            Gap()
            Label("What do I want to do for it?")
            OutlinedTextField(
                value = draft.note,
                onValueChange = { draft = draft.copy(note = it.take(4_000)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("The plan, what to buy, who to call") },
                minLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                shape = RoundedCornerShape(14.dp),
                colors = pactFieldColors(),
            )
            Hint("Shows under the date on the home screen and in its reminders.")

            if (saved != null) {
                Spacer(Modifier.height(28.dp))
                TextButton(onClick = { confirmDelete = true }) { Text("Delete this date", color = Danger) }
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

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${draft.title.ifBlank { saved?.title.orEmpty() }}”?") },
            text = { Text("The date, what I wrote for it and its reminders go.") },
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
