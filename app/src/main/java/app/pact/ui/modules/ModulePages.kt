package app.pact.ui.modules

import android.app.StatusBarManager
import android.content.ComponentName
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import app.pact.R
import app.pact.enforce.ColourLog
import app.pact.enforce.ColourPeek
import app.pact.enforce.ColourTile
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pact.PactApp
import app.pact.calls.CallBook
import app.pact.calls.CallCategory
import app.pact.calls.CallWatch
import app.pact.enforce.PactAdmin
import app.pact.helper.Helper
import app.pact.hotspot.Relay
import app.pact.macalert.CodeToMac
import app.pact.macalert.MacAlert
import app.pact.modules.Module
import app.pact.ui.common.LockedNote
import app.pact.ui.common.SwitchRow
import app.pact.ui.theme.pactFieldColors
import app.pact.ui.common.rememberUnlocked
import app.pact.util.ModuleLog
import app.pact.util.hasNotificationAccess
import app.pact.util.hasUsageAccess

/** Shared frame: back, title, what it does, its state, its switch, then the module's own part. */
@Composable
fun ModulePage(
    module: Module,
    onBack: () -> Unit,
    vm: ModulesViewModel = viewModel(
        factory = ModulesViewModel.factory(LocalContext.current.applicationContext as PactApp),
    ),
    content: @Composable ColumnScope.(PactApp) -> Unit,
) {
    val app = LocalContext.current.applicationContext as PactApp
    val scheme = MaterialTheme.colorScheme
    val snapshot by vm.state.collectAsStateWithLifecycle()
    val modules by app.modules.state.collectAsStateWithLifecycle()
    val unlocked = rememberUnlocked()
    val on = modules[module] == true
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
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text(module.title, style = MaterialTheme.typography.headlineLarge, color = scheme.onBackground)
            Spacer(Modifier.height(6.dp))
            Text(module.blurb, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            snapshot.status[module]?.let { StatusLine(it) }
            Spacer(Modifier.height(20.dp))
            SwitchRow(
                title = if (on) "On" else "Off",
                body = if (module.locked && !unlocked) "Locked. Change it from the Mac: pact-unlock module ${module.id} on|off" else "Changes apply at once.",
                checked = on,
                enabled = unlocked || !module.locked,
                onChange = { app.modules.set(module, it) },
            )
            Spacer(Modifier.height(24.dp))
            content(app)
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LinkRow(title: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surface)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onBackground, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = scheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun FactRow(label: String, value: String, tone: Tone) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = toneColor(tone))
    }
}

/** Newest first, small mono type: the module's own log. */
@Composable
private fun LogLines(lines: List<String>) {
    val scheme = MaterialTheme.colorScheme
    if (lines.isEmpty()) {
        Body("Nothing logged yet.")
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surface)
            .padding(12.dp),
    ) {
        lines.forEach { line ->
            Text(
                line.replace(Regex("^\\d{4}-(\\d\\d-\\d\\d)T(\\d\\d:\\d\\d):\\d\\d[+-]\\d\\d:\\d\\d"), "$1 $2"),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
    }
}

@Composable
fun LimitsContent(onOpenApps: () -> Unit, onOpenGroups: () -> Unit) {
    Body("With limits off, Pact still counts time per app and group but never blocks or mutes anything.")
    Spacer(Modifier.height(16.dp))
    LinkRow("Apps and their limits", onOpenApps)
    LinkRow("Groups", onOpenGroups)
}

@Composable
fun WebsitesContent(app: PactApp) {
    val scheme = MaterialTheme.colorScheme
    val sites by app.focus.blockedSites.collectAsStateWithLifecycle()
    val unlocked = rememberUnlocked()
    var draft by remember { mutableStateOf("") }
    Heading("Blocked sites")
    Body("Closed in Chrome, Brave, Firefox and other common browsers. youtube.com covers m.youtube.com too.")
    Spacer(Modifier.height(8.dp))
    sites.sorted().forEach { host ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(host, style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground, modifier = Modifier.weight(1f))
            if (unlocked) {
                TextButton(onClick = { app.focus.removeSite(host) }) { Text("Remove", color = scheme.onSurfaceVariant) }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    if (!unlocked) {
        LockedNote()
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(100) },
                modifier = Modifier.weight(1f),
                placeholder = { Text("e.g. facebook.com") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                shape = RoundedCornerShape(14.dp),
                colors = pactFieldColors(),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = { if (app.focus.addSite(draft) != null) draft = "" },
                enabled = draft.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onBackground),
            ) { Text("Add", color = scheme.onBackground) }
        }
    }
}

