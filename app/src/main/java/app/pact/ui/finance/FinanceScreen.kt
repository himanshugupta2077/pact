package app.pact.ui.finance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pact.PactApp
import app.pact.life.BigExpense
import app.pact.life.Budget
import app.pact.life.Dates
import app.pact.life.EmergencyFund
import app.pact.life.Finance
import app.pact.life.Finances
import app.pact.life.Health
import app.pact.life.Money
import app.pact.ui.theme.Amber
import app.pact.ui.theme.Calm
import app.pact.ui.theme.Danger
import app.pact.ui.theme.Rust
import app.pact.ui.theme.Sage
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

fun healthColor(health: Health): Color = when (health) {
    Health.GOOD -> Sage
    Health.NORMAL -> Amber
    Health.BAD -> Danger
}

/** "As of Sun 27 Dec", and that they are old when they are. */
fun asOfLine(finance: Finance, today: LocalDate): String = when {
    finance.asOf == null -> ""
    Finances.old(finance, today) -> "As of ${Dates.day(finance.asOf, today)}: these numbers are old"
    else -> "As of ${Dates.day(finance.asOf, today)}"
}

/** "due Jan", "paid Dec"; "planned" or "paid" when the snapshot gives no month. */
fun expenseWhen(expense: BigExpense, today: LocalDate): String {
    val month = expense.month?.let { Finances.month(it, today) }
    return when {
        month == null -> if (expense.paid) "paid" else "planned"
        expense.paid -> "paid $month"
        else -> "due $month"
    }
}

/** "Down ₹6,120 (2.4%)". */
fun gainLine(putIn: Long, gain: Long): String {
    val percent = if (putIn > 0) " (%.1f%%)".format(java.util.Locale.ENGLISH, abs(gain) * 100.0 / putIn) else ""
    return (if (gain < 0) "Down " else "Up ") + Money.full(abs(gain)) + percent
}

/** One slice of a month's money. */
data class Slice(val label: String, val amount: Long, val color: Color)

/** The month's take-home, cut into where it goes; what is left to save comes last. */
fun slices(budget: Budget, month: YearMonth): List<Slice> = listOf(
    Slice("Instalment", budget.emiIn(month), Rust),
    Slice("Fixed bills", budget.fixed, Amber),
    Slice("Everyday", budget.everyday, Calm),
    Slice("Big buys", budget.fund, Color(0xFF8A8276)),
    Slice("Left to save", budget.left(month).coerceAtLeast(0), Sage),
).filter { it.amount > 0 }

