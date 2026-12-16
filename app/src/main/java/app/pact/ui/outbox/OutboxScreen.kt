package app.pact.ui.outbox

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pact.PactApp
import app.pact.outbox.OutboxStats
import app.pact.outbox.OutboxTab
import app.pact.outbox.OutboxViewModel
import app.pact.outbox.PersonGroup
import app.pact.outbox.Tag
import app.pact.outbox.ago
import app.pact.outbox.latest
import app.pact.outbox.line
import app.pact.outbox.subtitle
import app.pact.outbox.watcherDown
import app.pact.outbox.watcherLine
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust

/** The Outbox: the list of people with drafts, or one person's page. Never in screenshots or recents. */
@Composable
fun OutboxScreen(
    onBack: () -> Unit,
    vm: OutboxViewModel = viewModel(factory = OutboxViewModel.factory(LocalContext.current.applicationContext as PactApp)),
) {
    SecureWindow()
    LifecycleResumeEffect(Unit) {
        vm.resume()
        onPauseOrDispose { vm.pause() }
    }
    BackHandler(enabled = vm.selection != null) { vm.back() }
    val scheme = MaterialTheme.colorScheme
    val group = vm.selected
    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Box(Modifier.weight(1f)) {
            if (group == null) OutboxList(vm, onBack) else PersonPage(vm, group)
        }
        vm.notice?.let { NoticeBar(vm, it) }
    }
    vm.warning?.let { (id, text) ->
        val draft = vm.state?.items?.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = vm::dismissWarning,
            title = { Text("Check before sending") },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { if (draft != null) vm.send(draft, force = true) else vm.dismissWarning() }) {
                    Text("Send anyway")
                }
            },
            dismissButton = { TextButton(onClick = vm::dismissWarning) { Text("Cancel") } },
        )
    }
}

