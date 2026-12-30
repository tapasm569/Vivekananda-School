package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.core.content.FileProvider
import com.vidyamandir.schoolmanager.data.FeePayment
import com.vidyamandir.schoolmanager.data.Student
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PaymentReceiptPdf {
    fun create(context: Context, student: Student, payment: FeePayment): File {
        val directory = File(context.filesDir, "receipts").apply { mkdirs() }
        val safeName = payment.receiptNo.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val file = File(directory, "$safeName-${payment.paymentDate}.pdf")

        val document = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas
        val navy = android.graphics.Color.rgb(15, 61, 110)
        val green = android.graphics.Color.rgb(22, 163, 74)
        val red = android.graphics.Color.rgb(220, 38, 38)
        val ink = android.graphics.Color.rgb(30, 41, 59)
        val muted = android.graphics.Color.rgb(100, 116, 139)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun text(value: String, x: Float, y: Float, size: Float = 12f, color: Int = ink, bold: Boolean = false) {
            paint.color = color
            paint.textSize = size
            paint.typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            canvas.drawText(value, x, y, paint)
        }
        fun line(y: Float, color: Int = android.graphics.Color.LTGRAY) {
            paint.color = color
            paint.strokeWidth = 1f
            canvas.drawLine(42f, y, 553f, y, paint)
        }
        fun wrappedText(value: String, x: Float, startY: Float, maxWidth: Float, lineH: Float, size: Float, color: Int, bold: Boolean): Float {
            paint.color = color
            paint.textSize = size
            paint.typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            val words = value.split(" ")
            var cur = ""
            var y = startY
            for (w in words) {
                val test = if (cur.isEmpty()) w else "$cur $w"
                if (paint.measureText(test) <= maxWidth) {
                    cur = test
                } else {
                    if (cur.isNotEmpty()) {
                        canvas.drawText(cur, x, y, paint)
                        y += lineH
                    }
                    cur = w
                }
            }
            if (cur.isNotEmpty()) {
                canvas.drawText(cur, x, y, paint)
                y += lineH
            }
            return y
        }

        paint.color = if (payment.isCancelled) red else navy
        canvas.drawRect(0f, 0f, 595f, 150f, paint)
        val profile = SchoolProfileHelper.load(context)
        val schoolTitle = profile.schoolName.uppercase()
        val schoolAddr = SchoolProfileHelper.addressOrDefault(context)
        text(schoolTitle, 42f, 55f, if (schoolTitle.length > 26) 18f else 23f, android.graphics.Color.WHITE, true)
        text(schoolAddr, 42f, 82f, 13f, android.graphics.Color.WHITE)
        val bannerTitle = if (payment.isCancelled) "CANCELLED / VOIDED RECEIPT" else "OFFICIAL FEE PAYMENT RECEIPT"
        text(bannerTitle, 42f, 119f, 14f, android.graphics.Color.WHITE, true)

        text("Receipt No.", 42f, 186f, 10f, muted, true)
        text(payment.receiptNo, 42f, 208f, 16f, if (payment.isCancelled) red else navy, true)
        text("Payment Date", 350f, 186f, 10f, muted, true)
        val date = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(payment.paymentDate))
        text(date, 350f, 208f, 12f, ink, true)
        text("Collected By: ${payment.collectedBy.ifBlank { "Admin" }}", 42f, 227f, 10f, muted, true)
        line(240f)

        text("STUDENT DETAILS", 42f, 270f, 12f, navy, true)
        text("Student Name", 42f, 302f, 10f, muted)
        text(student.fullName, 42f, 323f, 13f, ink, true)
        text("Admission No.", 350f, 302f, 10f, muted)
        text(student.admissionNo, 350f, 323f, 13f, ink, true)
        text("Class", 42f, 360f, 10f, muted)
        text(student.displayClass, 42f, 381f, 12f, ink, true)
        text("Roll No.", 350f, 360f, 10f, muted)
        text(student.rollNo.toString(), 350f, 381f, 12f, ink, true)
        line(408f)

        text("PAYMENT DETAILS", 42f, 442f, 12f, navy, true)
        text("Academic Year", 42f, 472f, 10f, muted)
        text(payment.academicYear.toString(), 200f, 472f, 10f, ink, true)
        text("Fee Allocation", 42f, 500f, 10f, muted)

        val monthsFormatted = formatPaidMonthTokens(payment.paidMonths, payment.academicYear, useRs = true)
        val afterMonthsY = wrappedText(
            monthsFormatted.ifBlank { "-" },
            200f, 500f, 350f, 15f, 10f, ink, true
        )
        val dividerY = maxOf(524f, afterMonthsY + 8f)
        line(dividerY)

        var y = dividerY + 26f
        text("Base Fee Received", 42f, y, 12f, ink)
        text("Rs. ${"%.2f".format(Locale.US, payment.baseAmount)}", 440f, y, 12f, ink, true)

        y += 28f
        text("Late Fine Charged", 42f, y, 12f, ink)
        text("Rs. ${"%.2f".format(Locale.US, payment.lateFeeAmount)}", 440f, y, 12f, ink, true)

        if (payment.waivedFineAmount > 0.0) {
            y += 28f
            text("Late Fine Concession (Waived)", 42f, y, 11f, red)
            text("- Rs. ${"%.2f".format(Locale.US, payment.waivedFineAmount)}", 440f, y, 11f, red, true)
        }
        y += 20f
        line(y)

        paint.color = if (payment.isCancelled) 0xFFFEE2E2.toInt() else 0xFFEFF6FF.toInt()
        val cardTop = y + 14f
        canvas.drawRoundRect(35f, cardTop, 560f, cardTop + 68f, 12f, 12f, paint)
        text(if (payment.isCancelled) "VOIDED RECEIPT AMOUNT" else "TOTAL AMOUNT PAID", 55f, cardTop + 30f, 12f, if (payment.isCancelled) red else navy, true)
        text("Rs. ${"%.2f".format(Locale.US, payment.totalAmount)}", 365f, cardTop + 42f, 20f, if (payment.isCancelled) red else green, true)

        if (payment.isCancelled) {
            text("Payment Status: CANCELLED", 42f, cardTop + 88f, 12f, red, true)
            val reasonText = payment.cancelReason.ifBlank { "Cancelled by Admin" }
            wrappedText("Reason: $reasonText", 42f, cardTop + 108f, 500f, 14f, 10f, red, false)
        } else {
            text("Payment Status: PAID", 42f, cardTop + 88f, 12f, green, true)
            text("This is an official computer-generated receipt. Please keep it safely.", 42f, cardTop + 110f, 9f, muted)
            text("Thank you for your payment.", 42f, cardTop + 128f, 10f, navy, true)
        }

        document.finishPage(page)
        FileOutputStream(file).use { document.writeTo(it) }
        document.close()
        return file
    }

    fun thermalText(student: Student, payment: FeePayment): String {
        val months = formatPaidMonthTokens(payment.paidMonths, payment.academicYear, useRs = true)
        val date = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(payment.paymentDate))
        val waiverLine = if (payment.waivedFineAmount > 0.0) {
            "Fine Concession: -Rs.${"%.2f".format(Locale.US, payment.waivedFineAmount)}\n"
        } else ""
        val statusLine = if (payment.isCancelled) {
            "STATUS: CANCELLED (${payment.cancelReason.ifBlank { "Voided" }})"
        } else {
            "Payment Status: PAID"
        }

        return """Receipt No: ${payment.receiptNo}
Date: $date
Collected By: ${payment.collectedBy.ifBlank { "Admin" }}
Student: ${student.fullName}
Admission No: ${student.admissionNo}
Class: ${student.displayClass} | Roll: ${student.rollNo}
Academic Year: ${payment.academicYear}
Paid For: ${months.ifBlank { "-" }}
--------------------------------
Base Fee Paid: Rs.${"%.2f".format(Locale.US, payment.baseAmount)}
Late Fine Paid: Rs.${"%.2f".format(Locale.US, payment.lateFeeAmount)}
$waiverLine--------------------------------
TOTAL PAID: Rs.${"%.2f".format(Locale.US, payment.totalAmount)}
$statusLine""".trimIndent()
    }

    private fun formatPaidMonthTokens(raw: String, academicYear: Int, useRs: Boolean = false): String {
        val prefix = if (useRs) "Rs." else "₹"
        return raw.split(",")
            .mapNotNull { token ->
                val clean = token.trim()
                if (clean.isBlank()) return@mapNotNull null
                val parts = clean.split(":")
                val key = parts[0].trim()
                val amt = parts.getOrNull(1)?.trim()

                val monthName = if (key.matches(Regex("\\d{4}-\\d{2}"))) {
                    val p = key.split("-")
                    val m = p[1].toIntOrNull() ?: 1
                    DateFormatSymbols().months.getOrNull(m - 1) ?: key
                } else {
                    val m = key.toIntOrNull() ?: 1
                    DateFormatSymbols().months.getOrNull(m - 1) ?: key
                }

                if (amt != null) "$monthName ($prefix$amt)" else monthName
            }.joinToString(", ")
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share payment receipt PDF"))
    }

    fun view(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open receipt PDF"))
    }

    fun print(context: Context, file: File) {
        val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        manager.print("Fee receipt - ${file.nameWithoutExtension}", object : PrintDocumentAdapter() {
            override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?, cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                callback.onLayoutFinished(
                    PrintDocumentInfo.Builder(file.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(1).build(), true
                )
            }

            override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal, callback: WriteResultCallback) {
                try {
                    FileInputStream(file).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                if (cancellationSignal.isCanceled) {
                                    callback.onWriteCancelled()
                                    return
                                }
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                            output.flush()
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }, null)
    }
}
