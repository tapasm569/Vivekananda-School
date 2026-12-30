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
import com.vidyamandir.schoolmanager.databinding.ActivityLoginBinding
import com.vidyamandir.schoolmanager.util.FirebaseAuthManager
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.PasswordHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.launch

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

        if ((RoleGuard.isAdmin(this) || RoleGuard.isTeacher(this)) &&
            FirebaseAuthManager.hasVerifiedCloudSession()
        ) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        } else if (RoleGuard.isAdmin(this) || RoleGuard.isTeacher(this)) {
            RoleGuard.clearSession(this)
            FirebaseAuthManager.signOut()
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        FirebaseSyncManager.init(this)

        binding.tilAccountId.hint = "Teacher Registered Phone Number"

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

    private fun localLegacyAdminPasswordMatches(inputPassword: String): Boolean {
        val stored = getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            .getString("admin_password", DEFAULT_ADMIN_PASSWORD)
        return PasswordHelper.matches(inputPassword, stored)
    }

    private fun authenticate() {
        val inputCode = binding.etSchoolCode.text?.toString()?.trim() ?: ""
        val inputPhone = binding.etAccountId.text?.toString()?.trim() ?: ""
        val inputPassword = binding.etPassword.text?.toString()?.trim() ?: ""

        if (!inputCode.equals(SCHOOL_CODE, ignoreCase = true)) {
            binding.tilSchoolCode.error = "Invalid School Code (Must be VV001)"
            return
        }
        binding.tilSchoolCode.error = null

        if (loginAsTeacher && inputPhone.filter { it.isDigit() }.length < 6) {
            binding.tilAccountId.error = "Enter your registered Teacher phone number"
            return
        }
        binding.tilAccountId.error = null

        if (inputPassword.isEmpty()) {
            binding.tilPassword.error = "Please enter password"
            return
        }
        binding.tilPassword.error = null
        binding.btnLogin.isEnabled = false
        binding.btnLogin.text = "Verifying with Cloud..."

        lifecycleScope.launch {
            try {
                if (!loginAsTeacher) {
                    val outcome = FirebaseAuthManager.signInAdmin(
                        context = this@LoginActivity,
                        password = inputPassword,
                        localLegacyAdminPasswordMatches = localLegacyAdminPasswordMatches(inputPassword)
                    )
                    if (outcome.success) {
                        RoleGuard.saveAdminSession(this@LoginActivity)
                        FirebaseSyncManager.restartListenersForCurrentUser(this@LoginActivity)
                        Toast.makeText(this@LoginActivity, outcome.message, Toast.LENGTH_SHORT).show()
                        startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                        finish()
                    } else {
                        binding.tilPassword.error = outcome.message
                        Toast.makeText(this@LoginActivity, outcome.message, Toast.LENGTH_LONG).show()
                    }
                } else {
                    val outcome = FirebaseAuthManager.signInTeacher(
                        context = this@LoginActivity,
                        phoneInput = inputPhone,
                        password = inputPassword
                    )
                    if (outcome.success) {
                        RoleGuard.updateTeacherPermissionsFromServer(
                            context = this@LoginActivity,
                            teacherId = outcome.teacherId,
                            teacherName = outcome.teacherName,
                            permissionsCsv = outcome.permissionsCsv
                        )
                        FirebaseSyncManager.restartListenersForCurrentUser(this@LoginActivity)
                        Toast.makeText(this@LoginActivity, outcome.message, Toast.LENGTH_SHORT).show()
                        startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                        finish()
                    } else {
                        binding.tilPassword.error = outcome.message
                        Toast.makeText(this@LoginActivity, outcome.message, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                binding.btnLogin.isEnabled = true
                binding.btnLogin.text = "Sign In"
            }
        }
    }
}
