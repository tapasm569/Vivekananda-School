package com.vidyamandir.schoolmanager.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vidyamandir.schoolmanager.databinding.ActivityTeacherPortalBinding
import com.vidyamandir.schoolmanager.util.AppUpdateChecker
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.RoleGuard

class TeacherPortalActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTeacherPortalBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!RoleGuard.isTeacher(this) && !RoleGuard.isAdmin(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        FirebaseSyncManager.init(this)

        binding = ActivityTeacherPortalBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val teacherName = RoleGuard.getTeacherName(this)
        binding.tvTeacherWelcome.text = "Welcome, $teacherName"
        binding.btnTeacherCheckUpdate.text =
            "Check for App Update (v${AppUpdateChecker.getCurrentVersionName(this)})"

        binding.cardEnterMarks.setOnClickListener {
            startActivity(Intent(this, ResultPublishActivity::class.java))
        }
        binding.btnOpenMarksEntry.setOnClickListener {
            startActivity(Intent(this, ResultPublishActivity::class.java))
        }
        binding.btnTeacherCheckUpdate.setOnClickListener {
            AppUpdateChecker.checkForUpdate(this, lifecycleScope, showUpToDateToast = true)
        }
        binding.btnTeacherLogout.setOnClickListener {
            getSharedPreferences(RoleGuard.PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().apply()
            startActivity(
                Intent(this, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
            )
            finish()
        }

        AppUpdateChecker.checkForUpdate(this, lifecycleScope, showUpToDateToast = false)
    }
}
