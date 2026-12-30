package com.vidyamandir.schoolmanager.domain

import com.vidyamandir.schoolmanager.data.FeePayment
import com.vidyamandir.schoolmanager.data.LateFeeRule
import com.vidyamandir.schoolmanager.data.Student
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class MonthDueStatus(
    val academicYear: Int,
    val monthIndex: Int,
    val monthName: String,
    val baseFee: Double,
    val lateFee: Double,
    val isDue: Boolean,
    val isPaid: Boolean,
    val fullMonthlyFee: Double = baseFee,
    val paidAmount: Double = 0.0
) {
    val periodKey: String
        get() = "%04d-%02d".format(academicYear, monthIndex)
}

data class FineLedger(
    val creditByPeriod: Map<String, Double> = emptyMap(),
    val legacySettledPeriods: Set<String> = emptySet()
)

object FeeCalculator {

    fun defaultPenaltyRules(): List<LateFeeRule> = listOf(
        LateFeeRule(dayFrom = 1, dayTo = 4, fineAmount = 0.0),
        LateFeeRule(dayFrom = 5, dayTo = 9, fineAmount = 20.0),
        LateFeeRule(dayFrom = 10, dayTo = 19, fineAmount = 40.0),
        LateFeeRule(dayFrom = 20, dayTo = 29, fineAmount = 60.0),
        LateFeeRule(dayFrom = 30, dayTo = 9999, fineAmount = 100.0)
    )

    fun effectiveRules(rules: List<LateFeeRule>): List<LateFeeRule> {
        val oldDefaults = listOf(
            Triple(1, 10, 0.0),
            Triple(11, 20, 50.0),
            Triple(21, 30, 100.0)
        )
        val isOldDefault = rules.size == 3 &&
            rules.sortedBy { it.dayFrom }.map {
                Triple(it.dayFrom, it.dayTo, it.fineAmount)
            } == oldDefaults

        return if (rules.isEmpty() || isOldDefault) {
            defaultPenaltyRules()
        } else {
            rules
        }
    }

    private val MONTH_NAMES = arrayOf(
        "January", "February", "March", "April",
        "May", "June", "July", "August",
        "September", "October", "November", "December"
    )