@Composable
fun BlackAndWhiteContent(app: PactApp) {
    val colorApps by app.focus.colorApps.collectAsStateWithLifecycle()
    val greyOn by app.focus.grayscale.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Re-read every second so the countdown and today's count stay current.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val peekEnd = remember(now) { ColourPeek.until(context) }
    val (peeks, peekMinutes) = remember(now / 30_000) { ColourLog.today(context) }

    if (greyOn) {
        Heading("Colour for a few minutes")
        Body("Instead of switching black and white off, take colour for 5 minutes. It goes back to grey by itself. The notification adds 5 or 10 more, or ends it early. The Colour tile in quick settings does the same.")
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (peekEnd > 0) {
                val left = ((peekEnd - now) / 1000).coerceAtLeast(0)
                Text("${left / 60}:${"%02d".format(left % 60)} left", style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp))
                OutlinedButton(onClick = { ColourPeek.add(context, 5) }) { Text("+5") }
                OutlinedButton(onClick = { ColourPeek.add(context, 10) }) { Text("+10") }
                TextButton(onClick = { ColourPeek.greyNow(context) }) { Text("Grey now") }
            } else {
                OutlinedButton(onClick = { ColourPeek.add(context, ColourPeek.MINUTES) }) { Text("Colour for 5 minutes") }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            TextButton(onClick = {
                context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                    ComponentName(context, ColourTile::class.java), "Colour",
                    android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_colour),
                    context.mainExecutor,
                ) { }
            }) { Text("Add the Colour tile to quick settings") }
        }
        Body(if (peeks == 0) "No colour peeks today." else "Today: $peeks ${if (peeks == 1) "peek" else "peeks"}, $peekMinutes min of colour.")
        Spacer(Modifier.height(24.dp))
    }
    Body("Color comes back during video calls (WhatsApp too, with your camera off), on photos and the camera in WhatsApp, and in these apps. Add an app from its page under Limits > Apps.")
    Spacer(Modifier.height(16.dp))
    Heading("Kept in color")
    if (colorApps.isEmpty()) Body("None.")
    colorApps.map { app.installed.labelOf(it) }.sorted().forEach { label ->
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(vertical = 4.dp))
    }
}

@Composable
fun PaymentContent(app: PactApp) {
    val apps by app.focus.paymentApps.collectAsStateWithLifecycle()
    Body("While one of these is in front, Pact switches off accessibility services, Developer options and USB and wireless debugging. It puts back exactly what was on when you leave, after 20 minutes, or when the screen goes off. Up to 30 minutes a day.")
    Spacer(Modifier.height(8.dp))
    Body("The helper stops with USB debugging and starts again on its own when you leave, no Wi-Fi needed.")
    Spacer(Modifier.height(16.dp))
    Heading("Payment apps")
    val installed = apps.filter { runCatching { app.packageManager.getPackageInfo(it, 0) }.isSuccess }
    installed.map { app.installed.labelOf(it) }.sorted().forEach { label ->
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(vertical = 4.dp))
    }
    if (installed.size < apps.size) Body("${apps.size - installed.size} more on the list aren't installed.")
}

@Composable
fun ProtectionContent(app: PactApp, onOpenSetup: () -> Unit) {
    val context = LocalContext.current
    val unlocked = rememberUnlocked()
    Heading("Right now")
    FactRow("Limits, hours and sites", if (unlocked) "Unlocked" else "Locked to the Mac", if (unlocked) Tone.WATCH else Tone.GOOD)
    FactRow("Uninstall", if (PactAdmin.isActive(context)) "Blocked" else "Allowed", if (PactAdmin.isActive(context)) Tone.GOOD else Tone.WATCH)
    FactRow("Accessibility", if (ModuleStatuses.accessibilityOn(context)) "On" else "Off", if (ModuleStatuses.accessibilityOn(context)) Tone.GOOD else Tone.BAD)
    FactRow("Usage access", if (hasUsageAccess(context)) "On" else "Off", if (hasUsageAccess(context)) Tone.GOOD else Tone.BAD)
    FactRow("Notification access", if (hasNotificationAccess(context)) "On" else "Off", if (hasNotificationAccess(context)) Tone.GOOD else Tone.WATCH)
    Spacer(Modifier.height(12.dp))
    Body("Pact closes the Settings pages that could switch it off and turns its accessibility service back on if it goes off (not while payment mode or the payment switch has it off). With Limits on, it also keeps automatic time on and wireless debugging off. To uninstall Pact, run pact-unlock release from the Mac first.")
    Spacer(Modifier.height(16.dp))
    LinkRow("Permissions", onOpenSetup)
}

