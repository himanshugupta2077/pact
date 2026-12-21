package app.pact.widget

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pact.R
import app.pact.ship.MacNap
import app.pact.ship.MacRemote
import app.pact.ship.MacSleep
import app.pact.ship.SleepAnswer
import app.pact.ship.napText
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Ink
import app.pact.ui.theme.Paper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The sheet behind the Pact widget's moon: pick when the Mac should wake, then put it to sleep.
 * Dark in both modes, like the widget it opens from.
 */
class MacSleepActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { SleepSheet(onClose = ::finish) }
    }
}

private val PICKS = listOf(10 to "10 min", 20 to "20 min", 30 to "30 min", 45 to "45 min", 60 to "1 hour", 120 to "2 hours")
private val Soft = Paper.copy(alpha = 0.65f)
private val Line = Paper.copy(alpha = 0.16f)

@Composable
private fun SleepSheet(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asleep by remember { mutableStateOf(MacSleep.showing(context)) }
    var minutes by remember { mutableStateOf(MacSleep.lastMinutes(context)) }
    var sending by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        // The lid may have been opened since: the Mac's answer brings the picks back.
        if (asleep != null) {
            withContext(Dispatchers.IO) { MacRemote.refreshNow(context) }
            if (!done) asleep = MacSleep.showing(context)
        }
        while (true) {
            delay(5_000)
            now = System.currentTimeMillis()
        }
    }

    fun send() {
        if (sending) return
        sending = true
        problem = null
        scope.launch {
            val (answer, nap) = withContext(Dispatchers.IO) { MacSleep.ask(context, minutes) }
            sending = false
            when (answer) {
                is SleepAnswer.No -> problem = answer.why
                SleepAnswer.Unknown -> {
                    asleep = nap
                    problem = "The Mac didn't confirm, so check that it slept." +
                        if (nap.wakeAtMs != null) " I'll turn the hotspot on either way." else ""
                }
                SleepAnswer.Ok -> {
                    done = true
                    asleep = nap
                    delay(2_500)
                    onClose()
                }
            }
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close", onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(Ink)
                // Taps on the sheet itself don't close it.
                .clickable(remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 24.dp),
        ) {
            val nap = asleep
            if (nap != null) Asleep(nap, problem) else {
                Heading("Put the Mac to sleep")
                Spacer(Modifier.height(4.dp))
                Text("When should I wake it?", color = Soft, fontSize = 14.sp)
                Spacer(Modifier.height(18.dp))
                for (row in PICKS.chunked(3)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((value, label) in row) {
                            Pick(label, minutes == value, Modifier.weight(1f)) { minutes = value; now = System.currentTimeMillis() }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Pick("Don't, I'll open the lid", minutes == null, Modifier.fillMaxWidth()) { minutes = null }
                Spacer(Modifier.height(18.dp))
                Text(
                    problem ?: minutes?.let {
                        "Back at ${MacSleep.clock(now + it * 60_000L)}. I'll turn this phone's hotspot on just before, and Telegram tells you when the Mac is online."
                    } ?: "It stays asleep until you open it. The hotspot is left alone.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (problem != null) Amber else Soft, fontSize = 13.sp, lineHeight = 19.sp, minLines = 2,
                )
                Spacer(Modifier.height(18.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (sending) Paper.copy(alpha = 0.5f) else Paper)
                        .clickable(enabled = !sending, role = Role.Button, onClick = ::send),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (sending) "Telling the Mac…" else "Sleep now", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun Asleep(nap: MacNap, problem: String?) {
    Heading("The Mac is asleep")
    Spacer(Modifier.height(10.dp))
    Text(napText(nap, MacSleep::clock), color = Paper, fontSize = 32.sp, lineHeight = 38.sp, fontFamily = FontFamily.Serif)
    Spacer(Modifier.height(10.dp))
    Text(
        problem ?: if (nap.wakeAtMs != null) "The hotspot comes on just before. Open the lid if you need it sooner." else "The hotspot is left alone.",
        color = if (problem != null) Amber else Soft, fontSize = 13.sp, lineHeight = 19.sp,
    )
}

@Composable
private fun Heading(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.widget_ic_moon), contentDescription = null, Modifier.size(20.dp), tint = Paper)
        Spacer(Modifier.size(10.dp))
        Text(text, color = Paper, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Pick(label: String, on: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = 48.dp).clip(shape)
            .background(if (on) Paper.copy(alpha = 0.14f) else Color.Transparent)
            .border(1.dp, if (on) Paper else Line, shape)
            .selectable(on, role = Role.RadioButton, onClick = onPick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (on) Paper else Soft, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
