package com.vidyamandir.schoolmanager.domain

import java.util.Locale
import kotlin.math.floor

data class GradeResult(
    val percentage: Double,
    val roundedPercentage: Int,
    val grade: String,
    val remark: String
)

object GradeCalculator {

    val STANDARD_SCHOOL_SUBJECTS = listOf(
        "Bengali",
        "English",
        "Mathematics",
        "General Knowledge",
        "Hindi",
        "History",
        "Geography",
        "Science",
        "Computer",
        "Drawing",
        "Drill/Work Education"
    )

    fun calculate(obtained: Int, fullMarks: Int): GradeResult {
        val pct = if (fullMarks > 0) (obtained.toDouble() / fullMarks.toDouble()) * 100.0 else 0.0
        return fromPercentage(pct)
    }

    fun fromPercentage(percentage: Double): GradeResult {
        val safePct = percentage.coerceIn(0.0, 100.0)
        // Standard half-up rounding (.50+ rounds up, .49 and below rounds down)
        val rounded = floor(safePct + 0.5 + 1e-9).toInt()
        val (grade, remark) = when {
            rounded >= 90 -> "AA" to "Extraordinary/Outstanding"
            rounded >= 80 -> "A+" to "Excellent"
            rounded >= 60 -> "A" to "Very Good"
            rounded >= 45 -> "B+" to "Good"
            rounded >= 35 -> "B" to "Satisfactory"
            rounded >= 25 -> "C" to "Marginal"
            else -> "D" to "Very Weak"
        }
        return GradeResult(safePct, rounded, grade, remark)
    }

    // Formats 81.50 -> "81.5%", 80.00 -> "80%", 81.25 -> "81.25%"
    fun formatPercentage(percentage: Double): String {
        val formatted = String.format(Locale.US, "%.2f", percentage.coerceIn(0.0, 100.0))
        return formatted.trimEnd('0').trimEnd('.') + "%"
    }

    // Tied scores share the same rank; next distinct lower score gets the next rank (e.g. 1st, 1st, 2nd)
    fun calculateDenseRank(myTotal: Int, allTotals: Collection<Int>): Int {
        if (allTotals.isEmpty()) return 0
        return allTotals.distinct().count { it > myTotal } + 1
    }

    fun formatRank(rank: Int): String {
        if (rank <= 0) return ""
        val mod100 = rank % 100
        if (mod100 in 11..13) return "${rank}th"
        return when (rank % 10) {
            1 -> "${rank}st"
            2 -> "${rank}nd"
            3 -> "${rank}rd"
            else -> "${rank}th"
        }
    }
}
