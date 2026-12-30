package com.vidyamandir.schoolmanager

import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class FeeHistoryUnitTest {

    private fun cal(year: Int, month: Int, day: Int): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day)
        }

    @Test
    fun feeRaise_preservesOldRateForUnpaidPastMonths() {
        val student = Student(
            id = 1L,
            fullName = "Test",
            admissionMonth = 1,
            admissionYear = 2026,
            monthlyFee = 500.0
        )
        val updatedHistory = FeeCalculator.appendFeeChange(student, 600.0, 2026, 3)
        val raisedStudent = student.copy(monthlyFee = 600.0, feeHistory = updatedHistory)

        val statuses = FeeCalculator.calculateDueMonthsWithLedger(
            raisedStudent,
            emptyList(),
            FeeCalculator.defaultPenaltyRules(),
            cal(2026, 4, 2)
        )
        val jan = statuses.first { it.periodKey == "2026-01" }
        val feb = statuses.first { it.periodKey == "2026-02" }
        val mar = statuses.first { it.periodKey == "2026-03" }
        val apr = statuses.first { it.periodKey == "2026-04" }

        assertEquals(500.0, jan.baseFee, 0.01)
        assertEquals(500.0, feb.baseFee, 0.01)
        assertEquals(600.0, mar.baseFee, 0.01)
        assertEquals(600.0, apr.baseFee, 0.01)
    }
}
