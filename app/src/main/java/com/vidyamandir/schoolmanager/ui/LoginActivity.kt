package com.vidyamandir.schoolmanager.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vidyamandir.schoolmanager.MainActivity
import com.vidyamandir.schoolmanager.data.AppDatabase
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

    companion object {
        private const val SCHOOL_CODE = "VV001"
        private const val DEFAULT_ADMIN_PASSWORD = "India360@"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        when (RoleGuard.getRole(this)) {
            RoleGuard.ROLE_ADMIN -> {
                startActivity(Intent(this, MainActivity::class.java))
                finish()
                return
            }
            RoleGuard.ROLE_TEACHER -> {
                startActivity(Intent(this, TeacherPortalActivity::class.java))
                finish()
                return
            }
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        FirebaseSyncManager.init(this)

        binding.btnLogin.setOnClickListener {
            authenticate()
        }
    }

    private fun checkAdminPassword(inputPassword: String): Boolean {
        val stored = getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            .getString("admin_password", DEFAULT_ADMIN_PASSWORD)
        return PasswordHelper.matches(inputPassword, stored)
    }

    private suspend fun findMatchingTeacher(inputPassword: String) =
        db.schoolDao().getAllTeachers().first().firstOrNull { teacher ->
            PasswordHelper.matches(inputPassword, teacher.password)
        }

    private fun completeAdminLogin() {
        getSharedPreferences(RoleGuard.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(RoleGuard.KEY_ROLE, RoleGuard.ROLE_ADMIN)
            .remove(RoleGuard.KEY_TEACHER_NAME)
            .apply()
        Toast.makeText(this, "Logged in as Administrator", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun completeTeacherLogin(teacherName: String) {
        getSharedPreferences(RoleGuard.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(RoleGuard.KEY_ROLE, RoleGuard.ROLE_TEACHER)
            .putString(RoleGuard.KEY_TEACHER_NAME, teacherName)
            .apply()
        Toast.makeText(this, "Welcome Teacher $teacherName!", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, TeacherPortalActivity::class.java))
        finish()
    }

    private fun authenticate() {
        val inputCode = binding.etSchoolCode.text?.toString()?.trim() ?: ""
        val inputPassword = binding.etPassword.text?.toString()?.trim() ?: ""

        if (!inputCode.equals(SCHOOL_CODE, ignoreCase = true)) {
            binding.tilSchoolCode.error = "Invalid School Code (Must be VV001)"
            return
        }
        binding.tilSchoolCode.error = null

        if (inputPassword.isEmpty()) {
            binding.tilPassword.error = "Please enter password"
            return
        }
        binding.tilPassword.error = null
        binding.btnLogin.isEnabled = false
        binding.btnLogin.text = "Signing In..."

        lifecycleScope.launch {
            try {
                if (checkAdminPassword(inputPassword)) {
                    completeAdminLogin()
                    return@launch
                }

                val localTeacher = withContext(Dispatchers.IO) {
                    findMatchingTeacher(inputPassword)
                }
                if (localTeacher != null) {
                    completeTeacherLogin(localTeacher.name)
                    return@launch
                }

                FirebaseSyncManager.refreshAuthData(this@LoginActivity)

                if (checkAdminPassword(inputPassword)) {
                    completeAdminLogin()
                    return@launch
                }

                val syncedTeacher = withContext(Dispatchers.IO) {
                    findMatchingTeacher(inputPassword)
                }
                if (syncedTeacher != null) {
                    completeTeacherLogin(syncedTeacher.name)
                    return@launch
                }

                binding.tilPassword.error = "Incorrect Password"
                Toast.makeText(this@LoginActivity, "Authentication Failed", Toast.LENGTH_SHORT).show()
            } finally {
                binding.btnLogin.isEnabled = true
                binding.btnLogin.text = "Sign In"
            }
        }
    }
}
