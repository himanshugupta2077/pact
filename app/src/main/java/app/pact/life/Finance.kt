package app.pact.life

import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The finance cube's numbers: a snapshot made on the Mac and fetched from the server. Whole
 * rupees. Nothing is typed on the phone, and a part the snapshot leaves out is simply not shown.
 */
data class Finance(
    val asOf: LocalDate? = null,
    val emergency: EmergencyFund? = null,
    val savings: Savings? = null,
    val investments: Investments? = null,
    val budget: Budget? = null,
    val bigExpenses: List<BigExpense> = emptyList(),
)

/** [shouldBe] is where the plan puts the fund by now; the verdict is read against it. */
data class EmergencyFund(val balance: Long, val goal: Long, val shouldBe: Long? = null, val monthAgo: Long? = null)

data class Savings(val inBanks: Long, val cardBills: Long = 0, val emiLeft: Long = 0) {
    /** What the banks hold once this month's card bills and instalment are paid. */
    val free: Long get() = inBanks - cardBills - emiLeft
}

data class Investments(val putIn: Long, val worth: Long) {
    val gain: Long get() = worth - putIn
}

/** Where a month's take-home goes. [emi] stops counting after [emiEnds]. */
data class Budget(
    val takeHome: Long,
    val emi: Long = 0,
    val emiEnds: YearMonth? = null,
    val fixed: Long = 0,
    val everyday: Long = 0,
    val fund: Long = 0,
) {
    fun emiIn(month: YearMonth): Long = if (emiEnds != null && month.isAfter(emiEnds)) 0 else emi

    /** What is left to save in [month] after the instalment and the three buckets. */
    fun left(month: YearMonth): Long = takeHome - emiIn(month) - fixed - everyday - fund
}

data class BigExpense(val name: String, val amount: Long, val month: YearMonth? = null, val paid: Boolean = false)

/** Traffic light for the whole picture. */
enum class Health(val label: String) { GOOD("Good"), NORMAL("Normal"), BAD("Bad") }

data class Verdict(val health: Health, val reason: String)

object Finances {
    /** Past this many days the numbers are shown as old. */
    const val OLD_AFTER_DAYS = 45

    /** A fund this close to its line still reads as normal. */
    private const val NEAR = 0.75

    private val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
    private val MONTH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

    /**
     * Bad when the bills owed are more than the banks hold, or the emergency fund is well behind
     * its line; good when the fund is on the line or full; normal in between. Null with nothing
     * to judge.
     */
    fun verdict(f: Finance): Verdict? {
        val cash = f.savings?.takeIf { it.free < 0 }?.let {
            Verdict(Health.BAD, "Bills owed are ${Money.short(-it.free)} more than the banks hold.")
        }
        val fund = f.emergency?.let { e ->
            val line = e.shouldBe?.coerceAtMost(e.goal)
            when {
                e.goal > 0 && e.balance >= e.goal -> Verdict(Health.GOOD, "Emergency fund is full.")
                line == null -> when {
                    e.monthAgo != null && e.balance > e.monthAgo ->
                        Verdict(Health.NORMAL, "Emergency fund grew ${Money.short(e.balance - e.monthAgo)} in a month.")
                    else -> Verdict(Health.BAD, "Emergency fund hasn't grown in a month.")
                }
                e.balance >= line -> Verdict(Health.GOOD, "Emergency fund is on track.")
                e.balance >= line * NEAR -> Verdict(Health.NORMAL, "Emergency fund is ${Money.short(line - e.balance)} behind.")
                else -> Verdict(Health.BAD, "Emergency fund is ${Money.short(line - e.balance)} behind.")
            }
        }
        return listOfNotNull(cash, fund).maxByOrNull { it.health.ordinal }
    }

    fun old(f: Finance, today: LocalDate): Boolean =
        f.asOf != null && ChronoUnit.DAYS.between(f.asOf, today) > OLD_AFTER_DAYS

    /** The big expenses still to pay, the nearest first. */
    fun planned(f: Finance): List<BigExpense> = f.bigExpenses.filter { !it.paid }.sortedBy { it.month ?: YearMonth.of(9999, 12) }

