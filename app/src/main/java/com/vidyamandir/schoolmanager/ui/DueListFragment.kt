package com.vidyamandir.schoolmanager.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.databinding.FragmentDueListBinding
import com.vidyamandir.schoolmanager.databinding.ItemStudentCardBinding
import com.vidyamandir.schoolmanager.domain.FeeCalculator
import com.vidyamandir.schoolmanager.util.ImageHelper
import com.vidyamandir.schoolmanager.util.RoleGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DueStudentCardItem(
    val student: Student,
    val totalDue: Double,
    val details: String
)

class DueListFragment : Fragment() {

    private var _binding: FragmentDueListBinding? = null
    private val binding get() = _binding!!
    private lateinit var db: AppDatabase

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDueListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = AppDatabase.getDatabase(requireContext(), viewLifecycleOwner.lifecycleScope)
        binding.rvDueList.layoutManager = LinearLayoutManager(requireContext())
        loadDues()
    }

    override fun onResume() {
        super.onResume()
        loadDues()
    }

    private fun loadDues() {
        val ctx = context ?: return
        if (!RoleGuard.hasPermission(ctx, RoleGuard.PERM_DUES_PAID)) {
            if (_binding != null) {
                binding.tvTotalDueHeader.text = "Restricted"
                binding.tvDueStudentCount.text = "No Access"
                binding.rvDueList.adapter = DueAdapter(emptyList(), false, false, false) {}
            }
            return
        }

        val canCollect = RoleGuard.hasPermission(ctx, RoleGuard.PERM_COLLECT_FEE)
        val canProfile = RoleGuard.hasPermission(ctx, RoleGuard.PERM_STUDENTS)
        val canWhatsApp = RoleGuard.hasPermission(ctx, RoleGuard.PERM_WHATSAPP)

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val students = db.schoolDao().getAllActiveStudents().first()
            val paymentsByStudent = db.schoolDao().getAllPayments().first().groupBy { it.studentId }
            val rules = FeeCalculator.effectiveRules(db.schoolDao().getAllLateFeeRules())
            val dueList = mutableListOf<DueStudentCardItem>()
            var grandTotalDue = 0.0
            val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

            for (student in students) {
                if (student.admissionYear > currentYear) continue
                val payments = paymentsByStudent[student.id].orEmpty()
                val paidAmounts = FeeCalculator.parsePaidMonthAmounts(payments, student.monthlyFee)
                val fineSettled = FeeCalculator.parseFineSettledPeriodKeys(payments)
                val unpaid = FeeCalculator.calculateDueMonthsWithAmounts(
                    student, paidAmounts, rules, fineSettledPeriodKeys = fineSettled
                ).filter { it.isDue && !it.isPaid }

                if (unpaid.isNotEmpty()) {
                    val amount = unpaid.sumOf { it.baseFee + it.lateFee }
                    val penalty = unpaid.sumOf { it.lateFee }
                    grandTotalDue += amount
                    dueList.add(
                        DueStudentCardItem(
                            student,
                            amount,
                            "Due: ${unpaid.size} month(s) • Penalty: ₹${String.format("%.2f", penalty)}"
                        )
                    )
                }
            }

            withContext(Dispatchers.Main) {
                if (_binding != null) {
                    binding.tvTotalDueHeader.text = "₹${String.format("%.2f", grandTotalDue)}"
                    binding.tvDueStudentCount.text = "${dueList.size} Students"
                    binding.rvDueList.adapter = DueAdapter(dueList, canCollect, canProfile, canWhatsApp) { student ->
                        StudentReceiptActions.show(
                            requireContext(), requireActivity(),
                            viewLifecycleOwner.lifecycleScope, db, student
                        )
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    class DueAdapter(
        private val list: List<DueStudentCardItem>,
        private val canCollect: Boolean,
        private val canProfile: Boolean,
        private val canWhatsApp: Boolean,
        private val onReceiptsClick: (Student) -> Unit
    ) : RecyclerView.Adapter<DueAdapter.ViewHolder>() {

        class ViewHolder(val b: ItemStudentCardBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val b = ItemStudentCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(b)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val entry = list[position]
            val s = entry.student
            holder.b.tvStudentName.text = s.fullName
            holder.b.tvStudentMeta.text = "${s.displayClass} • Roll: ${s.rollNo}"
            holder.b.tvParentsName.text = "${entry.details} • 📞 ${s.parentPhone}"

            holder.b.tvMonthlyFeeBadge.text = "Due: ₹${entry.totalDue}"
            holder.b.tvMonthlyFeeBadge.setTextColor(android.graphics.Color.parseColor("#DC2626"))
            holder.b.tvMonthlyFeeBadge.setBackgroundColor(android.graphics.Color.parseColor("#FEE2E2"))

            ImageHelper.loadProfilePhoto(s.photoUri, holder.b.ivStudentAvatar, android.R.drawable.sym_def_app_icon)

            holder.b.root.setOnClickListener {
                if (canProfile) StudentCardActions.openProfile(holder.itemView.context, s)
            }
            holder.b.btnStudentWhatsApp.visibility = if (canWhatsApp) View.VISIBLE else View.GONE
            holder.b.btnStudentWhatsApp.setOnClickListener { StudentCardActions.whatsapp(holder.itemView.context, s) }
            holder.b.btnStudentCall.setOnClickListener { StudentCardActions.call(holder.itemView.context, s) }
            holder.b.btnCollectDue.visibility = if (canCollect) View.VISIBLE else View.GONE
            holder.b.btnCollectDue.setOnClickListener { StudentCardActions.collect(holder.itemView.context, s) }
            holder.b.btnStudentReceipts.visibility = View.VISIBLE
            holder.b.btnStudentReceipts.setOnClickListener { onReceiptsClick(s) }
        }

        override fun getItemCount() = list.size
    }
}
