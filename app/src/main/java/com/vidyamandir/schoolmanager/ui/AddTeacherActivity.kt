package com.vidyamandir.schoolmanager.ui

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Teacher
import com.vidyamandir.schoolmanager.databinding.ActivityAddTeacherBinding
import com.vidyamandir.schoolmanager.util.FirebaseAuthManager
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.IdGenerator
import com.vidyamandir.schoolmanager.util.ImageHelper
import com.vidyamandir.schoolmanager.util.PasswordHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AddTeacherActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAddTeacherBinding
    private lateinit var db: AppDatabase
    private var base64PhotoData: String? = null
    private val permissionBoxes = mutableListOf<Pair<String, MaterialCheckBox>>()

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            val base64 = ImageHelper.convertUriToBase64(this, it)
            if (base64 != null) {
                base64PhotoData = base64
                ImageHelper.loadProfilePhoto(base64, binding.ivTeacherPhoto, android.R.drawable.ic_menu_camera)
                Toast.makeText(this, "Profile photo ready", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Could not process photo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requireAdmin(this)) return

        binding = ActivityAddTeacherBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.toolbar.setNavigationOnClickListener { finish() }

        setupPermissionCheckboxes()

        binding.ivTeacherPhoto.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        binding.btnUploadTeacherPhoto.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        binding.btnSaveTeacher.setOnClickListener {
            saveTeacher()
        }
    }

    private fun setupPermissionCheckboxes() {
        binding.llPermissionsContainer.removeAllViews()
        permissionBoxes.clear()

        RoleGuard.ALL_PERMISSIONS.forEach { opt ->
            val cb = MaterialCheckBox(this).apply {
                text = opt.label
                textSize = 13f
                setTextColor(Color.parseColor("#1E293B"))
                isChecked = (opt.key == RoleGuard.PERM_PUBLISH_RESULT)
            }
            permissionBoxes.add(opt.key to cb)
            binding.llPermissionsContainer.addView(cb)
        }

        binding.btnToggleAllPerms.setOnClickListener {
            val allChecked = permissionBoxes.all { it.second.isChecked }
            val nextState = !allChecked
            permissionBoxes.forEach { it.second.isChecked = nextState }
            binding.btnToggleAllPerms.text = if (nextState) "Clear All" else "Select All"
        }
    }

    private fun saveTeacher() {
        val name = binding.etTeacherName.text?.toString()?.trim() ?: ""
        val phone = binding.etTeacherPhone.text?.toString()?.trim() ?: ""
        val password = binding.etTeacherPassword.text?.toString()?.trim() ?: ""

        val normPhone = FirebaseAuthManager.normalizePhoneDigits(phone)
        if (name.isEmpty() || normPhone.length < 6) {
            Toast.makeText(this, "Enter Teacher Name and a valid Phone Number", Toast.LENGTH_SHORT).show()
            return
        }

        if (password.length < FirebaseAuthManager.MIN_CLOUD_PASSWORD_LEN) {
            Toast.makeText(
                this,
                "Password must be at least ${FirebaseAuthManager.MIN_CLOUD_PASSWORD_LEN} characters for Cloud Auth",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val storedAdminPass = getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            .getString("admin_password", LoginActivity.DEFAULT_ADMIN_PASSWORD)
        if (PasswordHelper.matches(password, storedAdminPass)) {
            Toast.makeText(this, "Teacher password cannot match the Admin password.", Toast.LENGTH_LONG).show()
            return
        }

        val selectedPerms = permissionBoxes.filter { it.second.isChecked }.map { it.first }
        if (selectedPerms.isEmpty()) {
            Toast.makeText(this, "Please select at least one allowed option for this teacher", Toast.LENGTH_LONG).show()
            return
        }

        binding.btnSaveTeacher.isEnabled = false
        binding.btnSaveTeacher.text = "Creating Cloud Account..."

        lifecycleScope.launch {
            try {
                val existingTeachers = withContext(Dispatchers.IO) {
                    db.schoolDao().getAllTeachers().first()
                }
                val duplicatePhone = existingTeachers.any {
                    FirebaseAuthManager.normalizePhoneDigits(it.phone) == normPhone
                }
                if (duplicatePhone) {
                    Toast.makeText(
                        this@AddTeacherActivity,
                        "A teacher with phone $phone already exists.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }

                val permsCsv = selectedPerms.joinToString(",")
                val teacherId = IdGenerator.nextId(this@AddTeacherActivity)

                val provisioned = FirebaseAuthManager.provisionTeacherAccount(
                    context = this@AddTeacherActivity,
                    teacherId = teacherId,
                    name = name,
                    phone = phone,
                    plainPassword = password,
                    permissionsCsv = permsCsv,
                    revision = 1
                )

                val now = System.currentTimeMillis()
                val teacher = Teacher(
                    id = teacherId,
                    name = name,
                    phone = phone,
                    password = PasswordHelper.hash(password),
                    photoUri = base64PhotoData,
                    permissions = permsCsv,
                    authUid = provisioned.uid,
                    authEmail = provisioned.email,
                    authRevision = provisioned.revision,
                    updatedAt = now
                )

                withContext(Dispatchers.IO) {
                    val insertedId = db.schoolDao().insertTeacher(teacher)
                    val savedTeacher = teacher.copy(id = insertedId)
                    FirebaseSyncManager.syncTeacher(savedTeacher)
                }

                Toast.makeText(
                    this@AddTeacherActivity,
                    "Teacher registered with Cloud Auth & ${selectedPerms.size} allowed option(s)!",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            } catch (e: Exception) {
                Toast.makeText(
                    this@AddTeacherActivity,
                    "Could not create teacher account: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                binding.btnSaveTeacher.isEnabled = true
                binding.btnSaveTeacher.text = "Save Teacher Account"
            }
        }
    }
}
