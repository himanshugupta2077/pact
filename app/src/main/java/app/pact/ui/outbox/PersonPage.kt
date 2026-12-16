package app.pact.ui.outbox

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pact.outbox.ChatLine
import app.pact.outbox.ChatRun
import app.pact.outbox.Draft
import app.pact.outbox.OutboxViewModel
import app.pact.outbox.PersonGroup
import app.pact.outbox.Tag
import app.pact.outbox.ago
import app.pact.outbox.chatIsLong
import app.pact.outbox.meta
import app.pact.outbox.sameText
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.pactFieldColors

/** Everything waiting for one person: the latest Slack messages once, then each draft as its own card. */
@Composable
internal fun PersonPage(vm: OutboxViewModel, group: PersonGroup) {
    val scheme = MaterialTheme.colorScheme
    val chatDraft = group.drafts.firstOrNull { it.pending && it.canSend && it.threadTs == null }
    LaunchedEffect(chatDraft?.id) { chatDraft?.let(vm::loadRecent) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBack(vm::back)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SelectionContainer {
                    Text("To ${group.name}", style = MaterialTheme.typography.headlineMedium, color = scheme.onBackground)
                }
                if (group.drafts.size > 1) {
                    Text(
                        "${group.drafts.size} drafts · ${group.channels}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            val lines = chatDraft?.let { vm.recent[it.id] }
            if (!lines.isNullOrEmpty()) RecentChat(lines, group.name)
            group.drafts.forEach { DraftCard(vm, it) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) { content() }
}

@Composable
private fun SmallHeading(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = color)
}

@Composable
private fun Block(title: String, text: String, dim: Boolean = false) {
    Column(Modifier.alpha(if (dim) 0.6f else 1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallHeading(title)
        SelectionContainer {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A small text link. No taller than its line, so the row it sits in keeps its height; the touch area is still full size. */
@Composable
private fun LinkText(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) Rust else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DraftCard(vm: OutboxViewModel, d: Draft) {
    val scheme = MaterialTheme.colorScheme
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SelectionContainer {
                Text(
                    d.channelName + (d.about?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onBackground,
                )
            }
            val tags = d.tags.filter { it.kind != Tag.Kind.PERSON || d.people.size > 1 }
            if (tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { t -> TagChip(t, vm.tag) { vm.pick(t) } }
                }
            }
            Text(d.meta(), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            d.note?.takeIf { it.isNotBlank() }?.let {
                SelectionContainer { Text(it, style = MaterialTheme.typography.bodyMedium, color = Rust) }
            }
        }
        val stale = d.stale?.takeIf { it.isNotBlank() }
        if (stale != null && d.pending) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Rust.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .background(Rust.copy(alpha = 0.08f))
                    .padding(12.dp),
            ) {
                IconLine(Icons.Outlined.Feedback, "May not be needed: $stale", Rust, selectable = true)
            }
        }
        d.theirMessage?.takeIf { it.isNotBlank() }?.let { Block("Their message", it) }
        when {
            d.pending -> {
                Editor(vm, d)
                TellAI(vm, d)
                Actions(vm, d)
            }
            d.status == "sent" -> {
                val final = d.final?.takeIf { it.isNotBlank() }
                if (final != null && d.edited) {
                    Block("What you sent", final)
                    Block("AI draft", d.draft, dim = true)
                } else {
                    Block("Sent as drafted", final ?: d.draft)
                }
            }
            else -> {
                Block("AI draft (dropped)", d.draft, dim = true)
                OutlinedButton(
                    onClick = { vm.restore(d) },
                    enabled = !vm.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Back to review", color = scheme.onBackground) }
                Hint("Puts it back in To review and on its task's unsent list.")
            }
        }
    }
}

@Composable
private fun Editor(vm: OutboxViewModel, d: Draft) {
    val scheme = MaterialTheme.colorScheme
    val text = vm.text(d)
    val changed = !sameText(text, d.draft)
    val working = vm.working == d.id
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The same height changed or not, so the editor doesn't jump at the first keystroke.
        Row(Modifier.heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            if (changed) {
                val ink = amberInk()
                Icon(Icons.Outlined.Edit, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                SmallHeading("Your version", ink)
            } else {
                SmallHeading("AI draft")
            }
            Spacer(Modifier.weight(1f))
            if (changed) LinkText("Back to AI draft", enabled = !working) { vm.edit(d, d.draft) }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { vm.edit(d, it) },
            enabled = !working,
            minLines = 3,
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            shape = RoundedCornerShape(14.dp),
            colors = if (changed) {
                OutlinedTextFieldDefaults.colors(
                    focusedTextColor = scheme.onBackground,
                    unfocusedTextColor = scheme.onBackground,
                    focusedContainerColor = scheme.background,
                    unfocusedContainerColor = scheme.background,
                    cursorColor = Rust,
                    focusedBorderColor = Amber,
                    unfocusedBorderColor = Amber.copy(alpha = 0.7f),
                )
            } else {
                pactFieldColors()
            },
            modifier = Modifier.fillMaxWidth().alpha(if (working) 0.5f else 1f),
        )
        d.error?.takeIf { it.isNotBlank() }?.let { IconLine(Icons.Outlined.ErrorOutline, it, Danger) }
    }
}

/**
 * Everything that asks the AI on the Mac: say what to change and Redo, or ask if the draft is still needed.
 * Neither sends anything.
 */
@Composable
private fun TellAI(vm: OutboxViewModel, d: Draft) {
    val scheme = MaterialTheme.colorScheme
    val working = vm.working == d.id
    val ask = vm.asks[d.id].orEmpty()
    val free = vm.working == null && !vm.busy && d.status != "sending"
    val canRedo = ask.isNotBlank() && free
    val shape = RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = ask,
            onValueChange = { vm.asks[d.id] = it.take(1500) },
            enabled = !working,
            placeholder = { Text("Tell the AI what to change: “shorter”, “make it an email”") },
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (canRedo) vm.redo(d) }),
            shape = shape,
            colors = pactFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        val keep = vm.remember[d.id] == true
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .toggleable(value = keep, enabled = !working, role = Role.Checkbox) { vm.remember[d.id] = it }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // Level with the first line, not floating beside the hint.
            Checkbox(
                checked = keep,
                onCheckedChange = null,
                enabled = !working,
                colors = CheckboxDefaults.colors(checkedColor = Rust),
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Remember for later drafts", style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)
                Hint("Tick when it's how you always want it, not a one-off. Later drafts follow it.")
            }
        }
        // One row, the same height while the AI works, so nothing below it moves.
        Row(
            Modifier.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (working) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Rust)
                Spacer(Modifier.width(2.dp))
                Hint("Working… checking can take a minute")
            } else {
                OutlinedButton(onClick = { vm.redo(d) }, enabled = canRedo, modifier = Modifier.heightIn(min = 48.dp), shape = shape) {
                    Text("Redo", color = if (canRedo) scheme.onBackground else scheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = { vm.check(d) }, enabled = free, modifier = Modifier.heightIn(min = 48.dp), shape = shape) {
                    Text("Still needed?", color = if (free) scheme.onBackground else scheme.onSurfaceVariant)
                }
            }
        }
        Hint("Still needed? checks for anything newer and changes nothing.")
        val live = vm.state?.live
        val problem = vm.startProblems[d.id] ?: live?.problems?.get(d.id)?.takeIf { !working }
        problem?.takeIf { it.isNotBlank() }?.let { IconLine(Icons.Outlined.ErrorOutline, it, Danger, selectable = true) }
        live?.answers?.get(d.id)?.takeIf { it.isNotBlank() && !working }?.let { answer ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.onBackground.copy(alpha = 0.06f))
                    .padding(12.dp),
            ) {
                IconLine(Icons.AutoMirrored.Outlined.ManageSearch, answer, scheme.onSurfaceVariant, selectable = true)
            }
        }
        d.told.lastOrNull()?.let { said ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "You said: “$said”",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                LinkText("Undo", enabled = !vm.busy && !working) { vm.undo(d) }
            }
        }
    }
}

