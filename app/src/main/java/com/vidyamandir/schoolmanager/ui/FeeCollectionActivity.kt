package com.vidyamandir.schoolmanager.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.FeePayment
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.databinding.ActivityFeeCounterBinding
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.domain.MonthDueStatus
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.IdGenerator
import com.vidyamandir.schoolmanager.util.PaymentReceiptPdf
import com.vidyamandir.schoolmanager.util.RoleGuard
import com.vidyamandir.schoolmanager.util.ThermalReceiptPrinter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class FeeCollectionActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFeeCounterBinding
    private lateinit var adapter: MonthAdapter
    private lateinit var db: AppDatabase

    private var studentsList: List<Student> = emptyList()
    private var visibleStudents: List<Student> = emptyList()
    private var selectedStudent: Student? = null
    private var currentlySelectedMonths: List<MonthDueStatus> = emptyList()

    private var calculatedBaseSum: Double = 0.0
    private var calculatedLateFine: Double = 0.0
    private var userFineCharged: Double = 0.0
    private var userCashReceived: Double = 0.0

    private var isUpdatingInputs = false
    private var isSelectingFromDropdown = false
    private var selectedClassFilter = "All Classes"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_COLLECT_FEE)) return

        binding = ActivityFeeCounterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)

        binding.toolbar.setNavigationIcon(
            androidx.appcompat.R.drawable.abc_ic_ab_back_material
        )
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = MonthAdapter { selectedMonths ->
            currentlySelectedMonths = selectedMonths.sortedWith(
                compareBy({ it.academicYear }, { it.monthIndex })
            )
            onSelectedMonthsChanged(currentlySelectedMonths)
        }

        binding.rvMonths.layoutManager = LinearLayoutManager(this)
        binding.rvMonths.adapter = adapter

        binding.btnSubmitPayment.isEnabled = false
        binding.btnViewPaymentHistory.isEnabled = false

        binding.actvClassSelect.setOnItemClickListener { parent, _, position, _ ->
            selectedClassFilter = parent.getItemAtPosition(position).toString()
            resetStudentSelection()
            updateStudentOptions("")
        }

        binding.actvStudentSelect.threshold = 1

        binding.actvStudentSelect.setOnItemClickListener { parent, _, position, _ ->
            try {
                val selectedLabel = parent.getItemAtPosition(position)?.toString().orEmpty()
                val student = studentsList.firstOrNull { studentLabel(it) == selectedLabel }
                if (student != null) {
                    isSelectingFromDropdown = true
                    selectStudent(student)
                    isSelectingFromDropdown = false
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        binding.actvStudentSelect.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isSelectingFromDropdown) {
                    val query = s?.toString()?.trim().orEmpty()
                    if (query.isEmpty() && selectedStudent != null) {
                        resetStudentSelection()
                    }
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnWaiveFine.setOnClickListener {
            isUpdatingInputs = true
            binding.etCustomFine.setText("0.00")
            userFineCharged = 0.0
            val totalBillable = calculatedBaseSum
            binding.etCashReceived.setText(String.format(Locale.US, "%.2f", totalBillable))
            userCashReceived = totalBillable
            isUpdatingInputs = false
            recomputePayableAndAllocation()
        }

        binding.btnFullPay.setOnClickListener {
            val totalBillable = calculatedBaseSum + userFineCharged
            isUpdatingInputs = true
            binding.etCashReceived.setText(String.format(Locale.US, "%.2f", totalBillable))
            userCashReceived = totalBillable
            isUpdatingInputs = false
            recomputePayableAndAllocation()
        }

        binding.etCustomFine.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isUpdatingInputs) {
                    val rawFine = (s?.toString()?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
                    if (rawFine > calculatedLateFine + 0.01) {
                        binding.etCustomFine.error = "Max ₹${String.format(Locale.US, "%.2f", calculatedLateFine)}"
                        userFineCharged = calculatedLateFine
                    } else {
                        binding.etCustomFine.error = null
                        userFineCharged = rawFine
                    }
                    val totalBillable = calculatedBaseSum + userFineCharged
                    isUpdatingInputs = true
                    binding.etCashReceived.setText(String.format(Locale.US, "%.2f", totalBillable))
                    userCashReceived = totalBillable
                    isUpdatingInputs = false
                    recomputePayableAndAllocation()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etCashReceived.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isUpdatingInputs) {
                    userCashReceived = (s?.toString()?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
                    recomputePayableAndAllocation()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnSubmitPayment.setOnClickListener {
            submitPayment()
        }

        binding.btnViewPaymentHistory.setOnClickListener {
            openPaymentHistory()
        }

        loadInitialData()
    }

    override fun onResume() {
        super.onResume()
        selectedStudent?.let { loadStudentFeeMonths(it) }
    }

    private fun loadInitialData() {
        lifecycleScope.launch {
            try {
                studentsList = withContext(Dispatchers.IO) {
                    db.schoolDao().getAllActiveStudents().first()
                }

                val classNames = listOf("All Classes") +
                    studentsList.map { it.displayClass }.distinct().sorted()

                binding.actvClassSelect.setAdapter(
                    ArrayAdapter(this@FeeCollectionActivity, android.R.layout.simple_dropdown_item_1line, classNames)
                )

                val requestedId = intent.getLongExtra("STUDENT_ID", -1L)
                val requestedStudent = studentsList.firstOrNull { it.id == requestedId }

                if (requestedStudent != null) {
                    selectedClassFilter = requestedStudent.displayClass
                    binding.actvClassSelect.setText(selectedClassFilter, false)
                    updateStudentOptions("")
                    selectStudent(requestedStudent)
                } else {
                    binding.actvClassSelect.setText("All Classes", false)
                    updateStudentOptions("")
                }
            } catch (e: Exception) {
                Toast.makeText(this@FeeCollectionActivity, "Unable to load students: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun studentLabel(student: Student): String {
        val curYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val tag = if (student.admissionYear > curYear) " [${student.admissionYear}]" else ""
        return "${student.fullName} (${student.displayClass}) - Roll ${student.rollNo}$tag"
    }

    private fun filterVisibleStudents(query: String) {
        visibleStudents = studentsList.filter { student ->
            val matchesClass = selectedClassFilter == "All Classes" ||
                student.displayClass.equals(selectedClassFilter, ignoreCase = true)

            matchesClass && (
                query.isBlank() ||
                    student.fullName.contains(query, ignoreCase = true) ||
                    student.admissionNo.contains(query, ignoreCase = true) ||
                    studentLabel(student).contains(query, ignoreCase = true)
            )
        }
    }

    private fun updateStudentOptions(query: String) {
        filterVisibleStudents(query)
        val names = visibleStudents.map { studentLabel(it) }
        binding.actvStudentSelect.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, names)
        )
    }

    private fun selectStudent(student: Student) {
        selectedStudent = student
        isSelectingFromDropdown = true
        binding.actvStudentSelect.setText(studentLabel(student), false)
        isSelectingFromDropdown = false

        binding.btnSubmitPayment.isEnabled = false
        binding.btnViewPaymentHistory.isEnabled = true

        displayStudentInfo(student)
        currentlySelectedMonths = emptyList()
        onSelectedMonthsChanged(emptyList())
        loadStudentFeeMonths(student)
    }

    private fun resetStudentSelection() {
        selectedStudent = null
        currentlySelectedMonths = emptyList()

        binding.tvSelectedStudentName.text = "Student: Please select above"
        binding.tvSelectedStudentMeta.text = "Class and monthly fee will appear here"

        binding.btnSubmitPayment.isEnabled = false
        binding.btnViewPaymentHistory.isEnabled = false

        adapter.submitList(emptyList())
        onSelectedMonthsChanged(emptyList())
    }

    private fun displayStudentInfo(student: Student) {
        binding.tvSelectedStudentName.text = "${student.fullName} (Roll: ${student.rollNo})"
        binding.tvSelectedStudentMeta.text = "Class: ${student.displayClass} | Session: ${student.admissionYear} | Monthly Fee: ₹${student.monthlyFee}"
    }

    private fun loadStudentFeeMonths(student: Student) {
        lifecycleScope.launch {
            try {
                val statusList = withContext(Dispatchers.IO) {
                    val payments = db.schoolDao().getAllStudentPayments(student.id).first()
                    val rules = FeeCalculator.effectiveRules(db.schoolDao().getAllLateFeeRules())
                    FeeCalculator.calculateDueMonthsWithLedger(student, payments, rules)
                }

                if (selectedStudent?.id == student.id) {
                    adapter.submitList(statusList)
                }
            } catch (e: Exception) {
                Toast.makeText(this@FeeCollectionActivity, "Unable to load fee months: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun onSelectedMonthsChanged(selectedMonths: List<MonthDueStatus>) {
        calculatedBaseSum = selectedMonths.sumOf { it.baseFee }
        calculatedLateFine = selectedMonths.sumOf { it.lateFee }
        userFineCharged = calculatedLateFine
        val total = calculatedBaseSum + userFineCharged
        userCashReceived = total

        isUpdatingInputs = true
        binding.tvTotalBaseFee.text = "₹${String.format(Locale.US, "%.2f", calculatedBaseSum)}"
        binding.etCustomFine.setText(String.format(Locale.US, "%.2f", userFineCharged))
        binding.etCashReceived.setText(String.format(Locale.US, "%.2f", userCashReceived))
        isUpdatingInputs = false

        recomputePayableAndAllocation()
    }

    private fun recomputePayableAndAllocation() {
        val waivedFine = maxOf(0.0, calculatedLateFine - userFineCharged)
        val totalBillable = calculatedBaseSum + userFineCharged

        binding.tvTotalPayable.text = "₹${String.format(Locale.US, "%.2f", totalBillable)}"
        binding.tvWaivedNote.text = "Fine: ₹${String.format(Locale.US, "%.2f", userFineCharged)}"

        if (currentlySelectedMonths.isEmpty()) {
            binding.tvAllocationPreview.text = "Select due months to begin"
            binding.btnSubmitPayment.isEnabled = false
            binding.btnSubmitPayment.text = "Confirm Payment & Record"
            return
        }

        val actualFinePaid = minOf(userFineCharged, userCashReceived)
        val remainingFineUnpaid = maxOf(0.0, userFineCharged - actualFinePaid)
        val cashForBase = maxOf(0.0, userCashReceived - actualFinePaid)

        var remainingCash = cashForBase
        val lines = mutableListOf<String>()

        if (userFineCharged > 0.0) {
            if (remainingFineUnpaid > 0.01) {
                lines.add("Fine: ₹${String.format(Locale.US, "%.2f", actualFinePaid)} Paid (₹${String.format(Locale.US, "%.2f", remainingFineUnpaid)} Fine Due)")
            } else {
                lines.add("Fine: ₹${String.format(Locale.US, "%.2f", actualFinePaid)}")
            }
        }
        if (waivedFine > 0.0) {
            lines.add("Waived: ₹${String.format(Locale.US, "%.2f", waivedFine)}")
        }

        currentlySelectedMonths.forEach { m ->
            val needed = m.baseFee
            val allocated = minOf(remainingCash, needed)
            val remAfter = needed - allocated

            if (remAfter <= 0.01) {
                lines.add("${m.monthName}: ₹${String.format(Locale.US, "%.0f", allocated)} (Fully Paid)")
            } else if (allocated > 0.0) {
                lines.add("${m.monthName}: ₹${String.format(Locale.US, "%.0f", allocated)} (Partial, ₹${String.format(Locale.US, "%.0f", remAfter)} Due)")
            } else {
                lines.add("${m.monthName}: ₹0 (Unpaid, ₹${String.format(Locale.US, "%.0f", needed)} Due)")
            }
            remainingCash = maxOf(0.0, remainingCash - allocated)
        }

        binding.tvAllocationPreview.text = lines.joinToString("  •  ")

        val canSubmit = userCashReceived > 0.0 && currentlySelectedMonths.isNotEmpty()
        binding.btnSubmitPayment.isEnabled = canSubmit
        binding.btnSubmitPayment.text = if (canSubmit) {
            "Confirm Payment (₹${String.format(Locale.US, "%.2f", userCashReceived)}) & Record"
        } else {
            "Confirm Payment & Record"
        }
    }

    private fun submitPayment() {
        val student = selectedStudent ?: return
        if (currentlySelectedMonths.isEmpty()) {
            Toast.makeText(this, "Select at least one month", Toast.LENGTH_SHORT).show()
            return
        }

        if (userCashReceived <= 0.0) {
            Toast.makeText(this, "Cash received must be greater than zero", Toast.LENGTH_SHORT).show()
            return
        }

        if (userFineCharged > calculatedLateFine + 0.01) {
            Toast.makeText(
                this,
                "Fine charged cannot exceed calculated late fee (₹${String.format(Locale.US, "%.2f", calculatedLateFine)})",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val totalBillable = calculatedBaseSum + userFineCharged
        if (userCashReceived > totalBillable + 0.01) {
            Toast.makeText(this, "Cash received exceeds total billable amount (₹$totalBillable)", Toast.LENGTH_SHORT).show()
            return
        }

        val actualFinePaid = minOf(userFineCharged, userCashReceived)
        val cashForBase = maxOf(0.0, userCashReceived - actualFinePaid)
        val waivedFine = maxOf(0.0, calculatedLateFine - userFineCharged)

        // 1. Exact per-month base fee & settled-month allocation (protects against future fee raises)
        var remainingCash = cashForBase
        val allocatedTokens = mutableListOf<String>()
        val settledTokens = mutableListOf<String>()

        currentlySelectedMonths.forEach { m ->
            val needed = m.baseFee
            val allocated = minOf(remainingCash, needed)
            if (allocated > 0.0) {
                allocatedTokens.add("${m.periodKey}:${String.format(Locale.US, "%.2f", allocated)}")
            }
            if (needed - allocated <= 0.01) {
                settledTokens.add(m.periodKey)
            }
            remainingCash = maxOf(0.0, remainingCash - allocated)
        }

        // 2. Exact per-month fine allocation (handles partial fine payments & multi-month fines accurately)
        var remFinePaid = actualFinePaid
        var remFineWaived = waivedFine
        val fineDetailTokens = mutableListOf<String>()

        currentlySelectedMonths.forEach { m ->
            if (m.lateFee <= 0.0) return@forEach
            val fp = minOf(remFinePaid, m.lateFee)
            remFinePaid = maxOf(0.0, remFinePaid - fp)
            val fw = minOf(remFineWaived, maxOf(0.0, m.lateFee - fp))
            remFineWaived = maxOf(0.0, remFineWaived - fw)
            if (fp > 0.0 || fw > 0.0) {
                fineDetailTokens.add(
                    "${m.periodKey}:${String.format(Locale.US, "%.2f", fp)}:${String.format(Locale.US, "%.2f", fw)}"
                )
            }
        }

        if (allocatedTokens.isEmpty() && actualFinePaid > 0.0) {
            currentlySelectedMonths.forEach { m ->
                allocatedTokens.add("${m.periodKey}:0.00")
            }
        }

        val paidMonthsString = allocatedTokens.joinToString(",")
        val settledMonthsString = settledTokens.joinToString(",")
        val fineDetailsString = fineDetailTokens.joinToString(",")
        val collectorName = if (RoleGuard.isAdmin(this)) "Admin" else RoleGuard.getTeacherName(this)
        val paymentId = IdGenerator.nextId(this)
        val receipt = IdGenerator.nextReceiptNo(this)

        binding.btnSubmitPayment.isEnabled = false

        lifecycleScope.launch {
            var savedPayment: FeePayment? = null
            try {
                val persisted = withContext(Dispatchers.IO) {
                    val dao = db.schoolDao()
                    var uniqueReceipt = receipt
                    while (dao.getPaymentByReceiptNo(uniqueReceipt) != null) {
                        uniqueReceipt = IdGenerator.nextReceiptNo(this@FeeCollectionActivity)
                    }
                    val payment = FeePayment(
                        id = paymentId,
                        studentId = student.id,
                        studentName = student.fullName,
                        receiptNo = uniqueReceipt,
                        academicYear = currentlySelectedMonths.first().academicYear,
                        paidMonths = paidMonthsString,
                        baseAmount = cashForBase,
                        lateFeeAmount = actualFinePaid,
                        totalAmount = userCashReceived,
                        paymentDate = System.currentTimeMillis(),
                        waivedFineAmount = waivedFine,
                        settledMonths = settledMonthsString,
                        fineDetails = fineDetailsString,
                        collectedBy = collectorName,
                        isCancelled = false,
                        cancelReason = "",
                        cancelledAt = 0L,
                        updatedAt = System.currentTimeMillis()
                    )
                    val id = dao.recordPayment(payment)
                    val finalObj = payment.copy(id = id)
                    FirebaseSyncManager.syncPayment(finalObj)
                    finalObj
                }
                savedPayment = persisted
            } catch (e: Exception) {
                Toast.makeText(this@FeeCollectionActivity, "Payment could not be saved: ${e.message}", Toast.LENGTH_LONG).show()
                binding.btnSubmitPayment.isEnabled = currentlySelectedMonths.isNotEmpty() && userCashReceived > 0.0
                return@launch
            }

            currentlySelectedMonths = emptyList()
            if (selectedStudent?.id == student.id) {
                loadStudentFeeMonths(student)
            }

            val committed = savedPayment ?: return@launch
            val pdfResult = withContext(Dispatchers.IO) {
                runCatching { PaymentReceiptPdf.create(this@FeeCollectionActivity, student, committed) }
            }

            val pdfFile = pdfResult.getOrNull()
            if (pdfFile != null) {
                Toast.makeText(this@FeeCollectionActivity, "Payment saved. Receipt: ${committed.receiptNo}", Toast.LENGTH_LONG).show()
                showReceiptActions(pdfFile, committed.receiptNo, student, committed)
            } else {
                Toast.makeText(
                    this@FeeCollectionActivity,
                    "Payment saved (${committed.receiptNo}), but receipt PDF could not be generated. Open Payment History to retry.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openPaymentHistory() {
        val student = selectedStudent ?: return
        startActivity(
            android.content.Intent(this, StudentReceiptHistoryActivity::class.java)
                .putExtra("STUDENT_ID", student.id)
        )
    }

    private fun showReceiptActions(
        file: java.io.File,
        receipt: String,
        student: Student,
        payment: FeePayment
    ) {
        AlertDialog.Builder(this)
            .setTitle("Receipt saved successfully")
            .setMessage("Receipt $receipt recorded by ${payment.collectedBy}. Total: ₹${String.format(Locale.US, "%.2f", payment.totalAmount)}.")
            .setItems(
                arrayOf("View PDF", "Print PDF", "Thermal Printer", "Share PDF")
            ) { _, choice ->
                runCatching {
                    when (choice) {
                        0 -> PaymentReceiptPdf.view(this, file)
                        1 -> PaymentReceiptPdf.print(this, file)
                        2 -> ThermalReceiptPrinter.choosePrinterAndPrint(
                            this, PaymentReceiptPdf.thermalText(student, payment)
                        )
                        3 -> PaymentReceiptPdf.share(this, file)
                    }
                }.onFailure {
                    Toast.makeText(this, "Receipt action failed: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
