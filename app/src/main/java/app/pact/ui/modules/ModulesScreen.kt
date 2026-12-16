package app.pact.ui.modules

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pact.PactApp
import app.pact.enforce.KillSwitch
import app.pact.modules.Module
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Calm
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.Sage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ModulesViewModel(private val app: PactApp) : ViewModel() {
    private val _state = MutableStateFlow(ModulesSnapshot())
    val state: StateFlow<ModulesSnapshot> = _state

    init {
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                _state.value = ModuleStatuses.snapshot(app)
                delay(3_000)
            }
        }
    }

    fun reload() {
        viewModelScope.launch(Dispatchers.IO) { _state.value = ModuleStatuses.snapshot(app) }
    }

    fun engageKill(minutes: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            KillSwitch.engage(app, minutes)
            _state.value = ModuleStatuses.snapshot(app)
        }
    }

    fun releaseKill() {
        viewModelScope.launch(Dispatchers.IO) {
            KillSwitch.release(app, "turned back on")
            _state.value = ModuleStatuses.snapshot(app)
        }
    }

    companion object {
        fun factory(app: PactApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ModulesViewModel(app) as T
        }
    }
}

fun toneColor(tone: Tone): Color = when (tone) {
    Tone.GOOD -> Sage
    Tone.WATCH -> Amber
    Tone.BAD -> Danger
    Tone.ACTIVE -> Calm
    Tone.OFF -> Color(0xFF8A8276)
}

/** Home: today's screen time, then one row per module. */
@Composable
fun ModulesScreen(
    permissionsMissing: Boolean,
    onOpenSetup: () -> Unit,
    onOpenModule: (Module) -> Unit,
    vm: ModulesViewModel = viewModel(
        factory = ModulesViewModel.factory(LocalContext.current.applicationContext as PactApp),
    ),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme
    LifecycleResumeEffect(Unit) {
        vm.reload()
        onPauseOrDispose { }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("PACT", style = MaterialTheme.typography.labelSmall, color = Rust, modifier = Modifier.weight(1f))
            IconButton(onClick = onOpenSetup) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = "Permissions",
                    tint = if (permissionsMissing) Danger else scheme.onBackground,
                )
            }
        }

        // The one number that matters most, big; it opens Screen time.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenModule(Module.SCREEN_TIME) }
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            Text(
                ModuleStatuses.short(state.screenMs),
                style = MaterialTheme.typography.displayMedium,
                color = scheme.onBackground,
            )
            Text("on the phone today", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }

        KillSwitchCard(state.kill, onEngage = vm::engageKill, onRelease = vm::releaseKill)
        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(scheme.surface),
        ) {
            Module.entries.forEachIndexed { i, m ->
                if (i > 0) {
                    Box(
                        Modifier
                            .padding(start = 44.dp)
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(scheme.outlineVariant),
                    )
                }
                ModuleRow(m, state.status[m], onClick = { onOpenModule(m) })
            }
        }
        Spacer(Modifier.height(16.dp))
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ModuleRow(module: Module, status: ModuleStatus?, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(toneColor(status?.tone ?: Tone.OFF)),
        )
        Column(Modifier.weight(1f)) {
            Text(module.title, style = MaterialTheme.typography.titleMedium, color = scheme.onBackground)
            if (status != null) StatusLine(status)
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
    }
}

@Composable
fun StatusLine(status: ModuleStatus) {
    val scheme = MaterialTheme.colorScheme
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = scheme.onBackground)) { append(status.lead) }
            if (status.rest.isNotEmpty()) append(" ${status.rest}")
        },
        style = MaterialTheme.typography.bodyMedium,
        color = scheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/**
 * Always on the home screen: switches off everything payment apps object to for a few
 * minutes. Picking a time first shows what it lifts and what it is for.
 */
@Composable
private fun KillSwitchCard(kill: KillState, onEngage: (Int) -> Unit, onRelease: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val on = kill.on
    var asking by remember { mutableStateOf<Int?>(null) }
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(if (on) Calm.copy(alpha = 0.18f) else scheme.surface)
            .border(1.dp, if (on) Calm else Danger.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        if (on) {
            Text(
                buildAnnotatedString {
                    append("Off for a payment · back on in ")
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(killLeft(kill.leftMs)) }
                },
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onBackground,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onRelease,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Calm, contentColor = Color.White),
            ) {
                Text("Turn it all back on", color = Color.White)
            }
        } else {
            Text("Payment app still complaining?", style = MaterialTheme.typography.titleMedium, color = scheme.onBackground)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KillSwitch.CHOICES.forEach { minutes ->
                    OutlinedButton(
                        onClick = { asking = minutes },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Danger.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onBackground),
                        // Three across: the default side padding cuts "Off 20 min" short.
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text("Off ${killChoice(minutes)}", color = scheme.onBackground, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
    val minutes = asking
    if (minutes != null && !on) {
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Is this a payment?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (kill.promise.isNotEmpty()) {
                        Text("You promised yourself:\n" + kill.promise.joinToString("\n"))
                    }
                    Text("This switch lifts all of that. It is for payments and things that can't wait, nothing else. Opening a blocked app ends it.")
                    Text(killWeek(kill.weekTimes, kill.weekMinutes), color = scheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        onEngage(minutes)
                    },
                ) {
                    Text("Yes, off for ${killChoice(minutes)}", color = Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { asking = null }) { Text("Not now") }
            },
        )
    }
}