/** What happens to the draft: it goes out (Send, or Copy and Mark sent) on the left, Drop on the right. */
@Composable
private fun Actions(vm: OutboxViewModel, d: Draft) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val enabled = !vm.busy && d.status != "sending" && vm.working != d.id
    val shape = RoundedCornerShape(14.dp)
    val tall = Modifier.heightIn(min = 48.dp)
    val filled = ButtonDefaults.buttonColors(containerColor = Rust, contentColor = Color.White)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d.canSend) {
                Button(
                    onClick = { confirmSend(context, d, onRefused = vm::show) { vm.send(d) } },
                    enabled = enabled,
                    modifier = tall,
                    shape = shape,
                    colors = filled,
                ) { Text(if (d.status == "sending") "Sending" else "Send", maxLines = 1) }
            } else {
                Button(onClick = { vm.copy(d) }, enabled = enabled, modifier = tall, shape = shape, colors = filled) {
                    Text("Copy", maxLines = 1)
                }
                OutlinedButton(onClick = { vm.markSent(d) }, enabled = enabled, modifier = tall, shape = shape) {
                    Text("Mark sent", color = if (enabled) scheme.onBackground else scheme.onSurfaceVariant, maxLines = 1)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.dismiss(d) }, enabled = enabled, modifier = tall) {
                Text("Drop", color = scheme.onSurfaceVariant, maxLines = 1)
            }
        }
        Hint(
            when {
                d.canSend -> "Send posts exactly this text to ${d.who} in Slack, as you, after your fingerprint or PIN."
                d.channel == "slack" ->
                    "No single Slack recipient on file, so this can't be sent from here. Copy it, send it yourself, then Mark sent."
                else -> "Copy, send it yourself, then Mark sent to keep this text as what you sent."
            } + " Drop takes it off the list.",
        )
    }
}

