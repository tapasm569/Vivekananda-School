package com.vidyamandir.schoolmanager.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vidyamandir.schoolmanager.MainActivity
import com.vidyamandir.schoolmanager.R
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Teacher
import com.vidyamandir.schoolmanager.databinding.ActivityLoginBinding
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.PasswordHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var db: AppDatabase
    private var loginAsTeacher = false

    companion object {
        private const val SCHOOL_CODE = "VV001"
        const val DEFAULT_ADMIN_PASSWORD = "India360@"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (RoleGuard.isAdmin(this) || RoleGuard.isTeacher(this)) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        FirebaseSyncManager.init(this)

        binding.chipGroupLoginRole.setOnCheckedStateChangeListener { _, checkedIds ->
            loginAsTeacher = (checkedIds.firstOrNull() == R.id.chipRoleTeacher)
            binding.tilAccountId.visibility = if (loginAsTeacher) View.VISIBLE else View.GONE
            binding.tilAccountId.error = null
            binding.tilPassword.error = null
        }

        binding.btnLogin.setOnClickListener {
            authenticate()
        }
    }

    private fun checkAdminPassword(inputPassword: String): Boolean {
        val stored = getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            .getString("admin_password", DEFAULT_ADMIN_PASSWORD)
        return PasswordHelper.matches(inputPassword, stored)
    }

    private suspend fun findMatchingTeacher(accountId: String, inputPassword: String): Teacher? {
        val cleanId = accountId.trim()
        val idDigits = cleanId.filter { it.isDigit() }
        return db.schoolDao().getAllTeachers().first().firstOrNull { teacher ->
            val phoneDigits = teacher.phone.filter { it.isDigit() }
            val matchesPhone = idDigits.length >= 6 && (
                phoneDigits == idDigits ||
                    phoneDigits.endsWith(idDigits) ||
                    (idDigits.endsWith(phoneDigits) && phoneDigits.length >= 6)
                )
            val matchesName = teacher.name.trim().equals(cleanId, ignoreCase = true)
            (matchesPhone || matchesName) && PasswordHelper.matches(inputPassword, teacher.password)
        }
    }

    private fun completeAdminLogin() {
        RoleGuard.saveAdminSession(this)
        Toast.makeText(this, "Logged in as Administrator", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun completeTeacherLogin(teacher: Teacher) {
        RoleGuard.saveTeacherSession(this, teacher)
        Toast.makeText(this, "Welcome Teacher ${teacher.name}!", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun authenticate() {
        val inputCode = binding.etSchoolCode.text?.toString()?.trim() ?: ""
        val inputAccountId = binding.etAccountId.text?.toString()?.trim() ?: ""
        val inputPassword = binding.etPassword.text?.toString()?.trim() ?: ""

        if (!inputCode.equals(SCHOOL_CODE, ignoreCase = true)) {
            binding.tilSchoolCode.error = "Invalid School Code (Must be VV001)"
            return
        }
        binding.tilSchoolCode.error = null

        if (loginAsTeacher && inputAccountId.isEmpty()) {
            binding.tilAccountId.error = "Enter your registered phone number or name"
            return
        }
        binding.tilAccountId.error = null

        if (inputPassword.isEmpty()) {
            binding.tilPassword.error = "Please enter password"
            return
        }
        binding.tilPassword.error = null
        binding.btnLogin.isEnabled = false
        binding.btnLogin.text = "Signing In..."

        lifecycleScope.launch {
            try {
                if (!FirebaseSyncManager.isCloudProfileSynced(this@LoginActivity)) {
                    val synced = FirebaseSyncManager.refreshAuthData(this@LoginActivity)
                    if (!synced) {
                        Toast.makeText(
                            this@LoginActivity,
                            "Internet connection required on first login to verify school credentials.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                }

                if (!loginAsTeacher) {
                    if (checkAdminPassword(inputPassword)) {
                        completeAdminLogin()
                        return@launch
                    }
                    FirebaseSyncManager.refreshAuthData(this@LoginActivity)
                    if (checkAdminPassword(inputPassword)) {
                        completeAdminLogin()
                        return@launch
                    }
                    binding.tilPassword.error = "Incorrect Admin Password"
                    Toast.makeText(this@LoginActivity, "Admin Authentication Failed", Toast.LENGTH_SHORT).show()
                } else {
                    val localTeacher = withContext(Dispatchers.IO) {
                        findMatchingTeacher(inputAccountId, inputPassword)
                    }
                    if (localTeacher != null) {
                        completeTeacherLogin(localTeacher)
                        return@launch
                    }
                    FirebaseSyncManager.refreshAuthData(this@LoginActivity)
                    val syncedTeacher = withContext(Dispatchers.IO) {
                        findMatchingTeacher(inputAccountId, inputPassword)
                    }
                    if (syncedTeacher != null) {
                        completeTeacherLogin(syncedTeacher)
                        return@launch
                    }
                    binding.tilPassword.error = "Invalid Teacher phone/name or password"
                    Toast.makeText(this@LoginActivity, "Teacher Authentication Failed", Toast.LENGTH_SHORT).show()
                }
            } finally {
                binding.btnLogin.isEnabled = true
                binding.btnLogin.text = "Sign In"
            }
        }
    }
}
