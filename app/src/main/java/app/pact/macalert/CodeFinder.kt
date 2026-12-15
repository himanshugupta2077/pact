package app.pact.macalert

/**
 * Picks the one-time code out of a text message, or null when there isn't one.
 * A wrong pick overwrites the Mac's clipboard, so amounts, card endings, dates,
 * references and coupon codes are ruled out, and an unclear message gives nothing.
 */
object CodeFinder {
    private val I = RegexOption.IGNORE_CASE

    /** Words that only come with a login or payment code. */
    private val STRONG = Regex(
        "\\b(otp|one[- ]?time|2fa|passcode|(verification|security|login|log[- ]?in|sign[- ]?in|confirmation|authentication|authorization|access) (code|pin)|verify|verifying)\\b|ओटीपी",
        I,
    )
    private const val WORD = "(?:otp|code|passcode|password|pin|ओटीपी)"
    private val WEAK = Regex("\\b$WORD\\b", I)
    private val POSTAL = Regex("\\bpin\\s?code\\b", I)
    private val PROMO = Regex("\\b(off|discount|coupon|promo|cashback|sale|offer|voucher|deal)\\b|% ?off", I)
    private val MONEY_MOVED = Regex("\\b(debited|credited|withdrawn|spent|received|a/c bal|avl\\.? bal|available balance)\\b", I)

    /** "123456", "123-456", "123 456", "G-123456", "7KX2Q9". */
    private val CANDIDATE = Regex("(?<![\\p{L}\\p{N}_*/.,:@#+-])(?:[A-Z]{1,3}-)?(\\d{3}[- ]\\d{3}|[A-Za-z0-9]{4,8})(?![\\p{L}\\p{N}_*/@]|[-.,:]\\d)")

    private val BEFORE_BAD = Regex(
        "(rs\\.?|inr|usd|eur|₹|\\$|€|£|a/c|acct|account|card|ending|ending (in|with)|ends (in|with)|no\\.?|number|ref\\.?|reference|order|txn|id|call|sms|dial|helpline|to)\\s*[:#-]?\\s*$",
        I,
    )
    private val AFTER_BAD = Regex("^\\s*(/-|rs\\b|inr\\b|rupees|points|mins?\\b|minutes|hours|hrs\\b|days|am\\b|pm\\b)", I)
    private val YEAR_BEFORE = Regex("(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[ ,.'-]*(\\d{1,2})?[ ,.'-]*$", I)

    private val NAMED_AFTER = Regex("^[\"'”’>.\\s]*(is|as|-|:|for|to)?\\s*(the|your|ur|an?)?\\s*([\\w'&.-]+\\s+){0,5}?$WORD\\b", I)
    private val IS_AFTER = Regex("^[\"'”’>\\s]*(is|as)\\b", I)
    private val NAMED_BEFORE = Regex("\\b$WORD\\b[^\\d\\n.]{0,40}$", I)
    private val IS_BEFORE = Regex("(\\b(is|use|enter|with)|[:=-])\\s*[\"'“‘<]*$", I)

    fun find(message: String): String? {
        val text = message.replace('\u00a0', ' ').trim()
        val strong = STRONG.containsMatchIn(text)
        if (!strong && !WEAK.containsMatchIn(text.replace(POSTAL, " "))) return null
        if (!strong && PROMO.containsMatchIn(text)) return null

        val found = CANDIDATE.findAll(text).mapNotNull { m ->
            val raw = m.groupValues[1]
            if (raw.none { it.isDigit() }) return@mapNotNull null
            // A code with letters is in capitals and needs the stronger wording.
            if (raw.any { it.isLetter() } && (!strong || raw != raw.uppercase() || raw.count { it.isDigit() } < 2)) return@mapNotNull null
            val before = text.substring(0, m.range.first)
            val after = text.substring(m.range.last + 1)
            if (AFTER_BAD.containsMatchIn(after)) return@mapNotNull null
            if (raw.length == 4 && (raw.startsWith("19") || raw.startsWith("20")) && YEAR_BEFORE.containsMatchIn(before)) return@mapNotNull null
            var score = 0
            if (NAMED_BEFORE.containsMatchIn(before)) score += 3
            if (IS_AFTER.containsMatchIn(after) && NAMED_AFTER.containsMatchIn(after)) score += 4
            else if (NAMED_AFTER.containsMatchIn(after)) score += 2
            if (IS_BEFORE.containsMatchIn(before)) score += 2
            if (BEFORE_BAD.containsMatchIn(before)) score -= 4
            raw.filter { it.isLetterOrDigit() } to score
        }.toList()

        val best = found.maxByOrNull { it.second } ?: return null
        val moneyMoved = MONEY_MOVED.containsMatchIn(text)
        return when {
            best.second >= 3 -> best.first
            moneyMoved -> null
            best.second >= 2 -> best.first
            // No clear wording around it: only when it is the one number there.
            strong && best.second == 0 && found.size == 1 -> best.first
            else -> null
        }
    }
}
