package com.example.tools

import android.content.Context
import com.example.memory.ExpenseEntity
import com.example.memory.RafelMemoryDatabase
import java.util.Calendar
import java.util.Locale

data class ParsedExpense(
    val amount: Double,
    val category: String,
    val note: String = ""
)

/**
 * Voice Expense / Hisab Tracker backed by Room (`expenses` table).
 * Parses single and multi-item English, Hinglish, and Hindi Devanagari expense statements.
 */
class ExpenseTracker(private val context: Context) {

    private val dao by lazy { RafelMemoryDatabase.getInstance(context).memoryDao() }

    suspend fun logExpense(amount: Double, category: String, note: String = ""): String {
        if (amount <= 0.0) {
            return "Expense amount must be greater than 0."
        }
        val cleanCategory = normalizeCategory(category)
        dao.insertExpense(
            ExpenseEntity(
                amount = amount,
                category = cleanCategory,
                note = note.trim()
            )
        )
        return "Hisab saved: Rs ${formatAmount(amount)} for $cleanCategory" +
            if (note.isNotBlank()) " (${note.trim()})" else ""
    }

    suspend fun logCompoundExpenses(rawText: String): String {
        val parsed = parseExpenseItems(rawText)
        if (parsed.isEmpty()) {
            return "Could not extract a valid expense amount and category from '$rawText'."
        }
        val savedLabels = mutableListOf<String>()
        for (item in parsed) {
            dao.insertExpense(
                ExpenseEntity(
                    amount = item.amount,
                    category = normalizeCategory(item.category),
                    note = item.note.ifBlank { rawText.take(80) }
                )
            )
            savedLabels.add("Rs ${formatAmount(item.amount)} (${normalizeCategory(item.category)})")
        }
        val total = parsed.sumOf { it.amount }
        return "Hisab updated: ${savedLabels.joinToString(" + ")} | Total added: Rs ${formatAmount(total)}."
    }

    suspend fun getExpenseSummary(period: String = "month"): String {
        val normalizedPeriod = normalizePeriod(period)
        val fromMillis = periodStartMillis(normalizedPeriod)
        val entries = if (fromMillis <= 0L) {
            dao.getAllExpenses()
        } else {
            dao.getExpensesSince(fromMillis)
        }

        if (entries.isEmpty()) {
            return when (normalizedPeriod) {
                "today" -> "Aaj koi kharch record nahi hua hai."
                "week" -> "Is hafte koi kharch record nahi hua hai."
                "month" -> "Is mahine koi kharch record nahi hua hai."
                else -> "Abhi tak koi expense record nahi hua hai."
            }
        }

        val total = entries.sumOf { it.amount }
        val byCategory = entries.groupBy { it.category }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
            .entries
            .sortedByDescending { it.value }
            .take(5)
            .joinToString(", ") { (cat, sum) -> "$cat: Rs ${formatAmount(sum)}" }

        val periodLabel = when (normalizedPeriod) {
            "today" -> "Aaj ka"
            "week" -> "Is hafte ka"
            "month" -> "Is mahine ka"
            else -> "Total"
        }
        return "$periodLabel kharch: Rs ${formatAmount(total)} (${entries.size} entries). Breakdown: $byCategory."
    }

    companion object {
        private val COMPOUND_SPLIT_REGEX = Regex("\\s+(?:aur|and|और|,|&)\\s+|,\\s*", RegexOption.IGNORE_CASE)
        private val AMOUNT_REGEX = Regex("""(\d+(?:\.\d{1,2})?)""")
        private val FILLER_TOKENS = setOf(
            "aaj", "today", "kal", "yesterday", "rs", "inr", "rupaye", "rupees", "rupee",
            "rupay", "rupaiye", "रुपये", "रुपए", "आज", "मे", "में", "me", "mein", "pe", "par",
            "ka", "ke", "ki", "ko", "for", "on", "in", "kharch", "kharche", "expense", "spent",
            "hua", "hue", "hui", "hisab", "add", "log", "likh", "likho", "save", "karo", "do",
            "खर्च", "हुए", "हुआ", "हिसाब", "लिखो", "जोड़ो"
        )

        fun normalizePeriod(raw: String): String {
            val lower = raw.trim().lowercase(Locale.ROOT)
            return when {
                lower.contains("today") || lower.contains("aaj") || lower.contains("आज") -> "today"
                lower.contains("week") || lower.contains("haft") || lower.contains("सप्ताह") || lower.contains("हफ्त") -> "week"
                lower.contains("month") || lower.contains("mahin") || lower.contains("महीन") || lower.contains("माह") -> "month"
                lower.contains("all") || lower.contains("sab") || lower.contains("poora") || lower.contains("कुल") -> "all"
                else -> "month"
            }
        }

        fun periodStartMillis(period: String, nowMillis: Long = System.currentTimeMillis()): Long {
            val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return when (period) {
                "today" -> cal.timeInMillis
                "week" -> {
                    cal.add(Calendar.DAY_OF_YEAR, -6)
                    cal.timeInMillis
                }
                "month" -> {
                    cal.set(Calendar.DAY_OF_MONTH, 1)
                    cal.timeInMillis
                }
                else -> 0L
            }
        }

        fun normalizeCategory(raw: String): String {
            val cleaned = raw.trim()
                .replace(Regex("[^\\p{L}\\p{N}\\s_-]"), "")
                .trim()
            if (cleaned.isBlank()) return "General"
            return cleaned.split(Regex("\\s+")).joinToString(" ") { word ->
                word.lowercase(Locale.ROOT).replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            }
        }

        fun formatAmount(amount: Double): String {
            return if (amount % 1.0 == 0.0) {
                amount.toLong().toString()
            } else {
                String.format(Locale.US, "%.2f", amount)
            }
        }

        /**
         * Parses phrases like:
         * - "Aaj 250 rupaye petrol aur 80 chai me kharch hue" -> (250, Petrol), (80, Chai)
         * - "500 rupees groceries and 120 auto" -> (500, Groceries), (120, Auto)
         */
        fun parseExpenseItems(rawText: String): List<ParsedExpense> {
            val segments = rawText.split(COMPOUND_SPLIT_REGEX)
                .map { it.trim() }
                .filter { it.isNotBlank() }

            val results = mutableListOf<ParsedExpense>()
            for (segment in segments) {
                val amountMatch = AMOUNT_REGEX.find(segment) ?: continue
                val amount = amountMatch.groupValues[1].toDoubleOrNull() ?: continue
                if (amount <= 0.0) continue

                val withoutAmount = (segment.substring(0, amountMatch.range.first) + " " +
                    segment.substring(amountMatch.range.last + 1)).trim()

                val categoryTokens = withoutAmount.split(Regex("\\s+"))
                    .map { it.trim(',', '.', ':', ';', '!', '?') }
                    .filter { token ->
                        token.isNotBlank() && token.lowercase(Locale.ROOT) !in FILLER_TOKENS
                    }

                val category = if (categoryTokens.isNotEmpty()) {
                    normalizeCategory(categoryTokens.take(3).joinToString(" "))
                } else {
                    "General"
                }
                results.add(ParsedExpense(amount = amount, category = category, note = segment))
            }
            return results
        }
    }
}
