package app.pact.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pact.PactApp
import app.pact.modules.Module
import app.pact.ui.modules.KillSwitchCard
import app.pact.ui.modules.ModuleStatus
import app.pact.ui.modules.ModulesViewModel
import app.pact.ui.modules.RowDivider
import app.pact.ui.modules.StatusRow
import app.pact.ui.modules.Tone
import app.pact.ui.modules.killLeft

/** What Pact needs and whether it has it. [notices] is Pact's own notifications (date reminders). */
data class Permissions(val usage: Boolean, val accessibility: Boolean, val notificationAccess: Boolean, val notices: Boolean) {
    val missing: List<String>
        get() = listOfNotNull(
            "Usage access".takeIf { !usage },
            "Accessibility".takeIf { !accessibility },
            "Notification access".takeIf { !notificationAccess },
            "Notifications".takeIf { !notices },
        )
}

/** The Modules row: how many are on, and the first one that needs a look. */
fun modulesLine(on: Map<Module, Boolean>, status: Map<Module, ModuleStatus>): ModuleStatus {
    val count = on.count { it.value }
    val bad = Module.entries.firstOrNull { on[it] == true && status[it]?.tone == Tone.BAD }
    return when {
        bad != null -> ModuleStatus(Tone.BAD, "$count on", "· ${bad.title} needs a look")
        else -> ModuleStatus(Tone.GOOD, "$count on", "· ${on.size - count} off")
    }
}

/** The Permissions row. Accessibility being off is expected while the payment switch runs. */
fun permissionsLine(p: Permissions, killOn: Boolean, killLeftMs: Long): ModuleStatus {
    val missing = if (killOn) p.missing - "Accessibility" else p.missing
    return when {
        missing.isEmpty() && killOn -> ModuleStatus(Tone.ACTIVE, "Accessibility off", "for a payment · ${killLeft(killLeftMs)} left")
        missing.isEmpty() -> ModuleStatus(Tone.GOOD, "All on")
        // Usage access and accessibility are what Pact's blocking runs on.
        !p.usage || (!p.accessibility && !killOn) -> ModuleStatus(Tone.BAD, missing.joinToString(", "), if (missing.size == 1) "is off" else "are off")
        else -> ModuleStatus(Tone.WATCH, missing.joinToString(", "), if (missing.size == 1) "is off" else "are off")
    }
}

/** Behind the gear: the payment switch, then the modules, then the permissions. */
@Composable
fun SettingsScreen(
    permissions: Permissions,
    onBack: () -> Unit,
    onOpenModules: () -> Unit,
    onOpenPermissions: () -> Unit,
    vm: ModulesViewModel = viewModel(
        factory = ModulesViewModel.factory(LocalContext.current.applicationContext as PactApp),
    ),
) {
    val app = LocalContext.current.applicationContext as PactApp
    val state by vm.state.collectAsStateWithLifecycle()
    val on by app.modules.state.collectAsStateWithLifecycle()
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
        IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = scheme.onBackground)
        }
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineLarge,
            color = scheme.onBackground,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(16.dp))
        KillSwitchCard(state.kill, onEngage = vm::engageKill, onRelease = vm::releaseKill)
        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(scheme.surface),
        ) {
            StatusRow("Modules", modulesLine(on, state.status), onClick = onOpenModules)
            RowDivider()
            StatusRow("Permissions", permissionsLine(permissions, state.kill.on, state.kill.leftMs), onClick = onOpenPermissions)
        }
        Spacer(Modifier.height(28.dp))
    }
}
