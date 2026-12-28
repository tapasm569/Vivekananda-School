package com.vidyamandir.schoolmanager.ui

import com.vidyamandir.schoolmanager.util.RoleGuard

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.databinding.ActivityStudentManagementBinding
import com.vidyamandir.schoolmanager.databinding.ItemStudentCardBinding
import com.vidyamandir.schoolmanager.util.ImageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

class StudentManagementActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStudentManagementBinding
    private lateinit var db: AppDatabase
    private var allStudents: List<Student> = emptyList()
    private var selectedClassFilter = "All Classes"
    private var selectedSessionFilter = "All Sessions"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_STUDENTS)) return
        binding = ActivityStudentManagementBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.rvStudents.layoutManager = LinearLayoutManager(this)
        binding.tilSessionFilter.visibility = View.VISIBLE

        binding.fabAddStudent.setOnClickListener {
            startActivity(Intent(this, AddStudentActivity::class.java))
        }

        setupSessionFilter(emptyList())
        loadClassFilters()
        observeStudents()
    }

    private fun setupSessionFilter(students: List<Student>) {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        val years = (students.map { it.admissionYear } + listOf(currentYear, currentYear + 1))
            .distinct()
            .sorted()
        val sessionOptions = listOf("All Sessions") + years.map { "Session $it" }

        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, sessionOptions)
        binding.actvSessionFilter.setAdapter(adapter)
        if (!sessionOptions.contains(selectedSessionFilter)) {
            selectedSessionFilter = "All Sessions"
        }
        binding.actvSessionFilter.setText(selectedSessionFilter, false)
        binding.actvSessionFilter.setOnItemClickListener { _, _, position, _ ->
            selectedSessionFilter = sessionOptions[position]
            applyFilter()
        }
    }

    private fun loadClassFilters() {
        lifecycleScope.launch {
            db.schoolDao().getAllClasses().collect { classes ->
                val filterOptions = mutableListOf("All Classes")
                classes.forEach { cls ->
                    cls.getDisplayUnits().forEach { unit ->
                        val text = if (unit.second.isNotBlank()) "${unit.first} (Sec ${unit.second})" else unit.first
                        filterOptions.add(text)
                    }
                }
                val adapter = ArrayAdapter(this@StudentManagementActivity, android.R.layout.simple_dropdown_item_1line, filterOptions)
                binding.actvClassFilter.setAdapter(adapter)
                if (selectedClassFilter !in filterOptions) {
                    selectedClassFilter = "All Classes"
                }
                binding.actvClassFilter.setText(selectedClassFilter, false)
                binding.actvClassFilter.setOnItemClickListener { _, _, position, _ ->
                    selectedClassFilter = filterOptions[position]
                    applyFilter()
                }
            }
        }
    }

    private fun observeStudents() {
        lifecycleScope.launch {
            db.schoolDao().getAllActiveStudents().collect { list ->
                allStudents = list
                setupSessionFilter(list)
                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val filtered = allStudents.filter { student ->
            val matchesClass = selectedClassFilter == "All Classes" ||
                student.displayClass.equals(selectedClassFilter, ignoreCase = true)
            val matchesSession = selectedSessionFilter == "All Sessions" ||
                "Session ${student.admissionYear}" == selectedSessionFilter
            matchesClass && matchesSession
        }
        binding.rvStudents.adapter = StudentAdapter(filtered) { student ->
            startActivity(
                Intent(this, StudentReceiptHistoryActivity::class.java)
                    .putExtra("STUDENT_ID", student.id)
            )
        }
    }

    class StudentAdapter(
        private val list: List<Student>,
        private val onReceiptsClick: (Student) -> Unit
    ) : RecyclerView.Adapter<StudentAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemStudentCardBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemStudentCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val s = list[position]
            holder.binding.tvStudentName.text = s.fullName
            holder.binding.tvStudentMeta.text = "${s.displayClass} • Roll: ${s.rollNo} • Session ${s.admissionYear}"
            holder.binding.tvParentsName.text = "Father: ${s.fatherName} • 📞 ${s.parentPhone}"
            holder.binding.tvMonthlyFeeBadge.text = "₹${s.monthlyFee}/m"

            ImageHelper.loadProfilePhoto(s.photoUri, holder.binding.ivStudentAvatar, android.R.drawable.sym_def_app_icon)
            holder.binding.root.setOnClickListener { StudentCardActions.openProfile(holder.itemView.context, s) }
            holder.binding.btnStudentWhatsApp.setOnClickListener { StudentCardActions.whatsapp(holder.itemView.context, s) }
            holder.binding.btnStudentCall.setOnClickListener { StudentCardActions.call(holder.itemView.context, s) }
            holder.binding.btnStudentReceipts.setOnClickListener { onReceiptsClick(s) }
            holder.binding.btnCollectDue.visibility = View.VISIBLE
            holder.binding.btnCollectDue.setOnClickListener { StudentCardActions.collect(holder.itemView.context, s) }
        }

        override fun getItemCount() = list.size
    }
}
