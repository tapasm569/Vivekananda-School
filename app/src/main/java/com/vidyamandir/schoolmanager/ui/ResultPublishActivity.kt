package com.vidyamandir.schoolmanager.ui

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.withTransaction
import com.google.android.material.textfield.TextInputLayout
import com.vidyamandir.schoolmanager.R
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.ExamDefinition
import com.vidyamandir.schoolmanager.data.ExamResult
import com.vidyamandir.schoolmanager.data.ExamSubject
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.data.StudentExamSummary
import com.vidyamandir.schoolmanager.databinding.ActivityResultPublishBinding
import com.vidyamandir.schoolmanager.databinding.ItemPublishMarkInputBinding
import com.vidyamandir.schoolmanager.domain.GradeCalculator
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.IdGenerator
import com.vidyamandir.schoolmanager.util.ResultPdfGenerator
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PublishSubjectRow(
    val subjectName: String,
    val fullMarks: Int,
    val passMarks: Int,
    val hasTerm1: Boolean,
    val maxTerm1: Int,
    var term1Marks: Int? = null,
    val hasTerm2: Boolean,
    val maxTerm2: Int,
    var term2Marks: Int? = null,
    val hasTerm3Written: Boolean,
    val maxTerm3Written: Int,
    var term3WrittenMarks: Int? = null,
    val hasTerm3Oral: Boolean,
    val maxTerm3Oral: Int,
    var term3OralMarks: Int? = null,
    val term3WrittenLabel: String = "Written",
    val term3OralLabel: String = "Oral/Pr."
) {
    val hasAnyEnteredMark: Boolean
        get() = (hasTerm1 && term1Marks != null) ||
            (hasTerm2 && term2Marks != null) ||
            (hasTerm3Written && term3WrittenMarks != null) ||
            (hasTerm3Oral && term3OralMarks != null)

    val totalObtained: Int
        get() = (if (hasTerm1) (term1Marks ?: 0) else 0) +
            (if (hasTerm2) (term2Marks ?: 0) else 0) +
            (if (hasTerm3Written) (term3WrittenMarks ?: 0) else 0) +
            (if (hasTerm3Oral) (term3OralMarks ?: 0) else 0)

    val grade: String
        get() = GradeCalculator.calculate(totalObtained, fullMarks).grade

    fun validationErrors(): List<String> {
        val errors = mutableListOf<String>()
        val t1 = term1Marks ?: 0
        val t2 = term2Marks ?: 0
        val t3w = term3WrittenMarks ?: 0
        val t3o = term3OralMarks ?: 0
        if (hasTerm1 && t1 > maxTerm1) {
            errors.add("• $subjectName (1st Term): entered $t1, full marks is $maxTerm1")
        }
        if (hasTerm2 && t2 > maxTerm2) {
            errors.add("• $subjectName (2nd Term): entered $t2, full marks is $maxTerm2")
        }
        if (hasTerm3Written && t3w > maxTerm3Written) {
            val lbl = if (term3WrittenLabel.equals("Drill", true)) "Drill" else "3rd Term Written"
            errors.add("• $subjectName ($lbl): entered $t3w, full marks is $maxTerm3Written")
        }
        if (hasTerm3Oral && t3o > maxTerm3Oral) {
            val lbl = if (term3OralLabel.equals("W.E.", true)) "W.E." else "3rd Term Oral/Pr."
            errors.add("• $subjectName ($lbl): entered $t3o, full marks is $maxTerm3Oral")
        }
        if (errors.isEmpty() && totalObtained > fullMarks) {
            errors.add("• $subjectName (Total): entered $totalObtained, full marks is $fullMarks")
        }
        return errors
    }

    val hasError: Boolean get() = validationErrors().isNotEmpty()
}

class ResultPublishActivity : AppCompatActivity() {

    private lateinit var binding: ActivityResultPublishBinding
    private lateinit var db: AppDatabase
    private lateinit var adapter: PublishMarkAdapter

    private var examsList: List<ExamDefinition> = emptyList()
    private var selectedExam: ExamDefinition? = null
    private var selectedExamSubjects: List<ExamSubject> = emptyList()
    private var classStudents: List<Student> = emptyList()
    private var currentStudentIndex = 0
    private var subjectsObserveJob: Job? = null
    private var loadMarksJob: Job? = null

    private var isLoadingStudentMarks = false
    private var isSavingMarks = false

