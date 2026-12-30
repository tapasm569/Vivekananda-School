package com.vidyamandir.schoolmanager.ui

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.ImageHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StudentProfileActivity : AppCompatActivity() {

    private lateinit var db: AppDatabase
    private var student: Student? = null
    private val fields = mutableMapOf<String, EditText>()
    private var editing = false
    private lateinit var editButton: Button
    private lateinit var photo: ImageView
    private lateinit var status: TextView
    private lateinit var classUnitSpinner: Spinner
    private val classUnitPairs = mutableListOf<Pair<String, String>>()

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            val base64 = ImageHelper.convertUriToBase64(this, it)
            if (base64 != null) {
                student?.let { s ->
                    val updated = s.copy(photoUri = base64, updatedAt = System.currentTimeMillis())
                    student = updated
                    ImageHelper.loadProfilePhoto(base64, photo, android.R.drawable.sym_def_app_icon)
                    lifecycleScope.launch(Dispatchers.IO) {
                        db.schoolDao().updateStudent(updated)
                        FirebaseSyncManager.syncStudent(updated)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@StudentProfileActivity, "Photo updated & synced to cloud!", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } else {
                Toast.makeText(this, "Could not process photo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_STUDENTS)) return

        db = AppDatabase.getDatabase(this, lifecycleScope)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 251))
        }

        val toolbar = MaterialToolbar(this).apply {
            title = "Student Profile"
            setTitleTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(22, 58, 105))
            setNavigationIcon(android.R.drawable.ic_media_previous)
            setNavigationOnClickListener { finish() }
        }
        root.addView(toolbar)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        val header = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            cardElevation = dp(3).toFloat()
            setCardBackgroundColor(Color.WHITE)
            setContentPadding(dp(18), dp(18), dp(18), dp(18))
        }

        val headerContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        photo = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(100), dp(100))
            scaleType = ImageView.ScaleType.CENTER_CROP
            isClickable = true
            isFocusable = true
            setOnClickListener {
                pickImageLauncher.launch("image/*")
            }
        }
        headerContent.addView(photo)

        val changePhotoHint = TextView(this).apply {
            text = "Tap photo to change"
            textSize = 11f
            setTextColor(Color.rgb(15, 61, 110))
            setPadding(0, dp(6), 0, dp(4))
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener {
                pickImageLauncher.launch("image/*")
            }
        }
        headerContent.addView(changePhotoHint)

        status = TextView(this).apply {
            text = "STUDENT DETAILS"
            textSize = 18f
            setTextColor(Color.rgb(22, 58, 105))
            setPadding(0, dp(8), 0, dp(4))
            gravity = Gravity.CENTER
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        headerContent.addView(status)
        header.addView(headerContent)
        content.addView(header)

        val detailsCard = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = dp(2).toFloat()
            setCardBackgroundColor(Color.WHITE)
            setContentPadding(dp(16), dp(12), dp(16), dp(16))
        }

        val detailLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun addField(key: String, label: String, inputType: Int = InputType.TYPE_CLASS_TEXT) {
            val title = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(Color.rgb(100, 116, 139))
                setPadding(0, dp(10), 0, dp(3))
            }
            detailLayout.addView(title)

            val input = EditText(this).apply {
                textSize = 15f
                setTextColor(Color.rgb(30, 41, 59))
                setSingleLine(key != "address")
                this.inputType = inputType
                isEnabled = false
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setBackgroundColor(Color.rgb(245, 247, 251))
            }
            fields[key] = input
            detailLayout.addView(input, LinearLayout.LayoutParams(-1, -2))
        }

        addField("admissionNo", "Admission Number")
        addField("name", "Student Name")

        detailLayout.addView(TextView(this).apply {
            text = "Class & Section"
            textSize = 12f
            setTextColor(Color.rgb(100, 116, 139))
            setPadding(0, dp(10), 0, dp(3))
        })
        classUnitSpinner = Spinner(this).apply {
            isEnabled = false
            setBackgroundColor(Color.rgb(245, 247, 251))
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        detailLayout.addView(classUnitSpinner, LinearLayout.LayoutParams(-1, dp(46)))

        addField("roll", "Roll Number", InputType.TYPE_CLASS_NUMBER)
        addField("father", "Father's Name")
        addField("mother", "Mother's Name")
        addField("phone", "Parent Phone", InputType.TYPE_CLASS_PHONE)
        addField("address", "Address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        addField("fee", "Monthly Fee", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        addField("year", "Academic Session (Year)", InputType.TYPE_CLASS_NUMBER)
        addField("month", "Admission Month (1-12)", InputType.TYPE_CLASS_NUMBER)

        detailsCard.addView(detailLayout)
        content.addView(detailsCard, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(14)
        })

        editButton = Button(this).apply {
            text = "Update Student Details"
            setOnClickListener {
                if (editing) saveChanges() else setEditing(true)
            }
        }
        content.addView(editButton, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(16)
        })

        val receiptButton = Button(this).apply {
            text = "View Payment Receipts"
            setOnClickListener {
                student?.let {
                    startActivity(android.content.Intent(
                        this@StudentProfileActivity,
                        StudentReceiptHistoryActivity::class.java
                    ).putExtra("STUDENT_ID", it.id))
                }
            }
        }
        content.addView(receiptButton)

        val removeButton = Button(this).apply {
            text = "Remove / Deactivate Student"
            setTextColor(Color.rgb(220, 38, 38))
            setOnClickListener { confirmDeactivateStudent() }
        }
        content.addView(removeButton, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        })

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        loadStudent()
    }

    private fun loadStudent() {
        val id = intent.getLongExtra("STUDENT_ID", -1L)
        lifecycleScope.launch {
            val (result, classes) = withContext(Dispatchers.IO) {
                Pair(
                    db.schoolDao().getStudentById(id),
                    db.schoolDao().getAllClasses().first()
                )
            }

            if (result == null) {
                Toast.makeText(
                    this@StudentProfileActivity,
                    "Student record not found", Toast.LENGTH_LONG
                ).show()
                finish()
                return@launch
            }

            student = result
            ImageHelper.loadProfilePhoto(
                result.photoUri, photo, android.R.drawable.sym_def_app_icon
            )

            classUnitPairs.clear()
            classes.forEach { cls ->
                cls.getDisplayUnits().forEach { unit ->
                    classUnitPairs.add(unit)
                }
            }
            val currentPair = Pair(result.className, result.section)
            if (classUnitPairs.none { it.first.equals(currentPair.first, true) && it.second.equals(currentPair.second, true) }) {
                classUnitPairs.add(0, currentPair)
            }
            val labels = classUnitPairs.map { (cls, sec) ->
                if (sec.isNotBlank()) "$cls (Sec $sec)" else cls
            }
            val spinnerAdapter = ArrayAdapter(
                this@StudentProfileActivity,
                android.R.layout.simple_spinner_dropdown_item,
                labels
            )
            classUnitSpinner.adapter = spinnerAdapter
            val matchedIndex = classUnitPairs.indexOfFirst {
                it.first.equals(currentPair.first, true) && it.second.equals(currentPair.second, true)
            }.coerceAtLeast(0)
            classUnitSpinner.setSelection(matchedIndex)

            fields["admissionNo"]?.setText(result.admissionNo)
            fields["name"]?.setText(result.fullName)
            fields["roll"]?.setText(result.rollNo.toString())
            fields["father"]?.setText(result.fatherName)
            fields["mother"]?.setText(result.motherName)
            fields["phone"]?.setText(result.parentPhone)
            fields["address"]?.setText(result.address)
            fields["fee"]?.setText(result.monthlyFee.toString())
            fields["year"]?.setText(result.admissionYear.toString())
            fields["month"]?.setText(result.admissionMonth.toString())
        }
    }

    private fun setEditing(enabled: Boolean) {
        editing = enabled
        classUnitSpinner.isEnabled = enabled
        classUnitSpinner.setBackgroundColor(
            if (enabled) Color.rgb(239, 246, 255)
            else Color.rgb(245, 247, 251)
        )
        fields.forEach { (key, field) ->
            field.isEnabled = enabled && key != "admissionNo"
            field.setBackgroundColor(
                if (field.isEnabled) Color.rgb(239, 246, 255)
                else Color.rgb(245, 247, 251)
            )
        }
        editButton.text = if (enabled) "Save Changes" else "Update Student Details"
        status.text = if (enabled) "EDIT STUDENT DETAILS" else "STUDENT DETAILS"
    }

    private fun saveChanges() {
        val old = student ?: return

        fun value(key: String) = fields[key]?.text?.toString()?.trim().orEmpty()

        val name = value("name")
        val phone = value("phone")
        val fee = value("fee").toDoubleOrNull()
        val roll = value("roll").toIntOrNull()
        val year = value("year").toIntOrNull() ?: old.admissionYear
        val month = value("month").toIntOrNull()

        if (name.isBlank() || phone.isBlank() || fee == null ||
            fee < 0 || roll == null || roll <= 0 || month == null || month !in 1..12
        ) {
            Toast.makeText(this, "Please check the entered details", Toast.LENGTH_LONG).show()
            return
        }

        val selectedUnit = classUnitPairs.getOrNull(classUnitSpinner.selectedItemPosition)
            ?: Pair(old.className, old.section)

        val nowCal = java.util.Calendar.getInstance()
        val curYear = nowCal.get(java.util.Calendar.YEAR)
        val curMonth = nowCal.get(java.util.Calendar.MONTH) + 1
        val effYear = if (year > curYear) year else curYear
        val effMonth = if (year > curYear) month else curMonth
        val newFeeHistory = if (kotlin.math.abs(fee - old.monthlyFee) > 0.01) {
            FeeCalculator.appendFeeChange(old, fee, effYear, effMonth)
        } else {
            old.feeHistory.ifBlank { FeeCalculator.initialFeeHistory(year, month, fee) }
        }

        val updated = old.copy(
            fullName = name,
            className = selectedUnit.first,
            section = selectedUnit.second,
            rollNo = roll,
            fatherName = value("father"),
            motherName = value("mother"),
            parentPhone = phone,
            address = value("address"),
            monthlyFee = fee,
            feeHistory = newFeeHistory,
            admissionYear = year,
            admissionMonth = month,
            updatedAt = System.currentTimeMillis()
        )

        lifecycleScope.launch {
            try {
                val duplicate = withContext(Dispatchers.IO) {
                    db.schoolDao().getAllActiveStudents().first().any {
                        it.id != old.id &&
                            it.className.equals(updated.className, ignoreCase = true) &&
                            it.section.equals(updated.section, ignoreCase = true) &&
                            it.rollNo == updated.rollNo
                    }
                }
                if (duplicate) {
                    Toast.makeText(
                        this@StudentProfileActivity,
                        "Roll No. ${updated.rollNo} is already used in ${updated.displayClass}",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    val dao = db.schoolDao()
                    if (updated.monthlyFee > old.monthlyFee + 0.01) {
                        val existingPayments = dao.getAllStudentPayments(old.id).first()
                        val locked = FeeCalculator.lockPaidMonthsBeforeFeeRaise(old, existingPayments)
                        if (locked != null) {
                            dao.recordPayment(locked)
                            FirebaseSyncManager.syncPayment(locked)
                        }
                    }
                    dao.updateStudent(updated)
                    FirebaseSyncManager.syncStudent(updated)
                }
                student = updated
                setEditing(false)
                Toast.makeText(
                    this@StudentProfileActivity,
                    "Student details updated & synced to cloud!", Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@StudentProfileActivity,
                    "Update failed: ${e.message}", Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun confirmDeactivateStudent() {
        val s = student ?: return
        AlertDialog.Builder(this)
            .setTitle("Remove ${s.fullName}?")
            .setMessage("This marks ${s.fullName} as inactive and hides them from active lists, fee dues, and exams while keeping past receipts safe. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                lifecycleScope.launch {
                    val inactive = s.copy(isActive = false, updatedAt = System.currentTimeMillis())
                    withContext(Dispatchers.IO) {
                        db.schoolDao().updateStudent(inactive)
                        FirebaseSyncManager.syncStudent(inactive)
                    }
                    Toast.makeText(this@StudentProfileActivity, "${s.fullName} removed", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
            .show()
    }
}
