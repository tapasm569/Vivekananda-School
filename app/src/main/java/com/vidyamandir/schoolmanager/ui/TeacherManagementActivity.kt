package com.vidyamandir.schoolmanager.ui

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
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.ImageHelper
import com.vidyamandir.schoolmanager.util.PasswordHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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

                lifecycleScope.launch(Dispatchers.IO) {
                    val updated = teacher.copy(permissions = selectedKeys.joinToString(","))
                    db.schoolDao().updateTeacher(updated)
                    FirebaseSyncManager.syncTeacher(updated)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@TeacherManagementActivity,
                            "Updated ${teacher.name}'s access (${selectedKeys.size} option(s))!",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun showResetPasswordDialog(teacher: Teacher) {
        val input = EditText(this).apply {
            hint = "Enter new password (min 4 chars)"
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

        AlertDialog.Builder(this)
            .setTitle("Reset Password — ${teacher.name}")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Update") { _, _ ->
                val newPass = input.text?.toString()?.trim().orEmpty()
                if (newPass.length < 4) {
                    Toast.makeText(this, "Password must be at least 4 characters", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val storedAdminPass = getSharedPreferences("vv_school_profile", android.content.Context.MODE_PRIVATE)
                    .getString("admin_password", LoginActivity.DEFAULT_ADMIN_PASSWORD)
                if (PasswordHelper.matches(newPass, storedAdminPass)) {
                    Toast.makeText(this, "Teacher password cannot match the Admin password.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch(Dispatchers.IO) {
                    val conflict = db.schoolDao().getAllTeachers().first().any {
                        it.id != teacher.id && PasswordHelper.matches(newPass, it.password)
                    }
                    if (conflict) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@TeacherManagementActivity,
                                "Another teacher already uses this password. Choose a unique password.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        return@launch
                    }
                    val updated = teacher.copy(password = PasswordHelper.hash(newPass))
                    db.schoolDao().updateTeacher(updated)
                    FirebaseSyncManager.syncTeacher(updated)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@TeacherManagementActivity, "Password updated & synced!", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun confirmDeleteTeacher(teacher: Teacher) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${teacher.name}?")
            .setMessage("This will revoke portal access for ${teacher.name} across all devices. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.schoolDao().deleteTeacher(teacher)
                    FirebaseSyncManager.deleteTeacher(teacher.id)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@TeacherManagementActivity, "${teacher.name} removed", Toast.LENGTH_SHORT).show()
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
            holder.binding.tvTeacherPassword.text = RoleGuard.formatPermissionsSummary(t.permissions)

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
