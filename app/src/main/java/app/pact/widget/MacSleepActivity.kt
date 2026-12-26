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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.TimePickerState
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
import app.pact.ship.NapUnit
import app.pact.ship.customSeconds
import app.pact.ship.napLength
import app.pact.ship.napProblem
import app.pact.ship.napText
import app.pact.ship.nextAt
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Ink
import app.pact.ui.theme.Paper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime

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

private val PICKS = listOf(600L to "10 min", 1200L to "20 min", 1800L to "30 min", 2700L to "45 min", 3600L to "1 hour", 7200L to "2 hours")

/** What is picked: a time on the clock, one of [PICKS], a typed length, or no wake time. */
private enum class Choice { CLOCK, PICK, CUSTOM, LID }
private val Soft = Paper.copy(alpha = 0.65f)
private val Line = Paper.copy(alpha = 0.16f)

/** The clock in the sheet's own colours: the picked parts are paper, the rest stays quiet. */
@OptIn(ExperimentalMaterial3Api::class)
private val DialColors
    @Composable get() = TimePickerDefaults.colors(
        clockDialColor = Paper.copy(alpha = 0.08f),
        clockDialSelectedContentColor = Ink,
        clockDialUnselectedContentColor = Paper,
        selectorColor = Paper,
        periodSelectorBorderColor = Line,
        periodSelectorSelectedContainerColor = Paper.copy(alpha = 0.14f),
        periodSelectorUnselectedContainerColor = Color.Transparent,
        periodSelectorSelectedContentColor = Paper,
        periodSelectorUnselectedContentColor = Soft,
        timeSelectorSelectedContainerColor = Paper.copy(alpha = 0.14f),
        timeSelectorUnselectedContainerColor = Color.Transparent,
        timeSelectorSelectedContentColor = Paper,
        timeSelectorUnselectedContentColor = Soft,
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepSheet(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asleep by remember { mutableStateOf(MacSleep.showing(context)) }
    val last = remember { MacSleep.lastSeconds(context) }
    // The length to show under "After a while": as last sent, a typed one included.
    val length = remember { if (last != null && PICKS.none { it.first == last }) Choice.CUSTOM else Choice.PICK }
    // Opens on the clock, set to the time last picked, else about half an hour from now.
    var choice by remember { mutableStateOf(Choice.CLOCK) }
    val dial = remember {
        val at = MacSleep.lastTime(context) ?: LocalTime.now().plusMinutes(30).let { it.withMinute(it.minute / 5 * 5) }
        TimePickerState(at.hour, at.minute, is24Hour = false)
    }
    var picked by remember { mutableStateOf(if (last != null && length == Choice.PICK) last else 1200L) }
    // The typed length opens as it was last sent, else 15 min.
    var unit by remember { mutableStateOf(if (length == Choice.CUSTOM) NapUnit.of(last!!) else NapUnit.MINUTES) }
    var typed by remember { mutableStateOf(if (length == Choice.CUSTOM) (last!! / unit.seconds).toString() else "15") }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val at = LocalTime.of(dial.hour, dial.minute)
    val seconds: Long? = when (choice) {
        Choice.CLOCK -> (nextAt(at, now) - now) / 1000
        Choice.PICK -> picked
        Choice.CUSTOM -> customSeconds(typed, unit)
        Choice.LID -> null
    }
    val invalid = if (choice == Choice.CUSTOM || choice == Choice.CLOCK) napProblem(seconds) else null
    val focus = remember { FocusRequester() }
    var sending by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }

    LaunchedEffect(at) {
        now = System.currentTimeMillis()
        problem = null
    }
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
        if (sending || invalid != null) return
        val clock = at.takeIf { choice == Choice.CLOCK }
        if (clock != null) {
            // Time has moved on since the sheet was drawn: never send a wake other than the one shown.
            val shown = nextAt(clock, now)
            now = System.currentTimeMillis()
            if (nextAt(clock, now) != shown) {
                problem = "That time just passed. Sleep now would mean ${MacSleep.clock(nextAt(clock, now))}."
                return
            }
            if (napProblem((shown - now) / 1000) != null) return
        }
        sending = true
        problem = null
        scope.launch {
            val (answer, nap) = withContext(Dispatchers.IO) { MacSleep.ask(context, seconds, clock) }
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
                .imePadding()
                .padding(horizontal = 22.dp, vertical = 24.dp),
        ) {
            val nap = asleep
            if (nap != null) Asleep(nap, problem) else {
                Heading("Put the Mac to sleep")
                Spacer(Modifier.height(4.dp))
                Text("When should I wake it?", color = Soft, fontSize = 14.sp)
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun pick(new: Choice) { choice = new; problem = null; now = System.currentTimeMillis() }
                    Pick("At a time", choice == Choice.CLOCK, Modifier.weight(1f)) { pick(Choice.CLOCK) }
                    Pick("After a while", choice == Choice.PICK || choice == Choice.CUSTOM, Modifier.weight(1.2f)) {
                        if (choice != Choice.PICK && choice != Choice.CUSTOM) pick(length)
                    }
                    Pick("Don't", choice == Choice.LID, Modifier.weight(0.8f)) { pick(Choice.LID) }
                }
                Spacer(Modifier.height(18.dp))
                if (choice == Choice.CLOCK) {
                    TimePicker(dial, Modifier.align(Alignment.CenterHorizontally), colors = DialColors, layoutType = TimePickerLayoutType.Vertical)
                }
                if (choice == Choice.PICK || choice == Choice.CUSTOM) {
                    for (row in PICKS.chunked(3)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((value, label) in row) {
                                Pick(label, choice == Choice.PICK && picked == value, Modifier.weight(1f)) {
                                    choice = Choice.PICK; picked = value; problem = null; now = System.currentTimeMillis()
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Pick("Custom", choice == Choice.CUSTOM, Modifier.fillMaxWidth()) {
                        choice = Choice.CUSTOM; problem = null; now = System.currentTimeMillis()
                    }
                }
                if (choice == Choice.CUSTOM) {
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val shape = RoundedCornerShape(14.dp)
                        BasicTextField(
                            typed,
                            { typed = it.take(8); problem = null; now = System.currentTimeMillis() },
                            Modifier.weight(1.2f).heightIn(min = 48.dp).focusRequester(focus)
                                .border(1.dp, if (invalid != null) Amber else Paper, shape)
                                .semantics { contentDescription = "How long, in ${unit.label}" },
                            singleLine = true,
                            textStyle = TextStyle(color = Paper, fontSize = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                            cursorBrush = SolidColor(Paper),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { send() }),
                            decorationBox = { field -> Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { field() } },
                        )
                        for (u in NapUnit.entries.reversed()) {
                            Pick(u.label, unit == u, Modifier.weight(1f)) { unit = u; problem = null; now = System.currentTimeMillis() }
                        }
                    }
                }
                if (choice != Choice.LID) Spacer(Modifier.height(18.dp))
                Text(
                    problem ?: invalid ?: seconds?.let {
                        "Back in ${napLength(it)}, at ${MacSleep.clock(now + it * 1000L)}. I'll turn this phone's hotspot on just before, and Telegram tells you when the Mac is online."
                    } ?: "It stays asleep until you open it. The hotspot is left alone.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (problem != null || invalid != null) Amber else Soft, fontSize = 13.sp, lineHeight = 19.sp, minLines = 2,
                )
                Spacer(Modifier.height(18.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (sending || invalid != null) Paper.copy(alpha = 0.5f) else Paper)
                        .clickable(enabled = !sending && invalid == null, role = Role.Button, onClick = ::send),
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
        Text(label, color = if (on) Paper else Soft, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
