package com.vidyamandir.schoolmanager.ui

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleCoroutineScope
import com.vidyamandir.schoolmanager.data.AppDatabase
import com.vidyamandir.schoolmanager.data.FeePayment
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.util.FirebaseSyncManager
import com.vidyamandir.schoolmanager.util.PaymentReceiptPdf
import com.vidyamandir.schoolmanager.util.RoleGuard
import com.vidyamandir.schoolmanager.util.ThermalReceiptPrinter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object StudentReceiptActions {

    fun show(
        context: Context,
        activity: Activity,
        scope: LifecycleCoroutineScope,
        db: AppDatabase,
        student: Student,
        onReceiptUpdated: (() -> Unit)? = null
    ) {
        scope.launch(Dispatchers.IO) {
            val payments = db.schoolDao()
                .getAllStudentPayments(student.id)
                .first()
                .sortedByDescending { it.paymentDate }

            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext

                if (payments.isEmpty()) {
                    Toast.makeText(
                        context,
                        "No payment receipts found for ${student.fullName}.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@withContext
                }

                val formatter = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
                val labels = payments.map {
                    val tag = if (it.isCancelled) "[CANCELLED] " else ""
                    "$tag${it.receiptNo}  •  ₹${String.format(Locale.US, "%.2f", it.totalAmount)}  •  ${formatter.format(Date(it.paymentDate))}  •  By ${it.collectedBy.ifBlank { "Admin" }}"
                }.toTypedArray()

                AlertDialog.Builder(context)
                    .setTitle("Payment Receipts — ${student.fullName}")
                    .setItems(labels) { _, index ->
                        showReceiptOptions(context, activity, scope, db, student, payments[index], onReceiptUpdated)
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }
    }

    fun promptCancelReceipt(
        context: Context,
        scope: LifecycleCoroutineScope,
        db: AppDatabase,
        payment: FeePayment,
        onCancelled: () -> Unit
    ) {
        val input = EditText(context).apply {
            hint = "Reason (e.g. Wrong amount / Duplicate)"
            setSingleLine(true)
        }
        val box = LinearLayout(context).apply {
            setPadding(48, 20, 48, 8)
            addView(
                input,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        AlertDialog.Builder(context)
            .setTitle("Cancel / Void ${payment.receiptNo}?")
            .setMessage("Voiding this receipt (₹${String.format(Locale.US, "%.2f", payment.totalAmount)}) will reverse the paid balance so the student's dues are recalculated accurately.")
            .setView(box)
            .setNegativeButton("Keep Receipt", null)
            .setPositiveButton("Cancel Receipt") { _, _ ->
                val reason = input.text?.toString()?.trim().orEmpty().ifBlank { "Cancelled by Admin" }
                scope.launch(Dispatchers.IO) {
                    val voided = payment.copy(
                        isCancelled = true,
                        cancelReason = reason,
                        cancelledAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis()
                    )
                    db.schoolDao().recordPayment(voided)
                    FirebaseSyncManager.syncPayment(voided)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Receipt ${payment.receiptNo} cancelled!", Toast.LENGTH_SHORT).show()
                        onCancelled()
                    }
                }
            }
            .show()
    }

    private fun showReceiptOptions(
        context: Context,
        activity: Activity,
        scope: LifecycleCoroutineScope,
        db: AppDatabase,
        student: Student,
        payment: FeePayment,
        onReceiptUpdated: (() -> Unit)?
    ) {
        scope.launch(Dispatchers.IO) {
            val file = runCatching {
                PaymentReceiptPdf.create(context.applicationContext, student, payment)
            }.getOrNull()

            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext

                if (file == null) {
                    Toast.makeText(context, "Could not prepare receipt PDF.", Toast.LENGTH_LONG).show()
                    return@withContext
                }

                val canCancel = RoleGuard.isAdmin(context) && !payment.isCancelled
                val options = if (canCancel) {
                    arrayOf("View PDF", "Print PDF", "Thermal Printer", "Share PDF", "Cancel / Void Receipt")
                } else {
                    arrayOf("View PDF", "Print PDF", "Thermal Printer", "Share PDF")
                }

                AlertDialog.Builder(context)
                    .setTitle(if (payment.isCancelled) "${payment.receiptNo} (CANCELLED)" else payment.receiptNo)
                    .setItems(options) { _, choice ->
                        runCatching {
                            when (choice) {
                                0 -> PaymentReceiptPdf.view(context, file)
                                1 -> PaymentReceiptPdf.print(context, file)
                                2 -> ThermalReceiptPrinter.choosePrinterAndPrint(
                                    activity, PaymentReceiptPdf.thermalText(student, payment)
                                )
                                3 -> PaymentReceiptPdf.share(context, file)
                                4 -> promptCancelReceipt(context, scope, db, payment) {
                                    onReceiptUpdated?.invoke()
                                }
                            }
                        }.onFailure {
                            Toast.makeText(context, "Unable to open receipt: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }
}