    private val subjectRows = mutableListOf<PublishSubjectRow>()
    private var userRole = "ADMIN"
    private var loggedInTeacherName = "Admin"
    private var activeTermMode = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_PUBLISH_RESULT)) return

        binding = ActivityResultPublishBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.toolbar.setNavigationOnClickListener { finish() }

        userRole = RoleGuard.getRole(this) ?: RoleGuard.ROLE_ADMIN
        loggedInTeacherName = if (RoleGuard.isAdmin(this)) "Admin" else RoleGuard.getTeacherName(this)
        val canExportPdf = RoleGuard.hasPermission(this, RoleGuard.PERM_EXPORT_MARKSHEET)
        val canAutoApprove = RoleGuard.hasPermission(this, RoleGuard.PERM_APPROVE_MARKSHEET)
        binding.btnGeneratePdf.visibility = if (canExportPdf) View.VISIBLE else View.GONE

        if (!canAutoApprove) {
            binding.toolbar.title = "Submit 3-Term Marks"
            binding.btnSaveMarks.text = "Submit"
            binding.btnSaveAndNext.text = "Submit & Next"
        }

        adapter = PublishMarkAdapter(subjectRows, { activeTermMode }) {
            updateOverallSummary()
        }
        binding.rvStudentMarks.layoutManager = LinearLayoutManager(this)
        binding.rvStudentMarks.adapter = adapter

        loadExams()
        setupListeners()
    }

    private fun setActionButtonsEnabled(enabled: Boolean) {
        binding.btnSaveMarks.isEnabled = enabled
        binding.btnSaveAndNext.isEnabled = enabled
        binding.btnGeneratePdf.isEnabled = enabled
    }

    private fun updateOverallSummary() {
        val hasAnyError = subjectRows.any { it.hasError }
        val totalFull = subjectRows.sumOf { it.fullMarks }
        val totalObt = subjectRows.sumOf { it.totalObtained }
        if (hasAnyError) {
            binding.tvOverallSummary.setBackgroundColor(Color.parseColor("#FEE2E2"))
            binding.tvOverallSummary.setTextColor(Color.parseColor("#DC2626"))
            binding.tvOverallSummary.text = "ERROR: One or more marks exceed full marks! Fix red fields."
            return
        }
        binding.tvOverallSummary.setBackgroundColor(Color.parseColor("#EFF6FF"))
        binding.tvOverallSummary.setTextColor(Color.parseColor("#0F3D6E"))
        val res = GradeCalculator.calculate(totalObt, totalFull)
        binding.tvOverallSummary.text =
            "Total: $totalObt / $totalFull  •  ${GradeCalculator.formatPercentage(res.percentage)} (Round: ${res.roundedPercentage}%)  •  Grade: ${res.grade} (${res.remark})"
    }

    private fun loadExams() {
        lifecycleScope.launch(Dispatchers.IO) {
            examsList = db.schoolDao().getAllExams().first()
            withContext(Dispatchers.Main) {
                if (examsList.isNotEmpty()) {
                    val examNames = examsList.map { "${it.examName} (${it.targetClass})" }
                    val arrayAdapter = ArrayAdapter(this@ResultPublishActivity, android.R.layout.simple_dropdown_item_1line, examNames)
                    binding.actvExamSelect.setAdapter(arrayAdapter)
                    binding.actvExamSelect.setText(examNames[0], false)
                    onExamChosen(examsList[0])
                } else {
                    binding.tvTargetClassBanner.text = "No exams set yet! Go to 'SET EXAMS' first."
                    setActionButtonsEnabled(false)
                }
            }
        }
    }

    private fun buildFallbackSubject(examId: Long, name: String): ExamSubject {
        val clean = name.trim()
        val lower = clean.lowercase()
        return when {
            lower.contains("math") -> ExamSubject(
                examId = examId, subjectName = clean, fullMarks = 100, passMarks = 40,
                hasWritten = true, maxWritten = 50, hasOral = false, maxOral = 0,
                hasTerm1 = true, maxTerm1 = 20, hasTerm2 = true, maxTerm2 = 30,
                hasTerm3Written = true, maxTerm3Written = 50, hasTerm3Oral = false, maxTerm3Oral = 0
            )
            lower.contains("draw") -> ExamSubject(
                examId = examId, subjectName = clean, fullMarks = 50, passMarks = 20,
                hasWritten = true, maxWritten = 50, hasOral = false, maxOral = 0,
                hasTerm1 = false, maxTerm1 = 0, hasTerm2 = false, maxTerm2 = 0,
                hasTerm3Written = true, maxTerm3Written = 50, hasTerm3Oral = false, maxTerm3Oral = 0
            )
            lower.contains("drill") || lower.contains("work") -> ExamSubject(
                examId = examId, subjectName = clean, fullMarks = 50, passMarks = 20,
                hasWritten = true, maxWritten = 25, hasOral = true, maxOral = 25,
                hasTerm1 = false, maxTerm1 = 0, hasTerm2 = false, maxTerm2 = 0,
                hasTerm3Written = true, maxTerm3Written = 25, hasTerm3Oral = true, maxTerm3Oral = 25,
                term3WrittenLabel = "Drill", term3OralLabel = "W.E."
            )
            else -> ExamSubject(
                examId = examId, subjectName = clean, fullMarks = 100, passMarks = 40,
                hasWritten = true, maxWritten = 40, hasOral = true, maxOral = 10,
                hasTerm1 = true, maxTerm1 = 20, hasTerm2 = true, maxTerm2 = 30,
                hasTerm3Written = true, maxTerm3Written = 40, hasTerm3Oral = true, maxTerm3Oral = 10
            )
        }
    }

    private fun onExamChosen(exam: ExamDefinition) {
        selectedExam = exam
        binding.tvTargetClassBanner.text = "Class: ${exam.targetClass} • Session: ${exam.academicYear} • Date: ${exam.examDate}"

        subjectsObserveJob?.cancel()
        loadMarksJob?.cancel()
        setActionButtonsEnabled(false)

        subjectsObserveJob = lifecycleScope.launch {
            val dao = db.schoolDao()
            val studentsForClass = withContext(Dispatchers.IO) {
                dao.getAllActiveStudents().first()
                    .filter { it.displayClass.equals(exam.targetClass, ignoreCase = true) }
                    .sortedBy { it.rollNo }
            }
            classStudents = studentsForClass
            if (classStudents.isNotEmpty()) {
                val studentNames = classStudents.map { "${it.fullName} (Roll ${it.rollNo})" }
                val studentAdapter = ArrayAdapter(this@ResultPublishActivity, android.R.layout.simple_dropdown_item_1line, studentNames)
                binding.actvStudentSelect.setAdapter(studentAdapter)
                binding.actvStudentSelect.setText(studentNames[0], false)
                currentStudentIndex = 0
            } else {
                binding.actvStudentSelect.setText("", false)
                Toast.makeText(this@ResultPublishActivity, "No active students in ${exam.targetClass}", Toast.LENGTH_SHORT).show()
            }

            dao.observeSubjectsForExam(exam.id).collect { syncedSubjects ->
                val effectiveSubjects = if (syncedSubjects.isNotEmpty()) {
                    syncedSubjects
                } else {
                    withContext(Dispatchers.IO) {
                        val classIds = classStudents.map { it.id }.toSet()
                        val existingResults = dao.getResultsForExam(exam.examName, exam.academicYear)
                            .filter { classIds.isEmpty() || it.studentId in classIds }
                        val fromResults = existingResults
                            .map { it.subjectName.trim() }
                            .filter { it.isNotBlank() }
                            .distinctBy { it.lowercase() }
                        if (fromResults.isNotEmpty()) {
                            fromResults.map { buildFallbackSubject(exam.id, it) }
                        } else {
                            val baseClassName = exam.targetClass.substringBefore(" (Sec").trim()
                            val cls = dao.getClassByName(baseClassName)
                            val fromClass = cls?.subjects.orEmpty()
                                .split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                                .distinctBy { it.lowercase() }
                            if (fromClass.isNotEmpty()) {
                                fromClass.map { buildFallbackSubject(exam.id, it) }
                            } else {
                                GradeCalculator.STANDARD_SCHOOL_SUBJECTS.map { buildFallbackSubject(exam.id, it) }
                            }
                        }
                    }
                }

                selectedExamSubjects = effectiveSubjects
                subjectRows.clear()
                effectiveSubjects.forEach { s ->
                    subjectRows.add(
                        PublishSubjectRow(
                            subjectName = s.subjectName,
                            fullMarks = s.fullMarks,
                            passMarks = s.passMarks,
                            hasTerm1 = s.hasTerm1,
                            maxTerm1 = s.maxTerm1,
                            hasTerm2 = s.hasTerm2,
                            maxTerm2 = s.maxTerm2,
                            hasTerm3Written = s.hasTerm3Written,
                            maxTerm3Written = s.maxTerm3Written,
                            hasTerm3Oral = s.hasTerm3Oral,
                            maxTerm3Oral = s.maxTerm3Oral,
                            term3WrittenLabel = s.term3WrittenLabel,
                            term3OralLabel = s.term3OralLabel
                        )
                    )
                }
                adapter.notifyDataSetChanged()
                updateOverallSummary()
                if (classStudents.isNotEmpty()) {
                    loadCurrentStudentMarks()
                } else {
                    setActionButtonsEnabled(false)
                }
            }
        }
    }

    private fun loadCurrentStudentMarks() {
        val exam = selectedExam ?: return
        val student = classStudents.getOrNull(currentStudentIndex) ?: return
        val targetStudentId = student.id
        val targetExamId = exam.id

        loadMarksJob?.cancel()
        isLoadingStudentMarks = true
        setActionButtonsEnabled(false)

        subjectRows.forEach {
            it.term1Marks = null
            it.term2Marks = null
            it.term3WrittenMarks = null
            it.term3OralMarks = null
        }
        adapter.notifyDataSetChanged()

        val rowKeys = subjectRows.map { it.subjectName.trim() }

        loadMarksJob = lifecycleScope.launch {
            try {
                val (loadedBySubject, summary) = withContext(Dispatchers.IO) {
                    val dao = db.schoolDao()
                    val map = mutableMapOf<String, ExamResult?>()
                    rowKeys.forEach { subName ->
                        map[subName.lowercase()] = dao.getExistingExamResult(
                            targetStudentId, exam.examName, exam.academicYear, subName
                        )
                    }
                    val sum = dao.getStudentExamSummary(targetStudentId, exam.examName, exam.academicYear)
                    Pair(map, sum)
                }

                if (selectedExam?.id != targetExamId ||
                    classStudents.getOrNull(currentStudentIndex)?.id != targetStudentId
                ) {
                    return@launch
                }

                subjectRows.forEach { row ->
                    val existing = loadedBySubject[row.subjectName.trim().lowercase()]
                    if (existing == null) {
                        row.term1Marks = null
                        row.term2Marks = null
                        row.term3WrittenMarks = null
                        row.term3OralMarks = null
                    } else {
                        row.term1Marks = if (row.hasTerm1) existing.term1Marks else null
                        row.term2Marks = if (row.hasTerm2) existing.term2Marks else null
                        row.term3WrittenMarks = if (row.hasTerm3Written) {
                            if (existing.term3WrittenMarks > 0) existing.term3WrittenMarks else existing.writtenMarks
                        } else null
                        row.term3OralMarks = if (row.hasTerm3Oral) {
                            if (existing.term3OralMarks > 0) existing.term3OralMarks else existing.oralMarks
                        } else null
                    }
                }

                adapter.notifyDataSetChanged()
                updateOverallSummary()
                binding.etProgress.setText(summary?.progress ?: "")
                binding.etAttendance.setText(summary?.attendance ?: "Regular")
                binding.etCharacter.setText(summary?.character ?: "Good")
                binding.etPosition.setText(summary?.positionInClass ?: "")
                binding.etRemarks.setText(summary?.remarks ?: "")
            } finally {
                if (selectedExam?.id == targetExamId &&
                    classStudents.getOrNull(currentStudentIndex)?.id == targetStudentId
                ) {
                    isLoadingStudentMarks = false
                    if (!isSavingMarks) setActionButtonsEnabled(true)
                }
            }
        }
    }

    private fun setupListeners() {
        binding.actvExamSelect.setOnItemClickListener { _, _, position, _ ->
            if (isSavingMarks) return@setOnItemClickListener
            onExamChosen(examsList[position])
        }

        binding.actvStudentSelect.setOnItemClickListener { _, _, position, _ ->
            if (isSavingMarks) return@setOnItemClickListener
            currentStudentIndex = position
            loadCurrentStudentMarks()
        }

        binding.chipGroupTermFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            activeTermMode = when (checkedIds.firstOrNull()) {
                R.id.chipTerm1 -> 1
                R.id.chipTerm2 -> 2
                R.id.chipTerm3 -> 3
                else -> 0
            }
            adapter.notifyDataSetChanged()
        }

        binding.btnToggleRemarks.setOnClickListener {
            val show = binding.llRemarksBody.visibility != View.VISIBLE
            binding.llRemarksBody.visibility = if (show) View.VISIBLE else View.GONE
            binding.btnToggleRemarks.text = if (show) {
                "▴ Hide Progress, Attendance, Character & Remarks"
            } else {
                "▾ Progress, Attendance, Character & Remarks"
            }
        }

        binding.btnSaveMarks.setOnClickListener {
            saveCurrentStudentMarks {
                if (RoleGuard.hasPermission(this, RoleGuard.PERM_APPROVE_MARKSHEET)) {
                    Toast.makeText(this, "Saved & Approved!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnSaveAndNext.setOnClickListener {
            saveCurrentStudentMarks(keepDisabledOnComplete = true) {
                if (currentStudentIndex < classStudents.size - 1) {
                    currentStudentIndex++
                    val nextStudent = classStudents[currentStudentIndex]
                    binding.actvStudentSelect.setText("${nextStudent.fullName} (Roll ${nextStudent.rollNo})", false)
                    loadCurrentStudentMarks()
                    Toast.makeText(this, "Next: ${nextStudent.fullName}", Toast.LENGTH_SHORT).show()
                } else {
                    setActionButtonsEnabled(true)
                    Toast.makeText(this, "All students in this class completed!", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.btnGeneratePdf.setOnClickListener {
            if (RoleGuard.hasPermission(this, RoleGuard.PERM_APPROVE_MARKSHEET)) {
                saveCurrentStudentMarks {
                    generateAndOpenPdf()
                }
            } else {
                generateAndOpenPdf()
            }
        }
    }

    private fun saveCurrentStudentMarks(
        keepDisabledOnComplete: Boolean = false,
        onComplete: () -> Unit
    ) {
        if (isLoadingStudentMarks || isSavingMarks) {
            Toast.makeText(this, "Please wait, loading student marks...", Toast.LENGTH_SHORT).show()
            return
        }

        val exam = selectedExam
        val student = classStudents.getOrNull(currentStudentIndex)
        if (exam == null || student == null) {
            Toast.makeText(this, "No student or exam selected", Toast.LENGTH_SHORT).show()
            return
        }

        val snapshotRows = subjectRows.map { it.copy() }
        val allErrors = snapshotRows.flatMap { it.validationErrors() }
        if (allErrors.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Invalid Marks Entered")
                .setMessage(
                    "Marks cannot be greater than Full Marks:\n\n" +
                        allErrors.joinToString("\n") +
                        "\n\nPlease fix the highlighted fields and try again."
                )
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val canAutoApprove = RoleGuard.hasPermission(this, RoleGuard.PERM_APPROVE_MARKSHEET)
        val progress = binding.etProgress.text?.toString()?.trim().orEmpty()
        val attendance = binding.etAttendance.text?.toString()?.trim().orEmpty().ifBlank { "Regular" }
        val character = binding.etCharacter.text?.toString()?.trim().orEmpty().ifBlank { "Good" }
        val position = binding.etPosition.text?.toString()?.trim().orEmpty()
        val remarks = binding.etRemarks.text?.toString()?.trim().orEmpty()
        val subjectsSnapshot = selectedExamSubjects.toList()

        isSavingMarks = true
        setActionButtonsEnabled(false)

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val savedResultsForSync = mutableListOf<ExamResult>()
                var savedSummaryForSync: StudentExamSummary? = null
                var recoveredSubjectsForSync: List<ExamSubject> = emptyList()
                var pendingSubmittedCount = 0
                var summaryChanged = false

                db.withTransaction {
                    val dao = db.schoolDao()

                    if (dao.getSubjectsForExam(exam.id).isEmpty() && subjectsSnapshot.isNotEmpty()) {
                        val toSave = subjectsSnapshot.map {
                            it.copy(
                                id = IdGenerator.nextId(this@ResultPublishActivity),
                                examId = exam.id,
                                updatedAt = System.currentTimeMillis()
                            )
                        }
                        val ids = dao.insertExamSubjects(toSave)
                        recoveredSubjectsForSync = toSave.mapIndexed { idx, sub ->
                            sub.copy(id = ids.getOrNull(idx) ?: sub.id)
                        }
                    }

                    snapshotRows.distinctBy { it.subjectName.trim().lowercase() }.forEach { row ->
                        val subjectName = row.subjectName.trim()
                        val existing = dao.getExistingExamResult(
                            student.id, exam.examName, exam.academicYear, subjectName
                        )

                        if (existing == null && !row.hasAnyEnteredMark) return@forEach

                        val t1 = if (row.hasTerm1) (row.term1Marks ?: 0).coerceIn(0, row.maxTerm1) else 0
                        val t2 = if (row.hasTerm2) (row.term2Marks ?: 0).coerceIn(0, row.maxTerm2) else 0
                        val t3w = if (row.hasTerm3Written) (row.term3WrittenMarks ?: 0).coerceIn(0, row.maxTerm3Written) else 0
                        val t3o = if (row.hasTerm3Oral) (row.term3OralMarks ?: 0).coerceIn(0, row.maxTerm3Oral) else 0
                        val total = t1 + t2 + t3w + t3o

                        val oldT1 = existing?.term1Marks ?: 0
                        val oldT2 = existing?.term2Marks ?: 0
                        val oldT3W = when {
                            existing == null -> 0
                            existing.term3WrittenMarks > 0 -> existing.term3WrittenMarks
                            else -> existing.writtenMarks
                        }
                        val oldT3O = when {
                            existing == null -> 0
                            existing.term3OralMarks > 0 -> existing.term3OralMarks
                            else -> existing.oralMarks
                        }
                        val marksChanged = existing == null ||
                            t1 != oldT1 || t2 != oldT2 || t3w != oldT3W || t3o != oldT3O
                        val wasRejected = existing?.approvalStatus.equals("REJECTED", ignoreCase = true)

                        if (!canAutoApprove) {
                            if (existing != null && !marksChanged && !wasRejected) return@forEach
                        }

                        val newApprovalStatus = if (canAutoApprove) "APPROVED" else "PENDING"
                        if (newApprovalStatus == "PENDING") pendingSubmittedCount++

                        val createNewRevision = !canAutoApprove &&
                            existing != null &&
                            existing.approvalStatus.equals("APPROVED", ignoreCase = true)

                        val targetId = if (existing == null || createNewRevision) {
                            IdGenerator.nextId(this@ResultPublishActivity)
                        } else {
                            existing.id
                        }

                        val result = ExamResult(
                            id = targetId,
                            studentId = student.id,
                            examName = exam.examName,
                            academicYear = exam.academicYear,
                            subjectName = subjectName,
                            fullMarks = row.fullMarks,
                            writtenMarks = t3w,
                            oralMarks = t3o,
                            practicalMarks = 0,
                            grade = GradeCalculator.calculate(total, row.fullMarks).grade,
                            submittedByTeacher = loggedInTeacherName,
                            approvalStatus = newApprovalStatus,
                            passMarks = row.passMarks,
                            term1Marks = t1,
                            term2Marks = t2,
                            term3WrittenMarks = t3w,
                            term3OralMarks = t3o,
                            updatedAt = System.currentTimeMillis()
                        )

                        val savedId = if (existing != null && !createNewRevision) {
                            dao.updateExamResult(result)
                            existing.id
                        } else {
                            dao.insertExamResult(result)
                        }
                        savedResultsForSync.add(result.copy(id = savedId))
                    }

                    // Remarks & student summary save directly for both Admin and Teachers (no Admin approval needed)
                    val existingSummary = dao.getStudentExamSummary(student.id, exam.examName, exam.academicYear)
                    val hasNonDefaultRemarks = progress.isNotBlank() ||
                        position.isNotBlank() ||
                        remarks.isNotBlank() ||
                        attendance != "Regular" ||
                        character != "Good"
                    val isDifferent = if (existingSummary == null) {
                        hasNonDefaultRemarks || canAutoApprove
                    } else {
                        existingSummary.progress != progress ||
                            existingSummary.attendance != attendance ||
                            existingSummary.character != character ||
                            existingSummary.positionInClass != position ||
                            existingSummary.remarks != remarks
                    }

                    if (isDifferent) {
                        summaryChanged = true
                        val summaryObj = StudentExamSummary(
                            id = existingSummary?.id ?: IdGenerator.nextId(this@ResultPublishActivity),
                            studentId = student.id,
                            examName = exam.examName,
                            academicYear = exam.academicYear,
                            progress = progress,
                            attendance = attendance,
                            character = character,
                            positionInClass = position,
                            remarks = remarks,
                            updatedAt = System.currentTimeMillis()
                        )
                        val savedSummaryId = dao.insertStudentExamSummary(summaryObj)
                        savedSummaryForSync = summaryObj.copy(id = savedSummaryId)
                    }
                }

                recoveredSubjectsForSync.forEach { FirebaseSyncManager.syncExamSubject(it) }
                savedResultsForSync.forEach { FirebaseSyncManager.syncExamResult(it) }
                savedSummaryForSync?.let { FirebaseSyncManager.syncStudentExamSummary(it) }

                withContext(Dispatchers.Main) {
                    isSavingMarks = false
                    if (!canAutoApprove && pendingSubmittedCount == 0 && !summaryChanged) {
                        setActionButtonsEnabled(true)
                        Toast.makeText(
                            this@ResultPublishActivity,
                            "No new or changed marks or remarks to save.",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        if (!canAutoApprove) {
                            val toastText = when {
                                pendingSubmittedCount > 0 && summaryChanged ->
                                    "Submitted $pendingSubmittedCount subject(s) for approval & saved remarks!"
                                pendingSubmittedCount > 0 ->
                                    "Submitted $pendingSubmittedCount subject(s) for Admin approval!"
                                else ->
                                    "Remarks & student summary saved!"
                            }
                            Toast.makeText(this@ResultPublishActivity, toastText, Toast.LENGTH_SHORT).show()
                        }
                        if (!keepDisabledOnComplete) setActionButtonsEnabled(true)
                        onComplete()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isSavingMarks = false
                    setActionButtonsEnabled(true)
                    Toast.makeText(this@ResultPublishActivity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun generateAndOpenPdf() {
        if (!RoleGuard.hasPermission(this, RoleGuard.PERM_EXPORT_MARKSHEET)) {
            Toast.makeText(this, "PDF export not permitted by Admin", Toast.LENGTH_SHORT).show()
            return
        }
        val student = classStudents.getOrNull(currentStudentIndex) ?: return
        val exam = selectedExam ?: return

        lifecycleScope.launch(Dispatchers.IO) {
            val dao = db.schoolDao()
            val examResults = dao.getApprovedStudentExamResultsForYear(student.id, exam.examName, exam.academicYear)
            val allApprovedExamResults = dao.getApprovedResultsForExam(exam.examName, exam.academicYear)
            val classIds = classStudents.map { it.id }.toSet()
            val classResults = allApprovedExamResults.filter { it.studentId in classIds }

            val highestBySubject = classResults
                .groupBy { it.subjectName.trim().lowercase() }
                .mapValues { (_, list) -> list.maxOfOrNull { it.obtainedMarks } ?: 0 }

            val totalsByStudent = classResults
                .groupBy { it.studentId }
                .mapValues { (_, list) -> list.sumOf { it.obtainedMarks } }
            val myTotal = totalsByStudent[student.id] ?: 0
            val rankNum = if (totalsByStudent.containsKey(student.id)) {
                GradeCalculator.calculateDenseRank(myTotal, totalsByStudent.values)
            } else 0

            val summary = dao.getStudentExamSummary(student.id, exam.examName, exam.academicYear)

            withContext(Dispatchers.Main) {
                if (examResults.isEmpty()) {
                    Toast.makeText(
                        this@ResultPublishActivity,
                        "No approved marks found for this student. Approve marks first.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@withContext
                }
                try {
                    val pdfDir = File(cacheDir, "report_cards").apply { if (!exists()) mkdirs() }
                    val pdfFile = File(pdfDir, "Report_${student.fullName.replace(" ", "_")}.pdf")

                    ResultPdfGenerator(this@ResultPublishActivity).generateReportCard(
                        student = student,
                        examName = exam.examName,
                        results = examResults,
                        outputFile = pdfFile,
                        subjects = selectedExamSubjects,
                        highestBySubject = highestBySubject,
                        summary = summary,
                        academicYear = exam.academicYear,
                        computedPosition = GradeCalculator.formatRank(rankNum)
                    )

                    val uri: Uri = FileProvider.getUriForFile(
                        this@ResultPublishActivity,
                        "${packageName}.fileprovider",
                        pdfFile
                    )
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/pdf")
                        flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NO_HISTORY
                    }
                    startActivity(Intent.createChooser(intent, "Open Report Card"))
                } catch (e: Exception) {
                    Toast.makeText(this@ResultPublishActivity, "PDF Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    class PublishMarkAdapter(
        private val list: List<PublishSubjectRow>,
        private val termModeProvider: () -> Int,
        private val onMarksChanged: () -> Unit
    ) : RecyclerView.Adapter<PublishMarkAdapter.ViewHolder>() {

        class ViewHolder(val b: ItemPublishMarkInputBinding) : RecyclerView.ViewHolder(b.root) {
            val watchers = mutableMapOf<EditText, TextWatcher>()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemPublishMarkInputBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        private fun bindInput(
            holder: ViewHolder,
            til: TextInputLayout,
            editText: EditText,
            currentVal: Int?,
            maxVal: Int,
            onUpdate: (Int?) -> Unit
        ) {
            holder.watchers.remove(editText)?.let { editText.removeTextChangedListener(it) }
            val text = currentVal?.toString() ?: ""
            if (editText.text?.toString() != text) {
                editText.setText(text)
            }
            til.error = if ((currentVal ?: 0) > maxVal) "Max $maxVal" else null

            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val raw = s?.toString()?.trim().orEmpty()
                    val v = if (raw.isEmpty()) null else (raw.toIntOrNull() ?: 0).coerceAtLeast(0)
                    til.error = if ((v ?: 0) > maxVal) "Max $maxVal" else null
                    onUpdate(v)
                }
                override fun afterTextChanged(s: Editable?) {}
            }
            holder.watchers[editText] = watcher
            editText.addTextChangedListener(watcher)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = list[position]
            val b = holder.b
            val mode = termModeProvider()

            b.tvSubjectTitle.text = "${item.subjectName} (${item.fullMarks})"

            val showT1 = item.hasTerm1 && (mode == 0 || mode == 1)
            val showT2 = item.hasTerm2 && (mode == 0 || mode == 2)
            val showT3W = item.hasTerm3Written && (mode == 0 || mode == 3)
            val showT3O = item.hasTerm3Oral && (mode == 0 || mode == 3)

            b.tilTerm1.visibility = if (showT1) View.VISIBLE else View.GONE
            b.tilTerm1.hint = "1st /${item.maxTerm1}"

            b.tilTerm2.visibility = if (showT2) View.VISIBLE else View.GONE
            b.tilTerm2.hint = "2nd /${item.maxTerm2}"

            b.tilTerm3Written.visibility = if (showT3W) View.VISIBLE else View.GONE
            val wShort = if (item.term3WrittenLabel.equals("Drill", true)) "Drill" else "3rd W"
            b.tilTerm3Written.hint = "$wShort /${item.maxTerm3Written}"

            b.tilTerm3Oral.visibility = if (showT3O) View.VISIBLE else View.GONE
            val oShort = if (item.term3OralLabel.equals("W.E.", true)) "W.E." else "3rd O"
            b.tilTerm3Oral.hint = "$oShort /${item.maxTerm3Oral}"

            fun styleBadge() {
                if (item.hasError) {
                    b.tvGradeBadge.text = "ERROR: > Max"
                    b.tvGradeBadge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                    b.tvGradeBadge.setTextColor(Color.parseColor("#DC2626"))
                } else if (!item.hasAnyEnteredMark) {
                    b.tvGradeBadge.text = "Not Entered"
                    b.tvGradeBadge.setBackgroundColor(Color.parseColor("#F1F5F9"))
                    b.tvGradeBadge.setTextColor(Color.parseColor("#64748B"))
                } else {
                    b.tvGradeBadge.text = "${item.totalObtained}/${item.fullMarks} • ${item.grade}"
                    b.tvGradeBadge.setBackgroundColor(Color.parseColor("#DCFCE7"))
                    b.tvGradeBadge.setTextColor(Color.parseColor("#16A34A"))
                }
            }

            fun refreshBadge() {
                styleBadge()
                onMarksChanged()
            }

            bindInput(holder, b.tilTerm1, b.etTerm1, item.term1Marks, item.maxTerm1) {
                item.term1Marks = it; refreshBadge()
            }
            bindInput(holder, b.tilTerm2, b.etTerm2, item.term2Marks, item.maxTerm2) {
                item.term2Marks = it; refreshBadge()
            }
            bindInput(holder, b.tilTerm3Written, b.etTerm3Written, item.term3WrittenMarks, item.maxTerm3Written) {
                item.term3WrittenMarks = it; refreshBadge()
            }
            bindInput(holder, b.tilTerm3Oral, b.etTerm3Oral, item.term3OralMarks, item.maxTerm3Oral) {
                item.term3OralMarks = it; refreshBadge()
            }

            styleBadge()
        }

        override fun getItemCount() = list.size
    }
}
