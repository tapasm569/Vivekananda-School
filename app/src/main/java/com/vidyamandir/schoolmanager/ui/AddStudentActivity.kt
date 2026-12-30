package com.vidyamandir.schoolmanager.ui

import com.vidyamandir.schoolmanager.util.RoleGuard

import android.net.Uri
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.databinding.ActivityAddStudentBinding
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.IdGenerator
import com.vidyamandir.schoolmanager.util.ImageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

data class ClassUnitOption(
    val className: String,
    val section: String,
    val fee: Double
) {
    val displayText: String
        get() = if (section.isNotBlank()) "$className (Sec $section)" else className
}

class AddStudentActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAddStudentBinding
    private lateinit var db: AppDatabase
    private var base64PhotoData: String? = null
    private val classUnitOptions = mutableListOf<ClassUnitOption>()

    private val monthNames = listOf(
        "January", "February", "March", "April",
        "May", "June", "July", "August",
        "September", "October", "November", "December"
    )
    private var selectedAdmissionYear = Calendar.getInstance().get(Calendar.YEAR)
    private var selectedAdmissionMonth = Calendar.getInstance().get(Calendar.MONTH) + 1

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            val base64 = ImageHelper.convertUriToBase64(this, it)
            if (base64 != null) {
                base64PhotoData = base64
                ImageHelper.loadProfilePhoto(base64, binding.ivStudentPhoto, android.R.drawable.ic_menu_camera)
                Toast.makeText(this, "Profile photo ready", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Could not process photo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_STUDENTS)) return
        binding = ActivityAddStudentBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.toolbar.setNavigationOnClickListener { finish() }

        setupSessionPickers()
        loadClasses()

        binding.ivStudentPhoto.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        binding.btnUploadPhoto.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        binding.btnSaveStudent.setOnClickListener {
            saveStudent()
        }
    }

    private fun setupSessionPickers() {
        val cal = Calendar.getInstance()
        val currentYear = cal.get(Calendar.YEAR)
        val currentMonth = cal.get(Calendar.MONTH) + 1

        val years = listOf(currentYear, currentYear + 1)
        val yearLabels = years.map { it.toString() }

        binding.actvAdmissionYear.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, yearLabels)
        )
        binding.actvAdmissionMonth.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, monthNames)
        )

        selectedAdmissionYear = currentYear
        selectedAdmissionMonth = currentMonth
        binding.actvAdmissionYear.setText(selectedAdmissionYear.toString(), false)
        binding.actvAdmissionMonth.setText(monthNames[selectedAdmissionMonth - 1], false)

        binding.actvAdmissionYear.setOnItemClickListener { _, _, position, _ ->
            selectedAdmissionYear = years[position]
            if (selectedAdmissionYear > currentYear) {
                selectedAdmissionMonth = 1
                binding.actvAdmissionMonth.setText(monthNames[0], false)
            } else {
                selectedAdmissionMonth = currentMonth
                binding.actvAdmissionMonth.setText(monthNames[currentMonth - 1], false)
            }
        }

        binding.actvAdmissionMonth.setOnItemClickListener { _, _, position, _ ->
            selectedAdmissionMonth = position + 1
        }
    }

    private fun loadClasses() {
        lifecycleScope.launch(Dispatchers.IO) {
            val classes = db.schoolDao().getAllClasses().first()
            classUnitOptions.clear()

            for (cls in classes) {
                for (unit in cls.getDisplayUnits()) {
                    classUnitOptions.add(ClassUnitOption(unit.first, unit.second, cls.monthlyFee))
                }
            }

            withContext(Dispatchers.Main) {
                if (classUnitOptions.isNotEmpty()) {
                    val names = classUnitOptions.map { it.displayText }
                    val adapter = ArrayAdapter(this@AddStudentActivity, android.R.layout.simple_dropdown_item_1line, names)
                    binding.actvClass.setAdapter(adapter)
                    binding.actvClass.setText(names[0], false)
                } else {
                    Toast.makeText(this@AddStudentActivity, "Please add a class first in 'CLASS' menu.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun saveStudent() {
        val selectedText = binding.actvClass.text?.toString()?.trim() ?: ""
        val matchedUnit = classUnitOptions.firstOrNull { it.displayText.equals(selectedText, ignoreCase = true) }

        if (matchedUnit == null) {
            Toast.makeText(this, "Please select a valid Class", Toast.LENGTH_SHORT).show()
            return
        }

        val name = binding.etStudentName.text?.toString()?.trim() ?: ""
        val rollStr = binding.etRollNo.text?.toString()?.trim().orEmpty()
        val father = binding.etFatherName.text?.toString()?.trim() ?: ""
        val mother = binding.etMotherName.text?.toString()?.trim() ?: ""
        val phone = binding.etContactPhone.text?.toString()?.trim() ?: ""
        val address = binding.etAddress.text?.toString()?.trim() ?: ""

        if (name.isEmpty() || phone.isEmpty()) {
            Toast.makeText(this, "Please enter Student Name and Contact Number", Toast.LENGTH_SHORT).show()
            return
        }

        val rollNo = rollStr.toIntOrNull()
        if (rollNo == null || rollNo <= 0) {
            Toast.makeText(this, "Please enter a valid Roll Number (1 or higher)", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val existingStudents = db.schoolDao().getAllActiveStudents().first()
            val duplicateRoll = existingStudents.any {
                it.className.equals(matchedUnit.className, ignoreCase = true) &&
                    it.section.equals(matchedUnit.section, ignoreCase = true) &&
                    it.rollNo == rollNo
            }
            if (duplicateRoll) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@AddStudentActivity,
                        "Roll No. $rollNo is already assigned to an active student in ${matchedUnit.displayText}",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@launch
            }

            val stamp = java.text.SimpleDateFormat("yyMMdd", java.util.Locale.US).format(java.util.Date())
            val suffix = (1000..9999).random()
            val admissionNo = "VV-$stamp-$suffix"

            val student = Student(
                id = IdGenerator.nextId(this@AddStudentActivity),
                admissionNo = admissionNo,
                fullName = name,
                className = matchedUnit.className,
                section = matchedUnit.section,
                rollNo = rollNo,
                fatherName = father,
                motherName = mother,
                parentPhone = phone,
                address = address,
                photoUri = base64PhotoData,
                admissionMonth = selectedAdmissionMonth,
                admissionYear = selectedAdmissionYear,
                monthlyFee = matchedUnit.fee,
                feeHistory = FeeCalculator.initialFeeHistory(selectedAdmissionYear, selectedAdmissionMonth, matchedUnit.fee),
                updatedAt = System.currentTimeMillis()
            )

            val insertedId = db.schoolDao().insertStudent(student)
            val savedStudent = student.copy(id = insertedId)
            FirebaseSyncManager.syncStudent(savedStudent)

            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@AddStudentActivity,
                    "Enrolled for Session $selectedAdmissionYear (${monthNames[selectedAdmissionMonth - 1]}) & synced!",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }
    }
}