    /** What big expenses took in [month]. */
    fun paidIn(f: Finance, month: YearMonth): Long = f.bigExpenses.filter { it.paid && it.month == month }.sumOf { it.amount }

    /** "Jan". The year is added only where it could be mistaken: a past year, or eleven months off or more. */
    fun month(month: YearMonth, today: LocalDate): String {
        val now = YearMonth.from(today)
        val near = month.year == today.year || (month.isAfter(now) && month.isBefore(now.plusMonths(11)))
        return (if (near) MONTH else MONTH_YEAR).format(month)
    }

    /** Null when the text isn't a snapshot at all; a part that is missing or broken is left out. */
    fun parse(text: String): Finance? {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        fun JSONObject.amount(key: String): Long? = if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() }?.roundToLong() else null
        fun yearMonth(value: String?): YearMonth? = runCatching { YearMonth.parse(value.orEmpty().take(7)) }.getOrNull()
        val finance = Finance(
            asOf = runCatching { LocalDate.parse(o.optString("as_of")) }.getOrNull(),
            emergency = o.optJSONObject("emergency_fund")?.let { e ->
                val balance = e.amount("balance") ?: return@let null
                val goal = e.amount("goal") ?: return@let null
                EmergencyFund(balance, goal, e.amount("should_be_by_now"), e.amount("balance_a_month_ago"))
            },
            savings = o.optJSONObject("savings")?.let { s ->
                Savings(s.amount("in_banks") ?: return@let null, s.amount("card_bills_owed") ?: 0, s.amount("emi_left_this_month") ?: 0)
            },
            investments = o.optJSONObject("investments")?.let { i ->
                Investments(i.amount("put_in") ?: return@let null, i.amount("worth_now") ?: return@let null)
            },
            budget = o.optJSONObject("budget")?.let { b ->
                Budget(
                    takeHome = b.amount("take_home") ?: return@let null,
                    emi = b.amount("emi") ?: 0,
                    emiEnds = yearMonth(b.optString("emi_ends")),
                    fixed = b.amount("fixed") ?: 0,
                    everyday = b.amount("everyday") ?: 0,
                    fund = b.amount("fund") ?: 0,
                )
            },
            bigExpenses = o.optJSONArray("big_expenses")?.let { list ->
                List(list.length()) { list.optJSONObject(it) }.mapNotNull { e ->
                    val name = e?.optString("name").orEmpty().trim()
                    val amount = e?.amount("amount")
                    if (e == null || name.isEmpty() || amount == null) null
                    else BigExpense(name, amount, yearMonth(e.optString("month")), e.optString("state") == "paid")
                }
            }.orEmpty(),
        )
        return finance.takeIf { it != Finance() }
    }
}

/** Rupees, the way they are said: thousands as k, lakhs as L, crores as Cr. */
object Money {
    /** "₹52.3k", "₹2.75L", "₹36L", "−₹6.1k". */
    fun short(amount: Long): String {
        val a = abs(amount)
        val k = (a / 100.0).roundToLong() / 10.0
        val lakh = (a / 1_000.0).roundToLong() / 100.0
        val crore = (a / 100_000.0).roundToLong() / 100.0
        val body = when {
            a < 1_000 -> a.toString()
            k < 100 -> trim(k) + "k"
            lakh < 100 -> trim(lakh) + "L"
            else -> trim(crore) + "Cr"
        }
        return (if (amount < 0) "−" else "") + "₹" + body
    }

    /** "₹3,07,250": the last three digits, then pairs. */
    fun full(amount: Long): String {
        val digits = abs(amount).toString()
        val head = digits.dropLast(3)
        val grouped = if (head.isEmpty()) digits else head.reversed().chunked(2).joinToString(",").reversed() + "," + digits.takeLast(3)
        return (if (amount < 0) "−" else "") + "₹" + grouped
    }

    private fun trim(value: Double): String = String.format(Locale.ENGLISH, "%.2f", value).trimEnd('0').trimEnd('.')
}