/** Good, Normal or Bad, with its colour. */
@Composable
fun HealthPill(health: Health, modifier: Modifier = Modifier) {
    val color = healthColor(health)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.18f))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(health.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

/** The fund against its goal, with a mark where the plan puts it by now. */
@Composable
fun FundBar(fund: EmergencyFund, color: Color, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val track = scheme.outlineVariant
    val mark = scheme.onBackground
    Canvas(modifier.fillMaxWidth().height(14.dp)) {
        val bar = 8.dp.toPx()
        val top = (size.height - bar) / 2
        val round = CornerRadius(bar / 2)
        fun share(amount: Long) = if (fund.goal <= 0) 0f else (amount.toFloat() / fund.goal).coerceIn(0f, 1f)
        drawRoundRect(track, Offset(0f, top), Size(size.width, bar), round)
        val filled = size.width * share(fund.balance)
        if (filled > 0f) drawRoundRect(color, Offset(0f, top), Size(filled.coerceAtLeast(bar), bar), round)
        fund.shouldBe?.takeIf { it in 1 until fund.goal }?.let {
            val x = size.width * share(it)
            drawLine(mark, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
        }
    }
}

/** Where a month's money goes, as one bar. */
@Composable
private fun MoneyBar(slices: List<Slice>, modifier: Modifier = Modifier) {
    val total = slices.sumOf { it.amount }.coerceAtLeast(1)
    Row(modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (slice in slices) Box(Modifier.weight(slice.amount.toFloat() / total).fillMaxSize().background(slice.color))
    }
}

/** Everything the snapshot holds, read-only. The home cube is the short form of this page. */
@Composable
fun FinanceScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as PactApp
    val scheme = MaterialTheme.colorScheme
    val finance by app.finance.finance.collectAsStateWithLifecycle()
    val today = remember { LocalDate.now() }
    val month = YearMonth.from(today)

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
        val f = finance
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.padding(horizontal = 8.dp)) {
                val verdict = f?.let(Finances::verdict)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Finance", style = MaterialTheme.typography.headlineLarge, color = scheme.onBackground, modifier = Modifier.weight(1f))
                    verdict?.let { HealthPill(it.health) }
                }
                if (f == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "No numbers yet. They come from the Mac after a statement check; nothing is typed here.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = scheme.onSurfaceVariant,
                    )
                    return@Column
                }
                verdict?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it.reason, style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)
                }
                asOfLine(f, today).takeIf { it.isNotEmpty() }?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = if (Finances.old(f, today)) Amber else scheme.onSurfaceVariant)
                }
            }
            if (f == null) return@Column

            f.emergency?.let { fund ->
                Card("Emergency fund") {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(Money.full(fund.balance), style = MaterialTheme.typography.headlineMedium, color = scheme.onBackground)
                        Text(
                            "  of ${Money.full(fund.goal)}",
                            style = MaterialTheme.typography.bodyLarge,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 3.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    FundBar(fund, healthColor(Finances.verdict(Finance(emergency = fund))?.health ?: Health.NORMAL))
                    Spacer(Modifier.height(6.dp))
                    fund.shouldBe?.let { Line("Should be by now", Money.full(it)) }
                    fund.monthAgo?.let { Line("A month ago", Money.full(it)) }
                }
            }

            f.savings?.let { s ->
                Card("Cash") {
                    Line("In the banks", Money.full(s.inBanks))
                    if (s.cardBills != 0L) Line("Card bills owed", Money.full(-s.cardBills))
                    if (s.emiLeft != 0L) Line("Instalment left this month", Money.full(-s.emiLeft))
                    Rule()
                    Line("After bills", Money.full(s.free), strong = true, valueColor = if (s.free < 0) Danger else null)
                }
            }

            f.investments?.let { i ->
                Card("Investments") {
                    Line("Put in", Money.full(i.putIn))
                    Line("Worth now", Money.full(i.worth), strong = true)
                    if (i.gain != 0L) Line(gainLine(i.putIn, i.gain), "", labelColor = if (i.gain < 0) Danger else Sage)
                }
            }

            f.budget?.let { b ->
                Card("A month's money") {
                    val parts = slices(b, month)
                    Line("Take-home", Money.full(b.takeHome))
                    Spacer(Modifier.height(8.dp))
                    MoneyBar(parts)
                    Spacer(Modifier.height(8.dp))
                    for (part in parts) {
                        val ends = b.emiEnds?.takeIf { part.label == "Instalment" }?.let { " · ends ${Finances.month(it, today)}" }.orEmpty()
                        Line(part.label + ends, Money.full(part.amount), dot = part.color, strong = part.label == "Left to save")
                    }
                    if (b.left(month) < 0) Line("Short each month", Money.full(-b.left(month)), valueColor = Danger, strong = true)
                    b.emiEnds?.takeIf { !month.isAfter(it) && b.emi > 0 }?.let { ends ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "From ${Finances.month(ends.plusMonths(1), today)}, with the instalment over: ${Money.full(b.left(ends.plusMonths(1)))} left to save.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (f.bigExpenses.isNotEmpty()) {
                Card("Big expenses") {
                    val paid = Finances.paidIn(f, month)
                    val fund = f.budget?.fund ?: 0
                    if (paid > 0 && fund > 0) {
                        Text(
                            "${Money.full(paid)} paid in ${Finances.month(month, today)}, of ${Money.full(fund)} a month for big buys.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (paid > fund) Amber else scheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    for (e in Finances.planned(f) + f.bigExpenses.filter { it.paid }.sortedByDescending { it.month }) {
                        Line("${e.name} · ${expenseWhen(e, today)}", Money.full(e.amount), strong = !e.paid, labelColor = if (e.paid) scheme.onSurfaceVariant else scheme.onBackground)
                    }
                }
            }

            Text(
                "These numbers come from the Mac after each statement check. Nothing is typed here.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(scheme.surface)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun Rule() {
    Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

@Composable
private fun Line(
    label: String,
    value: String,
    strong: Boolean = false,
    dot: Color? = null,
    labelColor: Color? = null,
    valueColor: Color? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.size(10.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor ?: if (strong) scheme.onBackground else scheme.onSurfaceVariant,
            // A long label takes a second line, and never runs into the amount.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
            color = valueColor ?: scheme.onBackground,
            maxLines = 1,
        )
    }
}