/**
 * The system lock screen check is also the confirmation. Fingerprint or the phone's PIN or pattern;
 * without a screen lock, or below Android 11, Send is refused.
 */
private fun confirmSend(context: Context, d: Draft, onRefused: (String) -> Unit, onConfirmed: () -> Unit) {
    if (Build.VERSION.SDK_INT < 30) return onRefused("Not sent: sending from the phone needs Android 11 or newer.")
    val keyguard = context.getSystemService(KeyguardManager::class.java)
    if (keyguard?.isDeviceSecure != true) return onRefused("Not sent: set a screen lock on this phone first.")
    val allowed = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    val can = context.getSystemService(BiometricManager::class.java)?.canAuthenticate(allowed)
    if (can != BiometricManager.BIOMETRIC_SUCCESS) return onRefused("Not sent: this phone can't confirm it's you right now.")
    val prompt = BiometricPrompt.Builder(context)
        .setTitle("Send to ${d.who} in Slack?")
        .setDescription("It goes out exactly as shown, as you.")
        .setAllowedAuthenticators(allowed)
        .build()
    prompt.authenticate(
        CancellationSignal(),
        context.mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onConfirmed()

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                onRefused(if (cancelled) "Not sent." else "Not sent: $errString")
            }
        },
    )
}

/** The last few messages where Send would post: theirs on the left, yours on the right. */
@Composable
private fun RecentChat(lines: List<ChatLine>, who: String) {
    Card {
        SmallHeading("Latest in this Slack conversation")
        ChatRun.group(lines, who).forEach { run ->
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = if (run.me) Alignment.End else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(run.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground)
                    Text(ago(run.ts), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                run.lines.forEach { Bubble(it) }
            }
        }
    }
}

/** Yours: outlined in amber on the right. Theirs: filled grey on the left. A long one opens in place. */
@Composable
private fun Bubble(line: ChatLine) {
    val scheme = MaterialTheme.colorScheme
    val long = chatIsLong(line.text)
    var open by remember(line.ts) { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth(0.88f), horizontalAlignment = if (line.me) Alignment.End else Alignment.Start) {
        SelectionContainer(Modifier.wrapBubble(line.me, shape, scheme.onBackground.copy(alpha = 0.07f))) {
            Text(
                line.text,
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onBackground,
                maxLines = if (long && !open) 9 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (long) LinkText(if (open) "Show less" else "Show all", Modifier.padding(top = 4.dp, start = 6.dp, end = 6.dp)) { open = !open }
    }
}

private fun Modifier.wrapBubble(me: Boolean, shape: RoundedCornerShape, theirs: Color): Modifier =
    widthIn(max = 520.dp)
        .clip(shape)
        .then(if (me) Modifier.background(Amber.copy(alpha = 0.16f)).border(1.dp, Amber, shape) else Modifier.background(theirs))
