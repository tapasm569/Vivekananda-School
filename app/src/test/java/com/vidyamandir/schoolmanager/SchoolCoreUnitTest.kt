package com.vidyamandir.schoolmanager

import com.vidyamandir.schoolmanager.data.FeePayment
import com.vidyamandir.schoolmanager.data.LateFeeRule
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.domain.GradeCalculator
import com.vidyamandir.schoolmanager.util.PasswordHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class SchoolCoreUnitTest {

    private fun cal(year: Int, month: Int, day: Int): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day)
        }

    @Test
    fun gradeCalculator_halfUpRounding_andDenseRank() {
        assertEquals("A+", GradeCalculator.fromPercentage(79.5).grade)
        assertEquals("A", GradeCalculator.fromPercentage(79.49).grade)
        assertEquals("81.5%", GradeCalculator.formatPercentage(81.50))
        assertEquals("80%", GradeCalculator.formatPercentage(80.00))

        val totals = listOf(450, 450, 430, 410, 410, 390)
        assertEquals(1, GradeCalculator.calculateDenseRank(450, totals))
        assertEquals(2, GradeCalculator.calculateDenseRank(430, totals))
        assertEquals(3, GradeCalculator.calculateDenseRank(410, totals))
        assertEquals(4, GradeCalculator.calculateDenseRank(390, totals))
        assertEquals("1st", GradeCalculator.formatRank(1))
        assertEquals("2nd", GradeCalculator.formatRank(2))
        assertEquals("3rd", GradeCalculator.formatRank(3))
        assertEquals("11th", GradeCalculator.formatRank(11))
    }

    @Test
    fun passwordHelper_pbkdf2_andBlocksPassTheHash() {
        val hashed = PasswordHelper.hash("SchoolAdmin#2026")
        assertTrue(hashed.startsWith("pbkdf2:"))
        assertTrue(PasswordHelper.matches("SchoolAdmin#2026", hashed))
        assertFalse(PasswordHelper.matches("WrongPassword", hashed))
        assertFalse(PasswordHelper.matches(hashed, hashed))
    }

    @Test
    fun feeCalculator_partialFine_keepsRemainingFineDue() {
        val student = Student(id = 1L, fullName = "A", admissionMonth = 1, admissionYear = 2026, monthlyFee = 500.0)
        val rules = FeeCalculator.defaultPenaltyRules()
        val today = cal(2026, 3, 15)

        val partialFinePayment = FeePayment(
            id = 10L,
            studentId = 1L,
            academicYear = 2026,
            paidMonths = "2026-01:0.00",
            baseAmount = 0.0,
            lateFeeAmount = 10.0,
            totalAmount = 10.0,
            fineDetails = "2026-01:10.00:0.00"
        )

        val statuses = FeeCalculator.calculateDueMonthsWithLedger(student, listOf(partialFinePayment), rules, today)
        val jan = statuses.first { it.periodKey == "2026-01" }
        assertFalse(jan.isPaid)
        assertEquals(500.0, jan.baseFee, 0.01)
        assertEquals(90.0, jan.lateFee, 0.01)
    }

    @Test
    fun feeCalculator_feeRaise_doesNotCreateFalseDueOnSettledMonths() {
        val oldStudent = Student(id = 1L, fullName = "A", admissionMonth = 1, admissionYear = 2026, monthlyFee = 500.0)
        val janPayment = FeePayment(
            id = 11L,
            studentId = 1L,
            academicYear = 2026,
            paidMonths = "2026-01:500.00",
            baseAmount = 500.0,
            totalAmount = 500.0,
            paymentDate = 1000L
        )
        val locked = FeeCalculator.lockPaidMonthsBeforeFeeRaise(oldStudent, listOf(janPayment))
        assertNotNull(locked)
        assertEquals("2026-01", locked!!.settledMonths)

        val raisedStudent = oldStudent.copy(monthlyFee = 600.0)
        val statuses = FeeCalculator.calculateDueMonthsWithLedger(
            raisedStudent, listOf(locked), FeeCalculator.defaultPenaltyRules(), cal(2026, 2, 10)
        )
        val jan = statuses.first { it.periodKey == "2026-01" }
        val feb = statuses.first { it.periodKey == "2026-02" }
        assertTrue(jan.isPaid)
        assertEquals(0.0, jan.baseFee, 0.01)
        assertFalse(feb.isPaid)
        assertEquals(600.0, feb.baseFee, 0.01)
    }

    @Test
    fun feeCalculator_cancelledReceipt_reversesPaidBalance() {
        val student = Student(id = 1L, fullName = "A", admissionMonth = 1, admissionYear = 2026, monthlyFee = 500.0)
        val voided = FeePayment(
            id = 12L,
            studentId = 1L,
            academicYear = 2026,
            paidMonths = "2026-01:500.00",
            settledMonths = "2026-01",
            baseAmount = 500.0,
            totalAmount = 500.0,
            isCancelled = true,
            cancelReason = "Wrong student"
        )
        val statuses = FeeCalculator.calculateDueMonthsWithLedger(
            student, listOf(voided), FeeCalculator.defaultPenaltyRules(), cal(2026, 1, 20)
        )
        val jan = statuses.first { it.periodKey == "2026-01" }
        assertFalse(jan.isPaid)
        assertEquals(500.0, jan.baseFee, 0.01)
    }

    @Test
    fun feeCalculator_gapInPenaltySlabs_fallsBackToHighestPriorSlab() {
        val student = Student(id = 1L, fullName = "A", admissionMonth = 1, admissionYear = 2026, monthlyFee = 500.0)
        val gappedRules = listOf(
            LateFeeRule(dayFrom = 1, dayTo = 5, fineAmount = 0.0),
            LateFeeRule(dayFrom = 6, dayTo = 15, fineAmount = 50.0)
        )
        val statuses = FeeCalculator.calculateDueMonthsWithLedger(
            student, emptyList(), gappedRules, cal(2026, 2, 25)
        )
        val jan = statuses.first { it.periodKey == "2026-01" }
        assertEquals(50.0, jan.lateFee, 0.01)
    }

    @Test
    fun roleGuard_permissionParsing() {
        val parsed = RoleGuard.parsePermissions("publish_result, STUDENTS , , whatsapp")
        assertEquals(setOf("PUBLISH_RESULT", "STUDENTS", "WHATSAPP"), parsed)
    }
}
