package com.vidyamandir.schoolmanager.ui

import com.vidyamandir.schoolmanager.util.RoleGuard

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.SchoolClass
import com.vidyamandir.schoolmanager.databinding.ActivityClassManagementBinding
import com.vidyamandir.schoolmanager.databinding.ItemMonthFeeBinding
import com.vidyamandir.schoolmanager.domain.GradeCalculator
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.IdGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ClassManagementActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClassManagementBinding
    private lateinit var db: AppDatabase
    private var editingClassId: Long? = null
    private var classList: List<SchoolClass> = emptyList()
    private val subjectChips = mutableListOf<Pair<String, Chip>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_CLASSES)) return
        binding = ActivityClassManagementBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.rvClasses.layoutManager = LinearLayoutManager(this)

        binding.cbDivideSection.setOnCheckedChangeListener { _, checked ->
            binding.tilSections.visibility = if (checked) View.VISIBLE else View.GONE
        }

        setupSubjectSuggestionChips()
        binding.btnAddClass.setOnClickListener { saveClass() }
        binding.btnCancelEdit.setOnClickListener { clearForm() }
        observeClasses()
    }

    private fun parseSubjectsField(): MutableList<String> {
        return binding.etClassSubjects.text?.toString()
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.distinctBy { it.lowercase() }
            ?.toMutableList() ?: mutableListOf()
    }

    private fun writeSubjectsField(list: List<String>) {
        binding.etClassSubjects.setText(list.joinToString(", "))
        syncChipsFromField()
    }

    private fun syncChipsFromField() {
        val selectedLower = parseSubjectsField().map { it.lowercase() }.toSet()
        subjectChips.forEach { (name, chip) ->
            chip.isChecked = name.lowercase() in selectedLower
        }
    }

    private fun setupSubjectSuggestionChips() {
        val group = binding.chipGroupClassSubjectSuggestions
        group.removeAllViews()
        subjectChips.clear()

        val allChip = Chip(this).apply {
            text = "+ All 11"
            isCheckable = false
            textSize = 11f
            setOnClickListener {
                val current = parseSubjectsField()
                val existingLower = current.map { it.lowercase() }.toMutableSet()
                GradeCalculator.STANDARD_SCHOOL_SUBJECTS.forEach { sub ->
                    if (sub.lowercase() !in existingLower) {
                        current.add(sub)
                        existingLower.add(sub.lowercase())
                    }
                }
                writeSubjectsField(current)
            }
        }
        group.addView(allChip)

        GradeCalculator.STANDARD_SCHOOL_SUBJECTS.forEach { subjectName ->
            val chip = Chip(this).apply {
                text = subjectName
                isCheckable = true
                textSize = 11f
                setOnClickListener {
                    val current = parseSubjectsField()
                    val existingIdx = current.indexOfFirst { it.equals(subjectName, ignoreCase = true) }
                    if (existingIdx >= 0) {
                        current.removeAt(existingIdx)
                    } else {
                        current.add(subjectName)
                    }
                    writeSubjectsField(current)
                }
            }
            subjectChips.add(subjectName to chip)
            group.addView(chip)
        }
    }

    private fun saveClass() {
        val name = binding.etClassName.text?.toString()?.trim().orEmpty()
        val fee = binding.etMonthlyFee.text?.toString()?.trim()?.toDoubleOrNull()
        val hasSections = binding.cbDivideSection.isChecked
        val sections = if (hasSections) {
            binding.etSections.text?.toString()?.trim().orEmpty()
        } else ""

        val subjects = parseSubjectsField().joinToString(", ")

        if (name.isBlank() || fee == null || !fee.isFinite() || fee < 0) {
            Toast.makeText(this, "Enter a valid class name and monthly fee", Toast.LENGTH_SHORT).show()
            return
        }

        if (hasSections && sections.isBlank()) {
            Toast.makeText(this, "Please enter section names", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            try {
                val existing = withContext(Dispatchers.IO) {
                    db.schoolDao().getClassByName(name)
                }

                if (existing != null && existing.id != editingClassId) {
                    Toast.makeText(
                        this@ClassManagementActivity,
                        "This class name already exists", Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                val isEdit = editingClassId != null
                val oldClassObj = if (isEdit) classList.firstOrNull { it.id == editingClassId } else null
                val oldClassName = oldClassObj?.className
                val oldClassFee = oldClassObj?.monthlyFee
                val schoolClass = SchoolClass(
                    id = editingClassId ?: IdGenerator.nextId(this@ClassManagementActivity),
                    className = name,
                    monthlyFee = fee,
                    hasSections = hasSections,
                    sections = sections,
                    subjects = subjects,
                    updatedAt = System.currentTimeMillis()
                )

                val renamedStudents = mutableListOf<com.vidyamandir.schoolmanager.data.Student>()
                val renamedExams = mutableListOf<com.vidyamandir.schoolmanager.data.ExamDefinition>()
                val savedClass = withContext(Dispatchers.IO) {
                    val dao = db.schoolDao()
                    if (!isEdit) {
                        val newId = dao.insertClass(schoolClass)
                        schoolClass.copy(id = newId)
                    } else {
                        dao.updateClass(schoolClass)
                        if (!oldClassName.isNullOrBlank() && oldClassName != name) {
                            dao.updateStudentsClassName(oldClassName, name)
                            renamedStudents.addAll(dao.getStudentsByClassName(name))
                            dao.getAllExamsList().forEach { ex ->
                                val newTarget = when {
                                    ex.targetClass == oldClassName -> name
                                    ex.targetClass.startsWith("$oldClassName (Sec ") ->
                                        ex.targetClass.replaceFirst(oldClassName, name)
                                    else -> null
                                }
                                if (newTarget != null) {
                                    val updatedEx = ex.copy(targetClass = newTarget)
                                    dao.updateExam(updatedEx)
                                    renamedExams.add(updatedEx)
                                }
                            }
                        }
                        schoolClass
                    }
                }
                FirebaseSyncManager.syncClass(savedClass)
                renamedStudents.forEach { FirebaseSyncManager.syncStudent(it) }
                renamedExams.forEach { FirebaseSyncManager.syncExam(it) }

                clearForm()
                Toast.makeText(
                    this@ClassManagementActivity,
                    if (isEdit) "Class updated successfully" else "Class registered successfully",
                    Toast.LENGTH_SHORT
                ).show()

                if (isEdit && oldClassFee != null && kotlin.math.abs(oldClassFee - fee) > 0.01) {
                    promptCascadeClassFeeUpdate(name, oldClassFee, fee)
                }

            } catch (e: Exception) {
                Toast.makeText(
                    this@ClassManagementActivity,
                    "Error: ${e.message}", Toast.LENGTH_LONG
                ).show()
            }
        }
    }


    private fun promptCascadeClassFeeUpdate(className: String, oldFee: Double, newFee: Double) {
        lifecycleScope.launch {
            val studentsInClass = withContext(Dispatchers.IO) {
                db.schoolDao().getStudentsByClassName(className).filter { it.isActive }
            }
            if (studentsInClass.isEmpty()) return@launch

            val monthNames = arrayOf(
                "January", "February", "March", "April", "May", "June",
                "July", "August", "September", "October", "November", "December"
            )
            val cal = java.util.Calendar.getInstance()
            val curYear = cal.get(java.util.Calendar.YEAR)
            val curMonth = cal.get(java.util.Calendar.MONTH) + 1

            val periodChoices = mutableListOf<Pair<Int, Int>>()
            val periodLabels = mutableListOf<String>()
            for (y in curYear..(curYear + 1)) {
                for (m in 1..12) {
                    periodChoices.add(y to m)
                    periodLabels.add("${monthNames[m - 1]} $y")
                }
            }
            val defaultIdx = periodChoices.indexOfFirst { it.first == curYear && it.second == curMonth }.coerceAtLeast(0)

            val spinner = android.widget.Spinner(this@ClassManagementActivity).apply {
                adapter = android.widget.ArrayAdapter(
                    this@ClassManagementActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    periodLabels
                )
                setSelection(defaultIdx)
            }
            val container = android.widget.LinearLayout(this@ClassManagementActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(48, 16, 48, 8)
                addView(android.widget.TextView(this@ClassManagementActivity).apply {
                    text = "Effective starting month (earlier paid AND unpaid months keep the old ₹$oldFee rate):"
                    textSize = 12.5f
                    setPadding(0, 0, 0, 10)
                })
                addView(spinner)
            }

            AlertDialog.Builder(this@ClassManagementActivity)
                .setTitle("Update Existing Students' Fee?")
                .setMessage(
                    "Monthly fee for $className changed from ₹$oldFee to ₹$newFee.\n" +
                        "Apply ₹$newFee/month to all ${studentsInClass.size} active student(s) in $className?"
                )
                .setView(container)
                .setNegativeButton("Class Only", null)
                .setPositiveButton("Update All Students") { _, _ ->
                    val (effYear, effMonth) = periodChoices.getOrNull(spinner.selectedItemPosition)
                        ?: (curYear to curMonth)
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            val dao = db.schoolDao()
                            studentsInClass.forEach { st ->
                                if (newFee > st.monthlyFee + 0.01) {
                                    val payments = dao.getAllStudentPayments(st.id).first()
                                    val locked = FeeCalculator.lockPaidMonthsBeforeFeeRaise(st, payments)
                                    if (locked != null) {
                                        dao.recordPayment(locked)
                                        FirebaseSyncManager.syncPayment(locked)
                                    }
                                }
                                val nextHistory = FeeCalculator.appendFeeChange(st, newFee, effYear, effMonth)
                                val updatedSt = st.copy(
                                    monthlyFee = newFee,
                                    feeHistory = nextHistory,
                                    updatedAt = System.currentTimeMillis()
                                )
                                dao.updateStudent(updatedSt)
                                FirebaseSyncManager.syncStudent(updatedSt)
                            }
                        }
                        Toast.makeText(
                            this@ClassManagementActivity,
                            "Updated ${studentsInClass.size} student(s) to ₹$newFee/month from ${monthNames[effMonth - 1]} $effYear!",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .show()
        }
    }

    private fun editClass(cls: SchoolClass) {
        editingClassId = cls.id
        binding.etClassName.setText(cls.className)
        binding.etMonthlyFee.setText(cls.monthlyFee.toString())
        binding.cbDivideSection.isChecked = cls.hasSections
        binding.etSections.setText(cls.sections)
        binding.etClassSubjects.setText(cls.subjects)
        syncChipsFromField()
        binding.btnAddClass.text = "Update Class"
        binding.btnCancelEdit.visibility = View.VISIBLE
        binding.scrollViewClasses.smoothScrollTo(0, 0)
        binding.etClassName.requestFocus()
    }

    private fun confirmDeleteClass(cls: SchoolClass) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${cls.className}?")
            .setMessage("This will remove ${cls.className} from your class list. Existing students and fee records will remain untouched. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            db.schoolDao().deleteClass(cls)
                        }
                        FirebaseSyncManager.deleteClass(cls.id)
                        if (editingClassId == cls.id) clearForm()
                        Toast.makeText(this@ClassManagementActivity, "${cls.className} deleted", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@ClassManagementActivity, "Delete failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    private fun clearForm() {
        editingClassId = null
        binding.etClassName.text?.clear()
        binding.etMonthlyFee.text?.clear()
        binding.etSections.text?.clear()
        binding.etClassSubjects.text?.clear()
        binding.cbDivideSection.isChecked = false
        syncChipsFromField()
        binding.btnAddClass.text = "Save & Register Class"
        binding.btnCancelEdit.visibility = View.GONE
    }

    private fun observeClasses() {
        lifecycleScope.launch {
            db.schoolDao().getAllClasses().collect { list ->
                classList = list
                binding.tvSavedClassesHeader.text = "Saved Classes (${list.size})"
                binding.tvEmptyClasses.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                binding.rvClasses.adapter = ClassAdapter()
            }
        }
    }

    private inner class ClassAdapter :
        RecyclerView.Adapter<ClassAdapter.Holder>() {

        inner class Holder(val b: ItemMonthFeeBinding) :
            RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemMonthFeeBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return Holder(b)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val cls = classList[position]
            val b = holder.b

            b.tvMonthName.text = cls.className

            val subjectList = cls.subjects
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val subInfo = if (subjectList.isNotEmpty()) {
                "${subjectList.size} subjects: ${subjectList.take(4).joinToString(", ")}${if (subjectList.size > 4) "…" else ""}"
            } else {
                "No subjects set"
            }

            if (cls.hasSections && cls.sections.isNotBlank()) {
                val units = cls.getDisplayUnits().joinToString(", ") { "${cls.className} (${it.second})" }
                b.tvFeeBreakdown.text = "Fee: ₹${cls.monthlyFee}/m • $units\n$subInfo"
                b.tvStatusBadge.text = "SEC: ${cls.sections}"
            } else {
                b.tvFeeBreakdown.text = "Fee: ₹${cls.monthlyFee}/m • Single Unit\n$subInfo"
                b.tvStatusBadge.text = "CLASS"
            }

            b.cbSelectMonth.visibility = View.GONE
            b.btnEditClass.visibility = View.VISIBLE
            b.btnDeleteExam.visibility = View.VISIBLE
            b.btnEditClass.setOnClickListener { editClass(cls) }
            b.btnDeleteExam.setOnClickListener { confirmDeleteClass(cls) }
        }

        override fun getItemCount() = classList.size
    }
}
