package com.vidyamandir.schoolmanager.ui

import com.vidyamandir.schoolmanager.util.RoleGuard

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.ExamResult
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.databinding.ActivityStudentManagementBinding
import com.vidyamandir.schoolmanager.domain.GradeCalculator
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MarksheetApprovalActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStudentManagementBinding
    private lateinit var db: AppDatabase
    private lateinit var emptyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!RoleGuard.requirePermission(this, RoleGuard.PERM_APPROVE_MARKSHEET)) return
        binding = ActivityStudentManagementBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.title = "Approve Marksheets"
        binding.fabAddStudent.hide()
        binding.tilClassFilter.visibility = View.GONE
        binding.tilSessionFilter.visibility = View.GONE
        binding.toolbar.setNavigationOnClickListener { finish() }

        db = AppDatabase.getDatabase(this, lifecycleScope)
        binding.rvStudents.layoutManager = LinearLayoutManager(this)

        emptyView = TextView(this).apply {
            text = "No pending marksheets awaiting approval."
            textSize = 14f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setPadding(24, 60, 24, 24)
            visibility = View.GONE
        }
        val parent = binding.rvStudents.parent as ViewGroup
        parent.addView(emptyView, parent.indexOfChild(binding.rvStudents))

        lifecycleScope.launch {
            db.schoolDao().getPendingMarksheets().collect { pendingList ->
                val studentMap = withContext(Dispatchers.IO) {
                    db.schoolDao().getAllStudents().associateBy { it.id }
                }
                emptyView.visibility = if (pendingList.isEmpty()) View.VISIBLE else View.GONE
                binding.rvStudents.adapter = ApprovalAdapter(pendingList, studentMap) { result, newStatus ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        db.schoolDao().updateMarksheetStatus(result.id, newStatus)
                        val updated = (db.schoolDao().getExamResultById(result.id) ?: result)
                            .copy(approvalStatus = newStatus, updatedAt = System.currentTimeMillis())
                        db.schoolDao().updateExamResult(updated)
                        FirebaseSyncManager.syncExamResult(updated)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@MarksheetApprovalActivity,
                                "${result.subjectName} marked $newStatus & synced!",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    inner class ApprovalAdapter(
        private val list: List<ExamResult>,
        private val students: Map<Long, Student>,
        private val onAction: (ExamResult, String) -> Unit
    ) : RecyclerView.Adapter<ApprovalAdapter.Holder>() {

        inner class Holder(
            val card: MaterialCardView,
            val tvStudent: TextView,
            val tvSubject: TextView,
            val tvMarks: TextView,
            val tvMeta: TextView,
            val btnApprove: MaterialButton,
            val btnReject: MaterialButton
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = MaterialCardView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), dp(5), dp(4), dp(5)) }
                radius = dp(12).toFloat()
                strokeWidth = dp(1)
                strokeColor = Color.parseColor("#CBD5E1")
                setCardBackgroundColor(Color.WHITE)
            }

            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            val tvStudent = TextView(ctx).apply {
                textSize = 14f
                setTextColor(Color.parseColor("#0F3D6E"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvSubject = TextView(ctx).apply {
                textSize = 13f
                setTextColor(Color.parseColor("#1E293B"))
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, dp(3), 0, 0)
            }
            val tvMarks = TextView(ctx).apply {
                textSize = 12f
                setTextColor(Color.parseColor("#334155"))
                setPadding(0, dp(4), 0, 0)
            }
            val tvMeta = TextView(ctx).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(0, dp(2), 0, dp(8))
            }

            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            val btnReject = MaterialButton(ctx).apply {
                text = "Reject"
                textSize = 12f
                setBackgroundColor(Color.parseColor("#FEE2E2"))
                setTextColor(Color.parseColor("#DC2626"))
                cornerRadius = dp(8)
            }
            val btnApprove = MaterialButton(ctx).apply {
                text = "Approve"
                textSize = 12f
                setBackgroundColor(Color.parseColor("#16A34A"))
                setTextColor(Color.WHITE)
                cornerRadius = dp(8)
            }

            btnRow.addView(btnReject, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)
            ).apply { rightMargin = dp(8) })
            btnRow.addView(btnApprove, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)
            ))

            box.addView(tvStudent)
            box.addView(tvSubject)
            box.addView(tvMarks)
            box.addView(tvMeta)
            box.addView(btnRow)
            card.addView(box)
            return Holder(card, tvStudent, tvSubject, tvMarks, tvMeta, btnApprove, btnReject)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = list[position]
            val student = students[item.studentId]
            val studentTitle = if (student != null) {
                "${student.fullName} • ${student.displayClass} (Roll ${student.rollNo})"
            } else {
                "Student ID #${item.studentId}"
            }

            val t3w = if (item.term3WrittenMarks > 0) item.term3WrittenMarks else item.writtenMarks
            val t3o = if (item.term3OralMarks > 0) item.term3OralMarks else item.oralMarks
            val total = item.obtainedMarks
            val grade = GradeCalculator.calculate(total, item.fullMarks).grade

            holder.tvStudent.text = studentTitle
            holder.tvSubject.text = "${item.subjectName} — ${item.examName} (${item.academicYear})"
            holder.tvMarks.text = "1st: ${item.term1Marks} | 2nd: ${item.term2Marks} | 3rd: $t3w + $t3o | Total: $total/${item.fullMarks} (Grade $grade)"
            holder.tvMeta.text = "Submitted by: ${item.submittedByTeacher}"

            holder.btnApprove.setOnClickListener { onAction(item, "APPROVED") }
            holder.btnReject.setOnClickListener { onAction(item, "REJECTED") }
        }

        override fun getItemCount() = list.size
    }
}
