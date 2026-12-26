package app.pact.ui.modules

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pact.calls.CallBook
import app.pact.calls.CallCategory
import app.pact.calls.CallPlayer
import app.pact.calls.CallShelf
import app.pact.calls.NotRecorded
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.pactFieldColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Which recordings are shown. */
internal enum class Shelf(val label: String) {
    ALL("All"), FAMILY("Family"), FRIENDS("Friends"), WORK("Work"), GROUPS("Groups"), OTHER("Other"), UNSORTED("Not sorted");

    fun holds(call: CallBook.Call): Boolean = when (this) {
        ALL -> true
        GROUPS -> call.group
        UNSORTED -> call.category.isEmpty()
        else -> call.category == label
    }
}

/** A search looks at who, the app and your comment. */
internal fun found(call: CallBook.Call, search: String): Boolean =
    search.isBlank() || listOf(call.who, call.number, call.app, call.comment).any { it.contains(search.trim(), ignoreCase = true) }

internal fun length(seconds: Long): String =
    if (seconds >= 3_600) "%d:%02d:%02d".format(seconds / 3_600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)

private fun day(ms: Long): String {
    val at = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val date = when (at.toLocalDate()) {
        LocalDate.now() -> "Today"
        LocalDate.now().minusDays(1) -> "Yesterday"
        else -> at.format(DateTimeFormatter.ofPattern("EEE d MMM"))
    }
    return "$date, ${at.format(DateTimeFormatter.ofPattern("h:mm a")).lowercase()}"
}

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Rust.copy(alpha = 0.18f), selectedLabelColor = MaterialTheme.colorScheme.onBackground,
)

/** Every recorded call: listen, write a comment, sort or delete. */
@Composable
fun RecordingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val player = remember { CallPlayer(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { player.close() } }
    var changes by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<CallShelf.Item>?>(null) }
    var shelf by rememberSaveable { mutableStateOf(Shelf.ALL) }
    var search by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(changes) { items = withContext(Dispatchers.IO) { CallShelf.all(context) } }
    fun close() {
        open = null
        player.close()
    }
    BackHandler(enabled = open != null) { close() }

    LazyColumn(
        Modifier.fillMaxSize().background(scheme.background).statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        item {
            IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = scheme.onBackground)
            }
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text("Recordings", style = MaterialTheme.typography.headlineLarge, color = scheme.onBackground)
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = search, onValueChange = { search = it }, singleLine = true,
                    placeholder = { Text("Name, app or comment") },
                    shape = RoundedCornerShape(14.dp), colors = pactFieldColors(), modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (choice in Shelf.entries) {
                    val count = items.orEmpty().count { choice.holds(it.call) }
                    if (count == 0 && choice != Shelf.ALL && choice != shelf) continue
                    FilterChip(selected = choice == shelf, onClick = { shelf = choice }, label = { Text("${choice.label} $count") }, colors = chipColors())
                }
            }
        }
        val shown = items.orEmpty().filter { shelf.holds(it.call) && found(it.call, search) }
        if (items != null && shown.isEmpty()) item {
            Text(
                if (items.orEmpty().isEmpty()) "No recordings yet." else "None here.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
            )
        }
        items(shown, key = { it.file.name }) { item ->
            RecordingRow(
                item, open == item.stamp, player,
                onOpen = {
                    if (open == item.stamp) close() else {
                        open = item.stamp
                        player.open(item)
                    }
                },
                onChanged = { changes++ },
                onDeleted = {
                    close()
                    changes++
                },
            )
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun RecordingRow(
    item: CallShelf.Item,
    open: Boolean,
    player: CallPlayer,
    onOpen: () -> Unit,
    onChanged: () -> Unit,
    onDeleted: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val call = item.call
    Column(
        Modifier.padding(horizontal = 24.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surface),
    ) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Text(length(item.seconds), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
            Text(
                listOf(call.app, day(item.startMs), call.category).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
            if (!open && call.comment.isNotEmpty()) {
                Text(call.comment, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Playback(player)
            if (CallBook.held(call)) Text(
                "Not on the Mac yet: the phone can't tell who was in this call. Pick a folder to copy it, or delete it.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp),
            )
            Comment(call, onChanged)
            Sort(call, onChanged)
            Actions(item, onDeleted)
        }
    }
}

@Composable
private fun Playback(player: CallPlayer) {
    val scheme = MaterialTheme.colorScheme
    var dragged by remember { mutableStateOf(false) }
    var spot by remember { mutableFloatStateOf(0f) }
    val length = player.durationMs.coerceAtLeast(1)
    val at = if (dragged) (spot * length).toLong() else player.positionMs
    Slider(
        value = if (dragged) spot else (player.positionMs.toFloat() / length).coerceIn(0f, 1f),
        onValueChange = {
            dragged = true
            spot = it
        },
        onValueChangeFinished = {
            player.seek((spot * length).toLong())
            dragged = false
        },
        colors = SliderDefaults.colors(inactiveTrackColor = scheme.outlineVariant),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${length(at / 1_000)} of ${length(length / 1_000)}", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = { player.seek(player.positionMs - 10_000) }) { Text("−10 s") }
        TextButton(onClick = { if (player.playing) player.pause() else player.play() }) { Text(if (player.playing) "Pause" else "Play") }
        TextButton(onClick = { player.seek(player.positionMs + 10_000) }) { Text("+10 s") }
    }
    player.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Danger) }
}

/** Kept as it is typed. */
@Composable
private fun Comment(call: CallBook.Call, onChanged: () -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable(call.stamp) { mutableStateOf(call.comment) }
    fun keep() {
        CallShelf.comment(context, call.stamp, text)
        onChanged()
    }
    LaunchedEffect(text) {
        if (text.trim() == call.comment) return@LaunchedEffect
        delay(800)
        keep()
    }
    DisposableEffect(call.stamp) { onDispose { if (CallBook.exists(context, call.stamp)) keep() } }
    OutlinedTextField(
        value = text, onValueChange = { text = it }, placeholder = { Text("Write a comment") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        shape = RoundedCornerShape(14.dp), colors = pactFieldColors(), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun Sort(call: CallBook.Call, onChanged: () -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (category in CallCategory.entries) {
            FilterChip(
                selected = call.category == category.label,
                onClick = {
                    CallShelf.sort(context, call.stamp, category)
                    onChanged()
                },
                label = { Text(category.label) },
                colors = chipColors(),
            )
        }
    }
}

@Composable
private fun Actions(item: CallShelf.Item, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val call = item.call
    var asking by remember { mutableStateOf(false) }
    var onList by remember { mutableStateOf(NotRecorded.all(context).any { it.name.equals(call.who, ignoreCase = true) }) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (call.who.isEmpty()) Spacer(Modifier.width(1.dp)) else TextButton(
            enabled = !onList,
            onClick = {
                NotRecorded.add(context, call.who, listOf(call.number).filter { it.isNotEmpty() })
                onList = true
            },
        ) { Text(if (onList) "Not recorded from now on" else "Don't record ${call.who}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        TextButton(onClick = { asking = true }) { Text("Delete", color = Danger) }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Delete this recording?") },
        text = {
            val mac = if (call.sent) "The Mac's copy and transcript go to the Mac's Trash." else "It hasn't been copied to the Mac, and won't be."
            Text("It goes from this phone for good. $mac" + if (call.category == CallCategory.WORK.label) " This is a work call: make sure it doesn't have to be kept." else "")
        },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                CallShelf.delete(context, item)
                onDeleted()
            }) { Text("Delete", color = Danger) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Keep") } },
    )
}