@Composable
fun HelperContent(app: PactApp) {
    val context = LocalContext.current
    Heading("How it works")
    Body("Android lets only the system or the adb shell turn the hotspot on. The helper is a small process with adb-shell rights. Pact starts it by connecting to the phone's own adb with its key: over adb port ${Helper.LOCAL_PORT} when that is open, otherwise by switching wireless debugging on for a few seconds, which Android allows only on Wi-Fi.")
    Spacer(Modifier.height(8.dp))
    Body("It answers only Pact, knows only a few commands (hotspot on, off), and stops at reboot or when payment mode turns USB debugging off. Pact starts it again on its own. Port ${Helper.LOCAL_PORT} stays open until the phone restarts, so after a restart the first start needs Wi-Fi once or pact-unlock helper over USB. Until then the hotspot module taps the Quick Settings tile instead.")
    Spacer(Modifier.height(16.dp))
    FactRow("Paired", if (Helper.isPaired(context)) "Yes" else "No: run pact-unlock pair", if (Helper.isPaired(context)) Tone.GOOD else Tone.BAD)
    Spacer(Modifier.height(16.dp))
    Heading("Recent")
    LogLines(ModuleLog.tail(context, "helper", 20))
}

@Composable
fun HotspotContent(app: PactApp) {
    val context = LocalContext.current
    Heading("How the Mac asks")
    Body("Over home Wi-Fi (a secret address on port 8080), through an ntfy topic when the Mac or the server is online, and over Bluetooth when the Mac has no network at all. Pact turns the hotspot on through the helper.")
    Spacer(Modifier.height(16.dp))
    Heading("Recent")
    LogLines(Relay.tail(context, 25).lines().filter { it.isNotBlank() }.reversed())
}

@Composable
fun MacAlertsContent(app: PactApp) {
    val context = LocalContext.current
    Heading("How it works")
    Body("Each Instagram notification goes to the Mac over Tailscale and is cleared from the phone at once. The Mac keeps the list of people to watch and shows a banner with a sound only for them. While the Mac is asleep or away, up to 50 wait here for 12 hours. The log below has no message text.")
    Spacer(Modifier.height(16.dp))
    Heading("Recent")
    LogLines(ModuleLog.tail(context, MacAlert.MODULE, 20))
}

@Composable
fun CodeToMacContent() {
    val context = LocalContext.current
    Heading("How it works")
    Body("When a text message with a one-time code arrives, the code goes to the Mac over Tailscale and lands on its clipboard. Only the code and the sender are sent. If the Mac is asleep or away for a minute, the code is dropped.")
    if (!CodeToMac.canReadTexts(context)) {
        Spacer(Modifier.height(16.dp))
        Heading("Pact can't see texts")
        Body("Allow it once from the Mac:\nadb shell pm grant app.pact android.permission.RECEIVE_SMS")
    }
    Spacer(Modifier.height(16.dp))
    Heading("Recent")
    LogLines(ModuleLog.tail(context, CodeToMac.MODULE, 20))
}

@Composable
fun CallsContent(onOpenRecordings: () -> Unit) {
    val context = LocalContext.current
    LinkRow("Recordings", onOpenRecordings)
    Spacer(Modifier.height(16.dp))
    Heading("Don't record")
    Body("Calls with these people are left alone, on WhatsApp and the phone. Use the name as it is in your contacts. For a WhatsApp group, type the group's name: the phone isn't told who is in it.")
    NotRecordedList()
    Spacer(Modifier.height(24.dp))
    Heading("How it works")
    Body("When a call starts, in the Phone app or any other, Pact's helper records it until it ends. You are on the left channel and the other side on the right. A notification shows while it records, with Stop and Discard. If you mute yourself in the call app, your mic is still recorded here.")
    Body("Each recording is copied to the Mac, sorted into Work, Family, Friends or Other, and transcribed there. The phone keeps its copy.")
    Spacer(Modifier.height(16.dp))
    var changes by remember { mutableIntStateOf(0) }
    val unsorted = remember(changes) {
        CallBook.all(context).filter { it.category.isEmpty() && it.who.isNotEmpty() }.distinctBy { CallBook.keys(it.who, it.number).first() }
    }
    if (unsorted.isNotEmpty()) {
        Heading("Who is this?")
        Body("Their calls so far and from now on go in that folder.")
        for (call in unsorted.take(20)) {
            Text(call.who, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (category in CallCategory.entries) {
                    TextButton(onClick = {
                        CallWatch.answered(context, call.stamp, category)
                        changes++
                    }) { Text(category.label) }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    Heading("Recent")
    LogLines(ModuleLog.tail(context, CallWatch.MODULE, 20))
}
