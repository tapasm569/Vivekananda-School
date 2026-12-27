package com.vidyamandir.schoolmanager.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.withTransaction
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.ExamDefinition
import com.vidyamandir.schoolmanager.data.ExamSubject
import com.vidyamandir.schoolmanager.databinding.ActivitySetExamsBinding
import com.vidyamandir.schoolmanager.databinding.ItemExamSubjectConfigBinding
import com.vidyamandir.schoolmanager.databinding.ItemMonthFeeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.roundToInt

data class SubjectConfigItem(
    var name: String,
    var fullMarks: Int = 100,
    var passMarks: Int = 40,
    var hasTerm1: Boolean = true,
    var maxTerm1: Int = 20,
    var hasTerm2: Boolean = true,
    var maxTerm2: Int = 30,
    var hasTerm3Written: Boolean = true,
    var maxTerm3Written: Int = 40,
    var hasTerm3Oral: Boolean = true,
    var maxTerm3Oral: Int = 10,
    var term3WrittenLabel: String = "Written",
    var term3OralLabel: String = "Oral/Practical"
) {
    fun computeFullMarks(): Int {
        return (if (hasTerm1) maxTerm1 else 0) +
            (if (hasTerm2) maxTerm2 else 0) +
            (if (hasTerm3Written) maxTerm3Written else 0) +
            (if (hasTerm3Oral) maxTerm3Oral else 0)
    }
}

class SetExamsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetExamsBinding
    private lateinit var db: AppDatabase
    private val configuredSubjects = mutableListOf<SubjectConfigItem>()
    private lateinit var subjectAdapter: SubjectConfigAdapter
    private var availableClassUnits = mutableListOf<String>()
    private val availableClassSubjects = mutableMapOf<String, List<String>>()
    private var editingExamId: Long? = null
    private var editingExam: ExamDefinition? = null
    private var selectedAcademicYear = Calendar.getInstance().get(Calendar.YEAR)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetExamsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.toolbar.setNavigationOnClickListener { finish() }

        setupSessionYearPicker()
        setupSubjectsRecycler()
        loadClasses()
        observeExams()

        binding.actvClassSelect.setOnItemClickListener { _, _, position, _ ->
            val selected = availableClassUnits.getOrNull(position)
            if (selected != null && editingExam == null) {
                populateSubjectsForClass(selected)
            }
        }

        binding.btnLoadTemplate.setOnClickListener {
            configuredSubjects.clear()
            configuredSubjects.addAll(printedSchoolTemplate())
            subjectAdapter.notifyDataSetChanged()
            updateGrandSummary()
            Toast.makeText(this, "Loaded 11-subject 3-Term printed card template (1000 Marks)", Toast.LENGTH_SHORT).show()
        }

        binding.btnAddSubject.setOnClickListener {
            configuredSubjects.add(SubjectConfigItem("New Subject"))
            subjectAdapter.notifyItemInserted(configuredSubjects.size - 1)
            updateGrandSummary()
        }

        binding.btnSaveExamConfig.setOnClickListener {
            saveExamSetup()
        }
    }

    private fun setupSessionYearPicker() {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        val years = listOf(currentYear, currentYear + 1)
        val labels = years.map { it.toString() }

        binding.actvAcademicYear.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, labels)
        )
        selectedAcademicYear = currentYear
        binding.actvAcademicYear.setText(selectedAcademicYear.toString(), false)
        binding.etExamName.setText("Annual 3-Term Evaluation $selectedAcademicYear")
        binding.etExamDate.setText("$selectedAcademicYear-12-20")

        binding.actvAcademicYear.setOnItemClickListener { _, _, position, _ ->
            selectedAcademicYear = years[position]
            if (editingExam == null) {
                binding.etExamName.setText("Annual 3-Term Evaluation $selectedAcademicYear")
                binding.etExamDate.setText("$selectedAcademicYear-12-20")
            }
        }
    }

    private fun setupSubjectsRecycler() {
        subjectAdapter = SubjectConfigAdapter(configuredSubjects) {
            updateGrandSummary()
        }
        binding.rvConfiguredSubjects.layoutManager = LinearLayoutManager(this)
        binding.rvConfiguredSubjects.adapter = subjectAdapter
    }

    private fun updateGrandSummary() {
        val totalFull = configuredSubjects.sumOf { it.computeFullMarks() }
        val totalPass = configuredSubjects.sumOf { it.passMarks }
        binding.tvGrandSummary.text =
            "Subjects: ${configuredSubjects.size}  •  Full Marks: $totalFull  •  Pass Marks: $totalPass"
    }

    private fun printedSchoolTemplate(): List<SubjectConfigItem> {
        return listOf(
            SubjectConfigItem("Bengali", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("English", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("Mathematics", 100, 40, true, 20, true, 30, true, 50, false, 0),
            SubjectConfigItem("General Knowledge", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("Hindi", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("History", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("Geography", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("Science", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("Computer", 100, 40, true, 20, true, 30, true, 40, true, 10),
            SubjectConfigItem("Drawing", 50, 20, false, 0, false, 0, true, 50, false, 0),
            SubjectConfigItem(
                name = "Drill/Work Education",
                fullMarks = 50,
                passMarks = 20,
                hasTerm1 = false,
                maxTerm1 = 0,
                hasTerm2 = false,
                maxTerm2 = 0,
                hasTerm3Written = true,
                maxTerm3Written = 25,
                hasTerm3Oral = true,
                maxTerm3Oral = 25,
                term3WrittenLabel = "Drill",
                term3OralLabel = "W.E."
            )
        )
    }

    private fun buildSmartSubject(name: String): SubjectConfigItem {
        val lower = name.trim().lowercase()
        return when {
            lower.contains("math") -> SubjectConfigItem(name.trim(), 100, 40, true, 20, true, 30, true, 50, false, 0)
            lower.contains("draw") -> SubjectConfigItem(name.trim(), 50, 20, false, 0, false, 0, true, 50, false, 0)
            lower.contains("drill") || lower.contains("work") -> SubjectConfigItem(
                name = name.trim(),
                fullMarks = 50,
                passMarks = 20,
                hasTerm1 = false,
                maxTerm1 = 0,
                hasTerm2 = false,
                maxTerm2 = 0,
                hasTerm3Written = true,
                maxTerm3Written = 25,
                hasTerm3Oral = true,
                maxTerm3Oral = 25,
                term3WrittenLabel = "Drill",
                term3OralLabel = "W.E."
            )
            else -> SubjectConfigItem(name.trim(), 100, 40, true, 20, true, 30, true, 40, true, 10)
        }
    }

    private fun populateSubjectsForClass(classLabel: String) {
        val names = availableClassSubjects[classLabel].orEmpty()
        val newSubjects = if (names.isNotEmpty()) {
            names.map { buildSmartSubject(it) }
        } else {
            printedSchoolTemplate()
        }

        configuredSubjects.clear()
        configuredSubjects.addAll(newSubjects)
        subjectAdapter.notifyDataSetChanged()
        updateGrandSummary()
    }

    private fun loadClasses() {
        lifecycleScope.launch(Dispatchers.IO) {
            val classes = db.schoolDao().getAllClasses().first()
            availableClassUnits.clear()
            availableClassSubjects.clear()
            for (cls in classes) {
                for (unit in cls.getDisplayUnits()) {
                    val label = if (unit.second.isNotBlank()) "${unit.first} (Sec ${unit.second})" else unit.first
                    availableClassUnits.add(label)
                    availableClassSubjects[label] = cls.subjects
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinctBy { it.lowercase() }
                }
            }
            withContext(Dispatchers.Main) {
                if (availableClassUnits.isNotEmpty()) {
                    val adapter = ArrayAdapter(this@SetExamsActivity, android.R.layout.simple_dropdown_item_1line, availableClassUnits)
                    binding.actvClassSelect.setAdapter(adapter)
                    binding.actvClassSelect.setText(availableClassUnits[0], false)
                    populateSubjectsForClass(availableClassUnits[0])
                } else {
                    configuredSubjects.clear()
                    configuredSubjects.addAll(printedSchoolTemplate())
                    subjectAdapter.notifyDataSetChanged()
                    updateGrandSummary()
                }
            }
        }
    }

    private fun saveExamSetup() {
        val selectedClass = binding.actvClassSelect.text?.toString()?.trim().orEmpty()
        val examName = binding.etExamName.text?.toString()?.trim().orEmpty()
        val examDate = binding.etExamDate.text?.toString()?.trim().orEmpty()
        val oldExam = editingExam
        val academicYear = oldExam?.academicYear ?: selectedAcademicYear

        if (selectedClass.isBlank() || examName.isBlank() || examDate.isBlank()) {
            Toast.makeText(this, "Please enter class, exam title and date", Toast.LENGTH_SHORT).show()
            return
        }

        if (oldExam != null &&
            (examName != oldExam.examName || selectedClass != oldExam.targetClass)) {
            Toast.makeText(this, "Exam title and class cannot be changed while editing.", Toast.LENGTH_LONG).show()
            return
        }

        if (configuredSubjects.isEmpty()) {
            Toast.makeText(this, "Please add at least one subject", Toast.LENGTH_SHORT).show()
            return
        }

        val names = configuredSubjects.map { it.name.trim() }
        if (names.any { it.isBlank() } || names.distinctBy { it.lowercase() }.size != names.size) {
            Toast.makeText(this, "Subject names must be filled and unique", Toast.LENGTH_SHORT).show()
            return
        }

        for (subject in configuredSubjects) {
            subject.fullMarks = subject.computeFullMarks()
            if (subject.fullMarks <= 0 || subject.passMarks <= 0 || subject.passMarks > subject.fullMarks) {
                Toast.makeText(this, "Check Full/Pass marks for ${subject.name}", Toast.LENGTH_LONG).show()
                return
            }
        }

        lifecycleScope.launch {
            try {
                var subjectsLocked = false

                withContext(Dispatchers.IO) {
                    db.withTransaction {
                        val dao = db.schoolDao()
                        val duplicate = dao.findExistingExam(examName, selectedClass, academicYear)

                        check(duplicate == null || duplicate.id == editingExamId) {
                            "An exam with this title already exists for this class and session"
                        }

                        if (oldExam != null) {
                            val resultCount = dao.countExamResults(oldExam.examName, oldExam.academicYear)
                            if (resultCount > 0) {
                                dao.updateExam(oldExam.copy(examDate = examDate))
                                subjectsLocked = true
                                return@withTransaction
                            }
                        }

                        val examId = if (oldExam != null) {
                            dao.updateExam(oldExam.copy(examDate = examDate))
                            dao.deleteExamSubjects(oldExam.id)
                            oldExam.id
                        } else {
                            dao.insertExam(
                                ExamDefinition(
                                    examName = examName,
                                    targetClass = selectedClass,
                                    examDate = examDate,
                                    academicYear = academicYear
                                )
                            )
                        }

                        val subjects = configuredSubjects.map { item ->
                            val isDrill = item.name.lowercase().contains("drill") || item.name.lowercase().contains("work")
                            val wLabel = if (isDrill) "Drill" else item.term3WrittenLabel.ifBlank { "Written" }
                            val oLabel = if (isDrill) "W.E." else item.term3OralLabel.ifBlank { "Oral/Practical" }
                            ExamSubject(
                                examId = examId,
                                subjectName = item.name.trim(),
                                fullMarks = item.fullMarks,
                                hasWritten = item.hasTerm3Written,
                                maxWritten = if (item.hasTerm3Written) item.maxTerm3Written else 0,
                                hasOral = item.hasTerm3Oral,
                                maxOral = if (item.hasTerm3Oral) item.maxTerm3Oral else 0,
                                hasPractical = false,
                                maxPractical = 0,
                                passMarks = item.passMarks,
                                hasTerm1 = item.hasTerm1,
                                maxTerm1 = if (item.hasTerm1) item.maxTerm1 else 0,
                                hasTerm2 = item.hasTerm2,
                                maxTerm2 = if (item.hasTerm2) item.maxTerm2 else 0,
                                hasTerm3Written = item.hasTerm3Written,
                                maxTerm3Written = if (item.hasTerm3Written) item.maxTerm3Written else 0,
                                hasTerm3Oral = item.hasTerm3Oral,
                                maxTerm3Oral = if (item.hasTerm3Oral) item.maxTerm3Oral else 0,
                                term3WrittenLabel = wLabel,
                                term3OralLabel = oLabel
                            )
                        }

                        dao.insertExamSubjects(subjects)
                    }
                }

                editingExamId = null
                editingExam = null
                binding.btnSaveExamConfig.text = "Save 3-Term Exam Setup"

                Toast.makeText(
                    this@SetExamsActivity,
                    when {
                        subjectsLocked -> "Exam date updated. Subjects are locked because marks already exist."
                        oldExam != null -> "3-Term Exam updated successfully!"
                        else -> "3-Term Exam saved for $selectedClass ($academicYear)!"
                    },
                    Toast.LENGTH_LONG
                ).show()

            } catch (e: Exception) {
                Toast.makeText(
                    this@SetExamsActivity,
                    "Exam not saved: ${e.message ?: "Unknown error"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun observeExams() {
        binding.rvExistingExams.layoutManager = LinearLayoutManager(this)

        lifecycleScope.launch {
            db.schoolDao().getAllExams().collect { exams ->
                binding.rvExistingExams.adapter =
                    object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

                        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                            val b = ItemMonthFeeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                            return object : RecyclerView.ViewHolder(b.root) {}
                        }

                        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                            val exam = exams[position]
                            val b = ItemMonthFeeBinding.bind(holder.itemView)

                            b.tvMonthName.text = "${exam.examName} (${exam.targetClass})"
                            b.tvFeeBreakdown.text = "Date: ${exam.examDate} • Session: ${exam.academicYear}"
                            b.tvStatusBadge.text = "3-TERM"
                            b.cbSelectMonth.visibility = android.view.View.GONE
                            b.btnEditClass.visibility = android.view.View.VISIBLE
                            b.btnDeleteExam.visibility = android.view.View.VISIBLE

                            b.btnEditClass.setOnClickListener { loadExamForEditing(exam) }

                            b.btnDeleteExam.setOnClickListener {
                                androidx.appcompat.app.AlertDialog.Builder(this@SetExamsActivity)
                                    .setTitle("Delete ${exam.examName}?")
                                    .setMessage("This will remove the exam setup and its configured subjects. Existing student result records will be retained. Continue?")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Delete") { _, _ ->
                                        lifecycleScope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    db.withTransaction {
                                                        db.schoolDao().deleteExam(exam)
                                                    }
                                                }
                                                Toast.makeText(this@SetExamsActivity, "Exam deleted.", Toast.LENGTH_SHORT).show()
                                            } catch (e: Exception) {
                                                Toast.makeText(this@SetExamsActivity, "Delete failed: ${e.message}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                    .show()
                            }
                        }

                        override fun getItemCount() = exams.size
                    }
            }
        }
    }

    private fun loadExamForEditing(exam: ExamDefinition) {
        lifecycleScope.launch {
            try {
                val loadedSubjects = withContext(Dispatchers.IO) {
                    db.schoolDao().getSubjectsForExam(exam.id).map { s ->
                        SubjectConfigItem(
                            name = s.subjectName,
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
                    }
                }

                editingExamId = exam.id
                editingExam = exam
                selectedAcademicYear = exam.academicYear

                binding.etExamName.setText(exam.examName)
                binding.etExamDate.setText(exam.examDate)
                binding.actvClassSelect.setText(exam.targetClass, false)
                binding.actvAcademicYear.setText(exam.academicYear.toString(), false)

                configuredSubjects.clear()
                configuredSubjects.addAll(loadedSubjects)
                subjectAdapter.notifyDataSetChanged()
                updateGrandSummary()

                binding.btnSaveExamConfig.text = "Update 3-Term Exam"
                Toast.makeText(this@SetExamsActivity, "Loaded exam for editing", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SetExamsActivity, "Could not load exam: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    class SubjectConfigAdapter(
        private val list: MutableList<SubjectConfigItem>,
        private val onTotalsChanged: () -> Unit
    ) : RecyclerView.Adapter<SubjectConfigAdapter.ViewHolder>() {

        class ViewHolder(val b: ItemExamSubjectConfigBinding) : RecyclerView.ViewHolder(b.root) {
            val watchers = mutableMapOf<EditText, TextWatcher>()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemExamSubjectConfigBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        private fun watch(holder: ViewHolder, field: EditText, update: (String) -> Unit) {
            holder.watchers.remove(field)?.let { field.removeTextChangedListener(it) }
            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    update(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) {}
            }
            holder.watchers[field] = watcher
            field.addTextChangedListener(watcher)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = list[position]
            val b = holder.b

            holder.watchers.forEach { (field, watcher) -> field.removeTextChangedListener(watcher) }
            holder.watchers.clear()

            b.cbTerm1.setOnCheckedChangeListener(null)
            b.cbTerm2.setOnCheckedChangeListener(null)
            b.cbTerm3Written.setOnCheckedChangeListener(null)
            b.cbTerm3Oral.setOnCheckedChangeListener(null)

            val isDrill = item.name.lowercase().contains("drill") || item.name.lowercase().contains("work")
            b.cbTerm3Written.text = if (isDrill) "Drill" else "3rd Written"
            b.cbTerm3Oral.text = if (isDrill) "W.E." else "3rd Oral/Pr."

            b.etSubjectName.setText(item.name)
            b.etFullMarks.setText(item.computeFullMarks().toString())
            b.etPassMarks.setText(item.passMarks.toString())

            b.cbTerm1.isChecked = item.hasTerm1
            b.cbTerm2.isChecked = item.hasTerm2
            b.cbTerm3Written.isChecked = item.hasTerm3Written
            b.cbTerm3Oral.isChecked = item.hasTerm3Oral

            b.etMaxTerm1.setText(item.maxTerm1.toString())
            b.etMaxTerm2.setText(item.maxTerm2.toString())
            b.etMaxTerm3Written.setText(item.maxTerm3Written.toString())
            b.etMaxTerm3Oral.setText(item.maxTerm3Oral.toString())

            b.etMaxTerm1.isEnabled = item.hasTerm1
            b.etMaxTerm2.isEnabled = item.hasTerm2
            b.etMaxTerm3Written.isEnabled = item.hasTerm3Written
            b.etMaxTerm3Oral.isEnabled = item.hasTerm3Oral

            b.etFullMarks.isFocusable = false
            b.etFullMarks.isFocusableInTouchMode = false
            b.etFullMarks.isClickable = false

            fun recalc(updatePassTo40Pct: Boolean) {
                item.fullMarks = item.computeFullMarks()
                b.etFullMarks.setText(item.fullMarks.toString())
                if (updatePassTo40Pct) {
                    item.passMarks = (item.fullMarks * 0.40).roundToInt()
                    val passStr = item.passMarks.toString()
                    if (b.etPassMarks.text?.toString() != passStr) {
                        b.etPassMarks.setText(passStr)
                    }
                }
                onTotalsChanged()
            }

            watch(holder, b.etSubjectName) {
                item.name = it
                val drillNow = it.lowercase().contains("drill") || it.lowercase().contains("work")
                item.term3WrittenLabel = if (drillNow) "Drill" else "Written"
                item.term3OralLabel = if (drillNow) "W.E." else "Oral/Practical"
                b.cbTerm3Written.text = if (drillNow) "Drill" else "3rd Written"
                b.cbTerm3Oral.text = if (drillNow) "W.E." else "3rd Oral/Pr."
            }

            watch(holder, b.etPassMarks) {
                item.passMarks = it.toIntOrNull() ?: 0
                onTotalsChanged()
            }

            watch(holder, b.etMaxTerm1) {
                item.maxTerm1 = it.toIntOrNull() ?: 0
                recalc(true)
            }
            watch(holder, b.etMaxTerm2) {
                item.maxTerm2 = it.toIntOrNull() ?: 0
                recalc(true)
            }
            watch(holder, b.etMaxTerm3Written) {
                item.maxTerm3Written = it.toIntOrNull() ?: 0
                recalc(true)
            }
            watch(holder, b.etMaxTerm3Oral) {
                item.maxTerm3Oral = it.toIntOrNull() ?: 0
                recalc(true)
            }

            b.cbTerm1.setOnCheckedChangeListener { _, checked ->
                item.hasTerm1 = checked
                b.etMaxTerm1.isEnabled = checked
                if (checked && item.maxTerm1 == 0) {
                    item.maxTerm1 = 20
                    b.etMaxTerm1.setText("20")
                }
                recalc(true)
            }
            b.cbTerm2.setOnCheckedChangeListener { _, checked ->
                item.hasTerm2 = checked
                b.etMaxTerm2.isEnabled = checked
                if (checked && item.maxTerm2 == 0) {
                    item.maxTerm2 = 30
                    b.etMaxTerm2.setText("30")
                }
                recalc(true)
            }
            b.cbTerm3Written.setOnCheckedChangeListener { _, checked ->
                item.hasTerm3Written = checked
                b.etMaxTerm3Written.isEnabled = checked
                if (checked && item.maxTerm3Written == 0) {
                    item.maxTerm3Written = 40
                    b.etMaxTerm3Written.setText("40")
                }
                recalc(true)
            }
            b.cbTerm3Oral.setOnCheckedChangeListener { _, checked ->
                item.hasTerm3Oral = checked
                b.etMaxTerm3Oral.isEnabled = checked
                if (checked && item.maxTerm3Oral == 0) {
                    item.maxTerm3Oral = 10
                    b.etMaxTerm3Oral.setText("10")
                }
                recalc(true)
            }

            b.btnDeleteSubject.setOnClickListener {
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    list.removeAt(pos)
                    notifyItemRemoved(pos)
                    onTotalsChanged()
                }
            }
        }

        override fun getItemCount() = list.size
    }
}
