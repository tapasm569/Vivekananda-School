package com.vidyamandir.schoolmanager.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Teacher
import com.vidyamandir.schoolmanager.databinding.ActivityTeacherManagementBinding
import com.vidyamandir.schoolmanager.databinding.ItemTeacherCardBinding
import com.vidyamandir.schoolmanager.util.FirebaseAuthManager
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.ImageHelper
import com.vidyamandir.schoolmanager.util.PasswordHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TeacherManagementActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTeacherManagementBinding
    private lateinit var db: AppDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requireAdmin(this)) return

        binding = ActivityTeacherManagementBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        db = AppDatabase.getDatabase(this, lifecycleScope)

        binding.rvTeachers.layoutManager = LinearLayoutManager(this)

        binding.fabAddTeacher.setOnClickListener {
            startActivity(Intent(this, AddTeacherActivity::class.java))
        }

        lifecycleScope.launch {
            db.schoolDao().getAllTeachers().collect { list ->
                binding.rvTeachers.adapter = TeacherCardAdapter(
                    list = list,
                    onEditRole = { teacher -> showEditPermissionsDialog(teacher) },
                    onResetPassword = { teacher -> showResetPasswordDialog(teacher) },
                    onDelete = { teacher -> confirmDeleteTeacher(teacher) }
                )
            }
        }
    }

    private fun showEditPermissionsDialog(teacher: Teacher) {
        val currentPerms = RoleGuard.parsePermissions(teacher.permissions)
        val options = RoleGuard.ALL_PERMISSIONS
        val labels = options.map { it.label }.toTypedArray()
        val checked = options.map { it.key in currentPerms }.toBooleanArray()

        AlertDialog.Builder(this)
            .setTitle("Edit Role Access — ${teacher.name}")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save Access") { _, _ ->
                val selectedKeys = options.indices
                    .filter { checked[it] }
                    .map { options[it].key }

                lifecycleScope.launch {
                    try {
                        val updated = teacher.copy(
                            permissions = selectedKeys.joinToString(","),
                            updatedAt = System.currentTimeMillis()
                        )
                        withContext(Dispatchers.IO) {
                            db.schoolDao().updateTeacher(updated)
                            FirebaseSyncManager.syncTeacher(updated)
                            FirebaseAuthManager.syncTeacherRoleInCloud(updated)
                        }
                        Toast.makeText(
                            this@TeacherManagementActivity,
                            "Updated ${teacher.name}'s server & app access (${selectedKeys.size} option(s))!",
                            Toast.LENGTH_SHORT
                        ).show()
                    } catch (e: Exception) {
                        Toast.makeText(
                            this@TeacherManagementActivity,
                            "Role update failed: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun showResetPasswordDialog(teacher: Teacher) {
        val input = EditText(this).apply {
            hint = "Enter new password (min 6 chars)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val box = LinearLayout(this).apply {
            setPadding(48, 20, 48, 8)
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val title = if (teacher.authUid.isBlank()) {
            "Activate Cloud Auth — ${teacher.name}"
        } else {
            "Reset Password — ${teacher.name}"
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Update") { _, _ ->
                val newPass = input.text?.toString()?.trim().orEmpty()
                if (newPass.length < FirebaseAuthManager.MIN_CLOUD_PASSWORD_LEN) {
                    Toast.makeText(
                        this,
                        "Password must be at least ${FirebaseAuthManager.MIN_CLOUD_PASSWORD_LEN} characters",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                val storedAdminPass = getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
                    .getString("admin_password", LoginActivity.DEFAULT_ADMIN_PASSWORD)
                if (PasswordHelper.matches(newPass, storedAdminPass)) {
                    Toast.makeText(this, "Teacher password cannot match the Admin password.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }

                lifecycleScope.launch {
                    try {
                        val nextRev = (teacher.authRevision.coerceAtLeast(1)) + 1
                        val provisioned = FirebaseAuthManager.provisionTeacherAccount(
                            context = this@TeacherManagementActivity,
                            teacherId = teacher.id,
                            name = teacher.name,
                            phone = teacher.phone,
                            plainPassword = newPass,
                            permissionsCsv = teacher.permissions,
                            revision = nextRev,
                            oldAuthUid = teacher.authUid,
                            oldPhone = teacher.phone
                        )
                        val updated = teacher.copy(
                            password = PasswordHelper.hash(newPass),
                            authUid = provisioned.uid,
                            authEmail = provisioned.email,
                            authRevision = provisioned.revision,
                            updatedAt = System.currentTimeMillis()
                        )
                        withContext(Dispatchers.IO) {
                            db.schoolDao().updateTeacher(updated)
                            FirebaseSyncManager.syncTeacher(updated)
                        }
                        Toast.makeText(
                            this@TeacherManagementActivity,
                            "Cloud password updated & old sessions revoked!",
                            Toast.LENGTH_SHORT
                        ).show()
                    } catch (e: Exception) {
                        Toast.makeText(
                            this@TeacherManagementActivity,
                            "Reset failed: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun confirmDeleteTeacher(teacher: Teacher) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${teacher.name}?")
            .setMessage("This will immediately revoke server & app access for ${teacher.name} across all devices. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            FirebaseAuthManager.revokeTeacherInCloud(teacher)
                            db.schoolDao().deleteTeacher(teacher)
                            FirebaseSyncManager.deleteTeacher(teacher.id)
                        }
                        Toast.makeText(this@TeacherManagementActivity, "${teacher.name} removed & revoked", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@TeacherManagementActivity, "Delete failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    class TeacherCardAdapter(
        private val list: List<Teacher>,
        private val onEditRole: (Teacher) -> Unit,
        private val onResetPassword: (Teacher) -> Unit,
        private val onDelete: (Teacher) -> Unit
    ) : RecyclerView.Adapter<TeacherCardAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemTeacherCardBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemTeacherCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val t = list[position]
            holder.binding.tvTeacherName.text = t.name
            holder.binding.tvTeacherPhone.text = "📞 ${t.phone}"
            val summary = RoleGuard.formatPermissionsSummary(t.permissions)
            holder.binding.tvTeacherPassword.text = if (t.authUid.isBlank()) {
                "$summary • ⚠ Tap Reset Pass to enable Cloud Auth"
            } else {
                summary
            }

            ImageHelper.loadProfilePhoto(
                t.photoUri,
                holder.binding.ivTeacherAvatar,
                android.R.drawable.sym_def_app_icon
            )
            holder.binding.btnEditTeacherRole.setOnClickListener { onEditRole(t) }
            holder.binding.btnResetTeacherPass.setOnClickListener { onResetPassword(t) }
            holder.binding.btnDeleteTeacher.setOnClickListener { onDelete(t) }
        }

        override fun getItemCount() = list.size
    }
}
