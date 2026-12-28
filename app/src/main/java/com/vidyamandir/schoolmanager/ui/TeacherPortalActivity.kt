package com.vidyamandir.schoolmanager.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.vidyamandir.schoolmanager.MainActivity
import com.vidyamandir.schoolmanager.util.RoleGuard

class TeacherPortalActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = if (RoleGuard.isAdmin(this) || RoleGuard.isTeacher(this)) {
            MainActivity::class.java
        } else {
            LoginActivity::class.java
        }
        startActivity(
            Intent(this, target).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }
}
