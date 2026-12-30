package com.vidyamandir.schoolmanager.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.vidyamandir.schoolmanager.data.Teacher
import com.vidyamandir.schoolmanager.ui.LoginActivity

data class PermissionOption(
    val key: String,
    val label: String,
    val shortLabel: String
)

object RoleGuard {

    const val PREFS_NAME = "vv_auth_session"
    const val KEY_ROLE = "session_role"
    const val KEY_TEACHER_ID = "teacher_id"
    const val KEY_TEACHER_NAME = "teacher_name"
    const val KEY_PERMISSIONS = "teacher_permissions"
    const val ROLE_ADMIN = "ADMIN"
    const val ROLE_TEACHER = "TEACHER"

    const val PERM_COLLECT_FEE = "COLLECT_FEE"
    const val PERM_DUES_PAID = "DUES_PAID"
    const val PERM_TRACK_PAYMENT = "TRACK_PAYMENT"
    const val PERM_STUDENTS = "STUDENTS"
    const val PERM_CLASSES = "CLASSES"
    const val PERM_SET_EXAMS = "SET_EXAMS"
    const val PERM_PUBLISH_RESULT = "PUBLISH_RESULT"
    const val PERM_APPROVE_MARKSHEET = "APPROVE_MARKSHEET"
    const val PERM_EXPORT_MARKSHEET = "EXPORT_MARKSHEET"
    const val PERM_WHATSAPP = "WHATSAPP"

    val ALL_PERMISSIONS = listOf(
        PermissionOption(PERM_PUBLISH_RESULT, "Enter / Publish 3-Term Marks", "Marks Entry"),
        PermissionOption(PERM_EXPORT_MARKSHEET, "Print & Export Marksheet PDF", "Export PDF"),
        PermissionOption(PERM_APPROVE_MARKSHEET, "Approve Marksheets", "Approve"),
        PermissionOption(PERM_SET_EXAMS, "Set 3-Term Exams", "Set Exams"),
        PermissionOption(PERM_STUDENTS, "Manage Students (Add / Edit / Directory)", "Students"),
        PermissionOption(PERM_CLASSES, "Manage Classes & Subjects", "Classes"),
        PermissionOption(PERM_COLLECT_FEE, "Collect Fee & Receipts", "Collect Fee"),
        PermissionOption(PERM_DUES_PAID, "View Dues & Paid Lists", "Dues/Paid"),
        PermissionOption(PERM_TRACK_PAYMENT, "Track Today's Payments", "Payments"),
        PermissionOption(PERM_WHATSAPP, "WhatsApp Messaging", "WhatsApp")
    )

    fun parsePermissions(csv: String?): Set<String> {
        if (csv.isNullOrBlank()) return emptySet()
        return csv.split(",")
            .map { it.trim().uppercase() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun formatPermissionsSummary(csv: String?): String {
        val perms = parsePermissions(csv)
        if (perms.isEmpty()) return "Access: None assigned"
        val labels = ALL_PERMISSIONS.filter { it.key in perms }.map { it.shortLabel }
        if (labels.isEmpty()) return "Access: None assigned"
        val preview = labels.take(3).joinToString(", ")
        return if (labels.size > 3) {
            "Access (${labels.size}): $preview +${labels.size - 3} more"
        } else {
            "Access (${labels.size}): $preview"
        }
    }

    fun saveAdminSession(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ROLE, ROLE_ADMIN)
            .remove(KEY_TEACHER_ID)
            .remove(KEY_TEACHER_NAME)
            .remove(KEY_PERMISSIONS)
            .apply()
    }

    fun saveTeacherSession(context: Context, teacher: Teacher) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ROLE, ROLE_TEACHER)
            .putLong(KEY_TEACHER_ID, teacher.id)
            .putString(KEY_TEACHER_NAME, teacher.name)
            .putString(KEY_PERMISSIONS, teacher.permissions)
            .apply()
    }

    fun syncActiveTeacherFromList(context: Context, teachers: List<Teacher>) {
        if (!isTeacher(context)) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val tid = prefs.getLong(KEY_TEACHER_ID, -1L)
        val tname = prefs.getString(KEY_TEACHER_NAME, null)
        val matched = teachers.firstOrNull { tid > 0L && it.id == tid }
            ?: teachers.firstOrNull { !tname.isNullOrBlank() && it.name.equals(tname, ignoreCase = true) }

        if (matched != null) {
            prefs.edit()
                .putLong(KEY_TEACHER_ID, matched.id)
                .putString(KEY_TEACHER_NAME, matched.name)
                .putString(KEY_PERMISSIONS, matched.permissions)
                .apply()
        } else {
            prefs.edit()
                .putString(KEY_PERMISSIONS, "")
                .apply()
        }
    }


    fun clearSession(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun updateTeacherPermissionsFromServer(
        context: Context,
        teacherId: Long,
        teacherName: String,
        permissionsCsv: String
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ROLE, ROLE_TEACHER)
            .putLong(KEY_TEACHER_ID, teacherId)
            .putString(KEY_TEACHER_NAME, teacherName)
            .putString(KEY_PERMISSIONS, permissionsCsv)
            .apply()
    }

    fun getRole(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ROLE, null)

    fun isAdmin(context: Context): Boolean = getRole(context) == ROLE_ADMIN

    fun isTeacher(context: Context): Boolean = getRole(context) == ROLE_TEACHER

    fun getTeacherName(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TEACHER_NAME, "Teacher") ?: "Teacher"

    fun getTeacherPermissions(context: Context): Set<String> {
        if (isAdmin(context)) return ALL_PERMISSIONS.map { it.key }.toSet()
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PERMISSIONS, "")
        return parsePermissions(raw)
    }

    fun hasPermission(context: Context, permission: String): Boolean {
        if (isAdmin(context)) return true
        if (!isTeacher(context)) return false
        return permission in getTeacherPermissions(context)
    }

    fun hasAnyPermission(context: Context, vararg permissions: String): Boolean {
        if (isAdmin(context)) return true
        if (!isTeacher(context)) return false
        val current = getTeacherPermissions(context)
        return permissions.any { it in current }
    }

    fun requireLoggedIn(activity: Activity): Boolean {
        if (isAdmin(activity) || isTeacher(activity)) return true
        activity.startActivity(
            Intent(activity, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        activity.finish()
        return false
    }

    fun requireAdmin(activity: Activity): Boolean {
        if (isAdmin(activity)) return true
        Toast.makeText(activity, "Admin access required", Toast.LENGTH_SHORT).show()
        if (isTeacher(activity)) {
            activity.finish()
        } else {
            activity.startActivity(
                Intent(activity, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
            )
            activity.finish()
        }
        return false
    }

    fun requirePermission(activity: Activity, permission: String): Boolean {
        if (!requireLoggedIn(activity)) return false
        if (hasPermission(activity, permission)) return true
        Toast.makeText(activity, "Access not permitted by Admin", Toast.LENGTH_SHORT).show()
        activity.finish()
        return false
    }

    fun requireAnyPermission(activity: Activity, vararg permissions: String): Boolean {
        if (!requireLoggedIn(activity)) return false
        if (hasAnyPermission(activity, *permissions)) return true
        Toast.makeText(activity, "Access not permitted by Admin", Toast.LENGTH_SHORT).show()
        activity.finish()
        return false
    }
}
