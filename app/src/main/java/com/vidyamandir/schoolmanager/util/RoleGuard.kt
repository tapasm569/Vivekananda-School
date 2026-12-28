package com.vidyamandir.schoolmanager.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.vidyamandir.schoolmanager.ui.LoginActivity
import com.vidyamandir.schoolmanager.ui.TeacherPortalActivity

object RoleGuard {

    const val PREFS_NAME = "vv_auth_session"
    const val KEY_ROLE = "session_role"
    const val KEY_TEACHER_NAME = "teacher_name"
    const val ROLE_ADMIN = "ADMIN"
    const val ROLE_TEACHER = "TEACHER"

    fun getRole(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ROLE, null)

    fun isAdmin(context: Context): Boolean = getRole(context) == ROLE_ADMIN

    fun isTeacher(context: Context): Boolean = getRole(context) == ROLE_TEACHER

    fun getTeacherName(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TEACHER_NAME, "Teacher") ?: "Teacher"

    fun requireAdmin(activity: Activity): Boolean {
        if (isAdmin(activity)) return true
        Toast.makeText(activity, "Admin access required", Toast.LENGTH_SHORT).show()
        val target = if (isTeacher(activity)) TeacherPortalActivity::class.java else LoginActivity::class.java
        activity.startActivity(
            Intent(activity, target).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        activity.finish()
        return false
    }
}
