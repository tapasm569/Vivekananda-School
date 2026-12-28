package com.vidyamandir.schoolmanager.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.databinding.FragmentDashboardBinding
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!
    private lateinit var db: AppDatabase

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = AppDatabase.getDatabase(requireContext(), viewLifecycleOwner.lifecycleScope)

        applyRoleVisibility()
        observeStats()
        observeFeeLists()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            applyRoleVisibility()
            refreshTodayPayment()
            observeFeeLists()
        }
    }

    private fun applyRoleVisibility() {
        val ctx = requireContext()
        val isAdmin = RoleGuard.isAdmin(ctx)

        if (isAdmin) {
            binding.tvDashboardTitle.text = "Admin Dashboard"
            binding.tvDashboardSubtitle.text = "Manage your school at a glance"
        } else {
            binding.tvDashboardTitle.text = "Teacher Dashboard"
            binding.tvDashboardSubtitle.text = "Signed in as ${RoleGuard.getTeacherName(ctx)}"
        }

        val canCollect = RoleGuard.hasPermission(ctx, RoleGuard.PERM_COLLECT_FEE)
        val canStudents = RoleGuard.hasPermission(ctx, RoleGuard.PERM_STUDENTS)
        val canClasses = RoleGuard.hasPermission(ctx, RoleGuard.PERM_CLASSES)
        val canTeachers = isAdmin
        val canDuesPaid = RoleGuard.hasPermission(ctx, RoleGuard.PERM_DUES_PAID)
        val canTrack = RoleGuard.hasPermission(ctx, RoleGuard.PERM_TRACK_PAYMENT)
        val canApprove = RoleGuard.hasPermission(ctx, RoleGuard.PERM_APPROVE_MARKSHEET)
        val canSetExams = RoleGuard.hasPermission(ctx, RoleGuard.PERM_SET_EXAMS)
        val canPublish = RoleGuard.hasPermission(ctx, RoleGuard.PERM_PUBLISH_RESULT)
        val canWhatsApp = RoleGuard.hasPermission(ctx, RoleGuard.PERM_WHATSAPP)

        binding.cardCollectFee.visibility = if (canCollect) View.VISIBLE else View.GONE
        binding.cardStudents.visibility = if (canStudents) View.VISIBLE else View.GONE
        binding.cardClasses.visibility = if (canClasses) View.VISIBLE else View.GONE
        binding.cardTeachers.visibility = if (canTeachers) View.VISIBLE else View.GONE
        binding.cardDueList.visibility = if (canDuesPaid) View.VISIBLE else View.GONE
        binding.cardPaidList.visibility = if (canDuesPaid) View.VISIBLE else View.GONE
        binding.cardTrackPayment.visibility = if (canTrack) View.VISIBLE else View.GONE
        binding.cardApprovedMarksheet.visibility = if (canApprove) View.VISIBLE else View.GONE
        binding.cardSetExams.visibility = if (canSetExams) View.VISIBLE else View.GONE
        binding.cardPublishResult.visibility = if (canPublish) View.VISIBLE else View.GONE
        binding.cardMessage.visibility = if (canWhatsApp) View.VISIBLE else View.GONE

        val hasOverview = canStudents || canClasses || canTeachers
        binding.tvSectionOverview.visibility = if (hasOverview) View.VISIBLE else View.GONE
        (binding.cardStudents.parent as? View)?.visibility = if (hasOverview) View.VISIBLE else View.GONE

        binding.tvSectionFeeStatus.visibility = if (canDuesPaid) View.VISIBLE else View.GONE
        (binding.cardDueList.parent as? View)?.visibility = if (canDuesPaid) View.VISIBLE else View.GONE

        val hasRow1 = canTrack || canApprove
        val hasRow2 = canSetExams || canPublish
        binding.tvSectionQuickMgmt.visibility = if (hasRow1 || hasRow2) View.VISIBLE else View.GONE
        (binding.cardTrackPayment.parent as? View)?.visibility = if (hasRow1) View.VISIBLE else View.GONE
        (binding.cardSetExams.parent as? View)?.visibility = if (hasRow2) View.VISIBLE else View.GONE

        val hasAnyModule = canCollect || hasOverview || canDuesPaid || hasRow1 || hasRow2 || canWhatsApp
        binding.tvNoPermissionNotice.visibility = if (hasAnyModule) View.GONE else View.VISIBLE
    }

    private fun observeStats() {
        viewLifecycleOwner.lifecycleScope.launch {
            db.schoolDao().getStudentCount().collect { count ->
                _binding?.tvStudentCount?.text = count.toString()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            db.schoolDao().getClassCount().collect { count ->
                _binding?.tvClassCount?.text = count.toString()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            db.schoolDao().getTeacherCount().collect { count ->
                _binding?.tvTeacherCount?.text = count.toString()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            db.schoolDao().getPendingMarksheetCount().collect { count ->
                _binding?.tvPendingMarksheetCount?.text = "$count Pending"
            }
        }
    }

    private fun refreshTodayPayment() {
        val ctx = context ?: return
        if (!RoleGuard.hasPermission(ctx, RoleGuard.PERM_TRACK_PAYMENT)) return

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val todayList = db.schoolDao().getTodayPayments(cal.timeInMillis).first()
            val todayTotal = todayList.sumOf { it.totalAmount }

            withContext(Dispatchers.Main) {
                _binding?.tvDailyCollection?.text = "₹${String.format(java.util.Locale.US, "%.2f", todayTotal)}"
            }
        }
    }

    private fun observeFeeLists() {
        val ctx = context ?: return
        if (!RoleGuard.hasPermission(ctx, RoleGuard.PERM_DUES_PAID)) return

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val students = db.schoolDao().getAllActiveStudents().first()
            val paymentsByStudent = db.schoolDao().getAllPayments().first().groupBy { it.studentId }
            val rules = FeeCalculator.effectiveRules(db.schoolDao().getAllLateFeeRules())
            var due = 0
            var paid = 0

            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            for (student in students) {
                if (student.admissionYear > currentYear) continue
                val payments = paymentsByStudent[student.id].orEmpty()
                val paidAmounts = FeeCalculator.parsePaidMonthAmounts(payments, student.monthlyFee)
                val fineSettled = FeeCalculator.parseFineSettledPeriodKeys(payments)
                val outstanding = FeeCalculator.calculateDueMonthsWithAmounts(
                    student, paidAmounts, rules, fineSettledPeriodKeys = fineSettled
                ).any { it.isDue && !it.isPaid }

                if (outstanding) due++ else paid++
            }
            withContext(Dispatchers.Main) {
                _binding?.tvDashboardDueCount?.text = "$due Students"
                _binding?.tvDashboardPaidCount?.text = "$paid Students"
            }
        }
    }

    private fun setupListeners() {
        binding.cardDueList.setOnClickListener {
            startActivity(Intent(requireContext(), StudentDuesListActivity::class.java).putExtra("VIEW_MODE", "DUE"))
        }
        binding.cardPaidList.setOnClickListener {
            startActivity(Intent(requireContext(), StudentDuesListActivity::class.java).putExtra("VIEW_MODE", "PAID"))
        }
        binding.cardCollectFee.setOnClickListener {
            startActivity(Intent(requireContext(), FeeCollectionActivity::class.java))
        }
        binding.btnQuickCollect.setOnClickListener {
            startActivity(Intent(requireContext(), FeeCollectionActivity::class.java))
        }

        binding.cardStudents.setOnClickListener {
            startActivity(Intent(requireContext(), StudentManagementActivity::class.java))
        }
        binding.cardClasses.setOnClickListener {
            startActivity(Intent(requireContext(), ClassManagementActivity::class.java))
        }
        binding.cardTeachers.setOnClickListener {
            startActivity(Intent(requireContext(), TeacherManagementActivity::class.java))
        }

        binding.cardTrackPayment.setOnClickListener {
            startActivity(Intent(requireContext(), TrackPaymentActivity::class.java))
        }
        binding.cardApprovedMarksheet.setOnClickListener {
            startActivity(Intent(requireContext(), MarksheetApprovalActivity::class.java))
        }

        binding.cardSetExams.setOnClickListener {
            startActivity(Intent(requireContext(), SetExamsActivity::class.java))
        }
        binding.cardPublishResult.setOnClickListener {
            startActivity(Intent(requireContext(), ResultPublishActivity::class.java))
        }

        binding.cardMessage.setOnClickListener {
            startActivity(Intent(requireContext(), WhatsAppMessageActivity::class.java))
        }
        binding.btnOpenMessage.setOnClickListener {
            startActivity(Intent(requireContext(), WhatsAppMessageActivity::class.java))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
