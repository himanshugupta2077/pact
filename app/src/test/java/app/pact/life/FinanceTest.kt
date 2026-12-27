package app.pact.life

import app.pact.ui.finance.expenseWhen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** Every amount here is made up. */
class FinanceTest {
    private val today = LocalDate.parse("2027-03-10")

    @Test
    fun `rupees the way they are said`() {
        assertEquals(
            listOf("₹0", "₹950", "₹1k", "₹52.3k", "₹30k", "₹1L", "₹2.5L", "₹2.75L", "₹36L", "₹1Cr", "₹1.25Cr", "−₹6.1k"),
            listOf(0L, 950, 1_000, 52_340, 30_000, 99_960, 250_000, 274_960, 3_600_000, 10_000_000, 12_500_000, -6_120).map { Money.short(it) },
        )
        assertEquals(
            listOf("₹0", "₹950", "₹1,000", "₹52,340", "₹3,07,250", "₹36,00,000", "₹1,25,00,000", "−₹6,120"),
            listOf(0L, 950, 1_000, 52_340, 307_250, 3_600_000, 12_500_000, -6_120).map { Money.full(it) },
        )
    }

    @Test
    fun `the verdict follows the emergency fund against its line`() {
        fun fund(balance: Long, shouldBe: Long? = 80_000, monthAgo: Long? = null) =
            Finances.verdict(Finance(emergency = EmergencyFund(balance, 200_000, shouldBe, monthAgo)))!!
        assertEquals(Verdict(Health.GOOD, "Emergency fund is full."), fund(200_000))
        assertEquals(Verdict(Health.GOOD, "Emergency fund is on track."), fund(80_000))
        assertEquals(Verdict(Health.NORMAL, "Emergency fund is ₹20k behind."), fund(60_000))
        assertEquals(Verdict(Health.BAD, "Emergency fund is ₹50k behind."), fund(30_000))
        assertEquals("a line past the goal is the goal", Health.GOOD, fund(200_000, shouldBe = 300_000).health)
        // With no line, a month's growth is all there is to go on.
        assertEquals(Verdict(Health.NORMAL, "Emergency fund grew ₹10k in a month."), fund(40_000, shouldBe = null, monthAgo = 30_000))
        assertEquals(Health.BAD, fund(40_000, shouldBe = null, monthAgo = 40_000).health)
        assertNull(Finances.verdict(Finance(investments = Investments(1, 1))))
    }

    @Test
    fun `owing more than the banks hold is bad whatever the fund says`() {
        val f = Finance(emergency = EmergencyFund(200_000, 200_000), savings = Savings(inBanks = 30_000, cardBills = 25_000, emiLeft = 15_000))
        assertEquals(-10_000L, f.savings!!.free)
        assertEquals(Verdict(Health.BAD, "Bills owed are ₹10k more than the banks hold."), Finances.verdict(f))
        assertEquals(Health.GOOD, Finances.verdict(f.copy(savings = Savings(60_000, 25_000, 15_000)))!!.health)
    }

    @Test
    fun `a month's money, and what the end of an instalment frees`() {
        val b = Budget(takeHome = 100_000, emi = 30_000, emiEnds = YearMonth.parse("2027-04"), fixed = 12_000, everyday = 18_000, fund = 8_000)
        assertEquals(32_000L, b.left(YearMonth.parse("2027-03")))
        assertEquals("its last month still counts", 32_000L, b.left(YearMonth.parse("2027-04")))
        assertEquals(62_000L, b.left(YearMonth.parse("2027-05")))
        assertEquals("with no end it never stops", 32_000L, b.copy(emiEnds = null).left(YearMonth.parse("2030-01")))
    }

    @Test
    fun `big expenses, and numbers that have gone old`() {
        val f = Finance(
            asOf = LocalDate.parse("2027-03-01"),
            bigExpenses = listOf(
                BigExpense("Laptop", 90_000, YearMonth.parse("2027-06")),
                BigExpense("Goa trip", 7_000, YearMonth.parse("2027-03"), paid = true),
                BigExpense("Insurance", 40_000, YearMonth.parse("2027-04")),
                BigExpense("Shoes", 4_000, YearMonth.parse("2027-03"), paid = true),
            ),
        )
        assertEquals(listOf("Insurance", "Laptop"), Finances.planned(f).map { it.name })
        assertEquals(11_000L, Finances.paidIn(f, YearMonth.parse("2027-03")))
        assertEquals(0L, Finances.paidIn(f, YearMonth.parse("2027-04")))
        assertFalse(Finances.old(f, today))
        assertTrue(Finances.old(f, LocalDate.parse("2027-04-16")))
        assertFalse("no date, nothing to call old", Finances.old(f.copy(asOf = null), LocalDate.parse("2030-01-01")))
        assertEquals(
            listOf("Jan", "Apr", "Dec", "Jan", "Feb 2028", "Dec 2026"),
            listOf("2027-01", "2027-04", "2027-12", "2028-01", "2028-02", "2026-12").map { Finances.month(YearMonth.parse(it), today) },
        )
    }

    @Test
    fun `when a big expense falls, in two words`() {
        assertEquals("due Apr", expenseWhen(BigExpense("Insurance", 40_000, YearMonth.parse("2027-04")), today))
        assertEquals("paid Mar", expenseWhen(BigExpense("Goa trip", 7_000, YearMonth.parse("2027-03"), paid = true), today))
        assertEquals("planned", expenseWhen(BigExpense("Laptop", 90_000, null), today))
        assertEquals("paid", expenseWhen(BigExpense("Shoes", 4_000, null, paid = true), today))
    }

    @Test
    fun `a snapshot is read, and a part that is missing is left out`() {
        val text = """{
          "as_of": "2027-03-01",
          "emergency_fund": {"balance": 60000, "goal": 200000, "should_be_by_now": 80000, "balance_a_month_ago": 50000},
          "savings": {"in_banks": 70000, "card_bills_owed": 12000, "emi_left_this_month": 0},
          "investments": {"put_in": 100000, "worth_now": 104500.4},
          "budget": {"take_home": 100000, "emi": 30000, "emi_ends": "2027-04", "fixed": 12000, "everyday": 18000, "fund": 8000},
          "big_expenses": [
            {"name": "Goa trip", "amount": 7000, "month": "2027-03", "state": "paid"},
            {"name": "Insurance", "amount": 40000, "month": "2027-04", "state": "planned"},
            {"name": "", "amount": 1}, {"name": "No amount"}, 7
          ]
        }"""
        assertEquals(
            Finance(
                asOf = LocalDate.parse("2027-03-01"),
                emergency = EmergencyFund(60_000, 200_000, 80_000, 50_000),
                savings = Savings(70_000, 12_000, 0),
                investments = Investments(100_000, 104_500),
                budget = Budget(100_000, 30_000, YearMonth.parse("2027-04"), 12_000, 18_000, 8_000),
                bigExpenses = listOf(
                    BigExpense("Goa trip", 7_000, YearMonth.parse("2027-03"), paid = true),
                    BigExpense("Insurance", 40_000, YearMonth.parse("2027-04")),
                ),
            ),
            Finances.parse(text),
        )
        val part = Finances.parse("""{"savings": {"in_banks": 5000}, "emergency_fund": {"balance": 1}, "budget": "soon"}""")
        assertEquals(Finance(savings = Savings(5_000)), part)
    }

    @Test
    fun `what isn't a snapshot is refused`() {
        assertNull(Finances.parse(""))
        assertNull(Finances.parse("[]"))
        assertNull(Finances.parse("{}"))
        assertNull(Finances.parse("""{"note": "nothing here"}"""))
    }
}