    private fun normalizeKey(rawKey: String, academicYear: Int): String? {
        val trimmed = rawKey.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.matches(Regex("\\d{4}-\\d{2}"))) {
            val parts = trimmed.split("-")
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            return if (m in 1..12) "%04d-%02d".format(y, m) else null
        }
        val m = trimmed.toIntOrNull() ?: return null
        return if (m in 1..12) "%04d-%02d".format(academicYear, m) else null
    }

    fun parseFeeHistory(raw: String?): List<Pair<String, Double>> {
        if (raw.isNullOrBlank()) return emptyList()
        val map = sortedMapOf<String, Double>()
        raw.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { token ->
                val parts = token.split(":")
                val key = parts.getOrNull(0)?.trim().orEmpty()
                val amt = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
                if (key.matches(Regex("\\d{4}-\\d{2}")) && amt != null && amt.isFinite() && amt >= 0.0) {
                    map[key] = amt
                }
            }
        return map.entries.map { it.key to it.value }
    }

    fun initialFeeHistory(admissionYear: Int, admissionMonth: Int, monthlyFee: Double): String {
        val key = "%04d-%02d".format(admissionYear.coerceAtLeast(2020), admissionMonth.coerceIn(1, 12))
        return "$key:${String.format(Locale.US, "%.2f", monthlyFee.coerceAtLeast(0.0))}"
    }

    fun appendFeeChange(
        student: Student,
        newFee: Double,
        effectiveYear: Int,
        effectiveMonth: Int
    ): String {
        val map = sortedMapOf<String, Double>()
        val existing = parseFeeHistory(student.feeHistory)
        if (existing.isEmpty()) {
            val baseKey = "%04d-%02d".format(
                student.admissionYear.coerceAtLeast(2020),
                student.admissionMonth.coerceIn(1, 12)
            )
            map[baseKey] = student.monthlyFee.coerceAtLeast(0.0)
        } else {
            existing.forEach { (k, v) -> map[k] = v }
        }
        val effKey = "%04d-%02d".format(effectiveYear.coerceAtLeast(2020), effectiveMonth.coerceIn(1, 12))
        map[effKey] = newFee.coerceAtLeast(0.0)
        return map.entries.joinToString(",") { (k, v) ->
            "$k:${String.format(Locale.US, "%.2f", v)}"
        }
    }

    fun effectiveFeeForMonth(student: Student, year: Int, month: Int): Double {
        val history = parseFeeHistory(student.feeHistory)
        if (history.isEmpty()) return student.monthlyFee
        val targetKey = "%04d-%02d".format(year, month)
        val matched = history.lastOrNull { (k, _) -> k <= targetKey }
        return matched?.second ?: history.first().second
    }

    fun parsePaidPeriodKeys(payments: List<FeePayment>): Set<String> {
        val result = mutableSetOf<String>()
        payments.filter { !it.isCancelled }.forEach { payment ->
            payment.paidMonths.split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .forEach { rawToken ->
                    val token = if (rawToken.contains(":")) rawToken.substringBefore(":").trim() else rawToken
                    normalizeKey(token, payment.academicYear)?.let { result.add(it) }
                }
        }
        return result
    }

    fun parseSettledPeriodKeys(payments: List<FeePayment>): Set<String> {
        val settled = mutableSetOf<String>()
        payments.filter { !it.isCancelled }.forEach { payment ->
            if (payment.settledMonths.isNotBlank()) {
                payment.settledMonths.split(",")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .forEach { token ->
                        normalizeKey(token, payment.academicYear)?.let { settled.add(it) }
                    }
            }
        }
        return settled
    }

    fun parseFineLedger(payments: List<FeePayment>): FineLedger {
        val credits = mutableMapOf<String, Double>()
        val legacySettled = mutableSetOf<String>()

        payments.filter { !it.isCancelled }.forEach { payment ->
            if (payment.fineDetails.isNotBlank()) {
                payment.fineDetails.split(",")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .forEach { entry ->
                        val parts = entry.split(":")
                        val key = normalizeKey(parts.getOrNull(0).orEmpty(), payment.academicYear) ?: return@forEach
                        val paid = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: 0.0
                        val waived = parts.getOrNull(2)?.trim()?.toDoubleOrNull() ?: 0.0
                        val credit = maxOf(0.0, paid) + maxOf(0.0, waived)
                        if (credit > 0.0) {
                            credits[key] = (credits[key] ?: 0.0) + credit
                        }
                    }
            } else if (payment.lateFeeAmount > 0.0 || payment.waivedFineAmount > 0.0) {
                legacySettled.addAll(parsePaidPeriodKeys(listOf(payment)))
            }
        }
        return FineLedger(credits, legacySettled)
    }

    fun parseFineSettledPeriodKeys(payments: List<FeePayment>): Set<String> =
        parseFineLedger(payments).legacySettledPeriods

    fun parsePaidMonthAmounts(payments: List<FeePayment>, studentMonthlyFee: Double): Map<String, Double> {
        val allocations = mutableMapOf<String, Double>()
        payments.filter { !it.isCancelled }.forEach { payment ->
            val tokens = payment.paidMonths.split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (tokens.isEmpty()) return@forEach

            tokens.forEach { token ->
                val key: String
                val amt: Double

                if (token.contains(":")) {
                    val parts = token.split(":")
                    val rawKey = parts[0].trim()
                    amt = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: 0.0
                    key = normalizeKey(rawKey, payment.academicYear) ?: return@forEach
                } else {
                    key = normalizeKey(token, payment.academicYear) ?: return@forEach
                    amt = if (tokens.isNotEmpty()) payment.baseAmount / tokens.size else studentMonthlyFee
                }

                allocations[key] = (allocations[key] ?: 0.0) + amt
            }
        }
        return allocations
    }

    fun lockPaidMonthsBeforeFeeRaise(student: Student, payments: List<FeePayment>): FeePayment? {
        val active = payments.filter { !it.isCancelled }
        if (active.isEmpty() || student.monthlyFee <= 0.0) return null

        val paidAmounts = parsePaidMonthAmounts(active, student.monthlyFee)
        val alreadySettled = parseSettledPeriodKeys(active)
        val newlySettled = paidAmounts.entries
            .filter { (key, paid) ->
                if (key in alreadySettled) return@filter false
                val parts = key.split("-")
                val y = parts.getOrNull(0)?.toIntOrNull() ?: student.admissionYear
                val m = parts.getOrNull(1)?.toIntOrNull() ?: student.admissionMonth
                val monthFee = effectiveFeeForMonth(student, y, m)
                paid >= (monthFee - 0.01)
            }
            .map { it.key }
            .sorted()

        if (newlySettled.isEmpty()) return null

        val latest = active.maxByOrNull { it.paymentDate } ?: return null
        val merged = (parseSettledPeriodKeys(listOf(latest)) + newlySettled).sorted().joinToString(",")
        return latest.copy(settledMonths = merged, updatedAt = System.currentTimeMillis())
    }

    fun calculateDueMonthsWithLedger(
        student: Student,
        payments: List<FeePayment>,
        rules: List<LateFeeRule>,
        currentCalendar: Calendar = Calendar.getInstance(),
        startYear: Int = student.admissionYear
    ): List<MonthDueStatus> {
        val active = payments.filter { !it.isCancelled }
        val paidAmounts = parsePaidMonthAmounts(active, student.monthlyFee)
        val settledKeys = parseSettledPeriodKeys(active)
        val fineLedger = parseFineLedger(active)
        return calculateDueMonthsWithAmounts(
            student = student,
            paidAmounts = paidAmounts,
            rules = rules,
            currentCalendar = currentCalendar,
            startYear = startYear,
            fineSettledPeriodKeys = fineLedger.legacySettledPeriods,
            settledPeriodKeys = settledKeys,
            fineCreditByPeriod = fineLedger.creditByPeriod
        )
    }

    fun calculateDueMonths(
        student: Student,
        paidPeriodKeys: Set<String>,
        rules: List<LateFeeRule>,
        currentCalendar: Calendar = Calendar.getInstance(),
        startYear: Int = student.admissionYear
    ): List<MonthDueStatus> {
        val map = paidPeriodKeys.associateWith { student.monthlyFee }
        return calculateDueMonthsWithAmounts(
            student, map, rules, currentCalendar, startYear,
            settledPeriodKeys = paidPeriodKeys
        )
    }

    fun calculateDueMonthsWithAmounts(
        student: Student,
        paidAmounts: Map<String, Double>,
        rules: List<LateFeeRule>,
        currentCalendar: Calendar = Calendar.getInstance(),
        startYear: Int = student.admissionYear,
        fineSettledPeriodKeys: Set<String> = emptySet(),
        settledPeriodKeys: Set<String> = emptySet(),
        fineCreditByPeriod: Map<String, Double> = emptyMap()
    ): List<MonthDueStatus> {

        val currentYear = currentCalendar.get(Calendar.YEAR)
        val currentMonth = currentCalendar.get(Calendar.MONTH) + 1

        val today = dateOnly(
            currentYear,
            currentMonth - 1,
            currentCalendar.get(Calendar.DAY_OF_MONTH)
        )

        val effectiveStartYear = startYear.coerceAtLeast(2020)
        val endYear = maxOf(currentYear, effectiveStartYear)
        val statuses = mutableListOf<MonthDueStatus>()

        for (year in effectiveStartYear..endYear) {
            val firstMonth = if (year == effectiveStartYear) {
                student.admissionMonth.coerceIn(1, 12)
            } else 1

            for (month in firstMonth..12) {
                val key = "%04d-%02d".format(year, month)
                val monthFee = effectiveFeeForMonth(student, year, month)
                val totalPaid = paidAmounts[key] ?: 0.0
                val isPaid = (key in settledPeriodKeys) || (totalPaid >= (monthFee - 0.01))
                val remainingBase = if (isPaid) 0.0 else maxOf(0.0, monthFee - totalPaid)
                val isDue = (year < currentYear || (year == currentYear && month <= currentMonth)) && !isPaid

                var lateFee = 0.0

                if (!isPaid && key !in fineSettledPeriodKeys) {
                    val nextMonth = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        clear()
                        set(Calendar.YEAR, year)
                        set(Calendar.MONTH, month - 1)
                        set(Calendar.DAY_OF_MONTH, 1)
                        add(Calendar.MONTH, 1)
                    }

                    val dueDate = dateOnly(
                        nextMonth.get(Calendar.YEAR),
                        nextMonth.get(Calendar.MONTH),
                        1
                    )

                    val overdueDays = if (today.timeInMillis >= dueDate.timeInMillis) {
                        TimeUnit.MILLISECONDS.toDays(
                            today.timeInMillis - dueDate.timeInMillis
                        ).toInt() + 1
                    } else 0

                    val rawFine = if (overdueDays <= 0) {
                        0.0
                    } else {
                        rules
                            .filter { overdueDays >= it.dayFrom && overdueDays <= it.dayTo }
                            .maxByOrNull { it.dayFrom }
                            ?.fineAmount
                            ?: rules
                                .filter { overdueDays >= it.dayFrom }
                                .maxByOrNull { it.dayFrom }
                                ?.fineAmount
                            ?: 0.0
                    }

                    val alreadyCreditedFine = fineCreditByPeriod[key] ?: 0.0
                    lateFee = maxOf(0.0, rawFine - alreadyCreditedFine)
                }

                statuses.add(
                    MonthDueStatus(
                        academicYear = year,
                        monthIndex = month,
                        monthName = MONTH_NAMES[month - 1],
                        baseFee = remainingBase,
                        lateFee = lateFee,
                        isDue = isDue,
                        isPaid = isPaid,
                        fullMonthlyFee = monthFee,
                        paidAmount = totalPaid
                    )
                )
            }
        }

        return statuses
    }

    private fun dateOnly(year: Int, month: Int, day: Int): Calendar {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
        }
    }
}