/** FLAG_SECURE while the Outbox is shown: no screenshots, a blank card in recents. */
@Composable
private fun SecureWindow() {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun TopBack(onBack: () -> Unit) {
    IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OutboxList(vm: OutboxViewModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val state = vm.state
    val groups = vm.groups
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBack(onBack)
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Outbox", style = MaterialTheme.typography.headlineLarge, color = scheme.onBackground)
            Spacer(Modifier.height(6.dp))
            Text(
                "Messages an AI drafted for you. Edits save as you type.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
            // Trouble shows up here, above the list, so a long list can't push it off the screen.
            val problems = listOfNotNull(
                "Off. Switch it on from the Mac: pact-unlock module outbox on".takeIf { !vm.enabled },
                vm.problem,
                state?.stats?.takeIf { it.watcherDown() }?.watcherLine(),
            )
            if (problems.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { problems.forEach { ProblemLine(it) } }
            }
            Spacer(Modifier.height(20.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                OutboxTab.entries.forEachIndexed { i, t ->
                    SegmentedButton(
                        selected = vm.tab == t,
                        onClick = { vm.showTab(t) },
                        shape = SegmentedButtonDefaults.itemShape(i, OutboxTab.entries.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = Rust.copy(alpha = 0.18f),
                            activeContentColor = scheme.onBackground,
                            inactiveContainerColor = scheme.surface,
                            inactiveContentColor = scheme.onSurfaceVariant,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(t.title, maxLines = 1) }
                }
            }
            val categories = state?.categories(vm.tab).orEmpty()
            val picked = vm.tag
            if (picked != null || categories.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (picked != null) {
                        Chip("All", on = false, icon = { Icon(Icons.Outlined.Close, null, Modifier.size(14.dp)) }) { vm.pick(null) }
                        // A picked category with nothing left in this tab still shows, so the filter is never hidden.
                        if (categories.none { Tag(Tag.Kind.CATEGORY, it.first).id == picked.id }) {
                            TagChip(picked, vm.tag) { vm.pick(picked) }
                        }
                    }
                    categories.forEach { (name, count) ->
                        val tag = Tag(Tag.Kind.CATEGORY, name)
                        TagChip(tag, vm.tag, count) { vm.pick(tag) }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        when {
            state == null && vm.problem == null && vm.enabled -> Unit
            groups.isEmpty() && state != null -> EmptyState(vm.tab, vm.tag)
            groups.isNotEmpty() -> Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.surface),
            ) {
                groups.forEachIndexed { i, g ->
                    if (i > 0) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
                    PersonRow(g, vm.tab, vm.tag, onPick = vm::pick) { vm.open(g) }
                }
            }
        }
        state?.let { Footer(it.stats) }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun EmptyState(tab: OutboxTab, tag: Tag?) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            when {
                tag != null -> "Nothing tagged ${tag.value} here"
                tab == OutboxTab.REVIEW -> "Nothing to review"
                tab == OutboxTab.SENT -> "Nothing sent yet"
                else -> "Nothing dropped"
            },
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonRow(group: PersonGroup, tab: OutboxTab, picked: Tag?, onPick: (Tag) -> Unit, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The name gets every bit of room the marks and the time leave; the time sits at the right edge.
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (group.drafts.size > 1) CountBadge(group.drafts.size)
                if (group.edited) EditedMark()
                if (group.stale) {
                    Icon(Icons.Outlined.Feedback, contentDescription = "May not be needed", tint = Rust, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(ago(group.latest(tab)), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            group.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (group.categories.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                group.categories.take(2).forEach { c ->
                    val tag = Tag(Tag.Kind.CATEGORY, c)
                    TagChip(tag, picked, modifier = Modifier.weight(1f, fill = false)) { onPick(tag) }
                }
                if (group.categories.size > 2) {
                    Text("+${group.categories.size - 2}", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun CountBadge(n: Int) {
    val scheme = MaterialTheme.colorScheme
    Text(
        "$n",
        style = MaterialTheme.typography.labelLarge,
        color = scheme.onBackground,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(scheme.onBackground.copy(alpha = 0.1f))
            .padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

/** Amber for small text and icons: the bright one washes out on the light theme's paper. */
@Composable
internal fun amberInk(): Color = if (isSystemInDarkTheme()) Amber else Color(0xFF8A5F0C)

/** Amber, with a pencil and a word, so it reads on a grey screen too. */
@Composable
internal fun EditedMark() {
    val ink = amberInk()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Edit, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(2.dp))
        Text("edited", style = MaterialTheme.typography.labelSmall, color = ink)
    }
}

@Composable
private fun Footer(stats: OutboxStats) {
    val scheme = MaterialTheme.colorScheme
    Text(
        stats.line(),
        style = MaterialTheme.typography.bodyMedium,
        color = scheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
    )
}

/** A connection or setup problem: an icon and a plain line. */
@Composable
internal fun ProblemLine(text: String) = IconLine(Icons.Outlined.WarningAmber, text, Danger)

/** A small icon beside the first line of a note. The same everywhere: problems, warnings, the AI's answer. */
@Composable
internal fun IconLine(icon: ImageVector, text: String, tint: Color, selectable: Boolean = false) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Spacer(Modifier.width(8.dp))
        val body = @Composable { Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground) }
        if (selectable) SelectionContainer { body() } else body()
    }
}

/** A tag. The picked one is filled and ticked; tapping it again shows everything. */
@Composable
internal fun TagChip(tag: Tag, picked: Tag?, count: Int? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val on = picked?.id == tag.id
    Chip(
        tag.value,
        on = on,
        count = count,
        modifier = modifier,
        icon = when {
            on -> ({ Icon(Icons.Outlined.Check, null, Modifier.size(14.dp)) })
            tag.kind == Tag.Kind.PERSON -> ({ Icon(Icons.Outlined.Person, null, Modifier.size(14.dp)) })
            else -> null
        },
        onClick = onClick,
    )
}

@Composable
private fun Chip(
    label: String,
    on: Boolean,
    count: Int? = null,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .heightIn(min = 32.dp)
            .clip(shape)
            .background(if (on) Amber.copy(alpha = 0.3f) else scheme.onBackground.copy(alpha = 0.07f))
            .border(1.dp, if (on) Amber else scheme.onBackground.copy(alpha = 0f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        icon?.invoke()
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (count != null) Text("$count", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
    }
}

/** What just happened, with Undo after a drop. */
@Composable
private fun NoticeBar(vm: OutboxViewModel, text: String) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surfaceVariant)
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = if (vm.undoDrop != null) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onBackground,
            modifier = Modifier.weight(1f).padding(vertical = 12.dp),
        )
        vm.undoDrop?.let { d ->
            TextButton(onClick = { vm.restore(d) }, enabled = !vm.busy) { Text("Undo", color = Rust) }
        }
    }
}
