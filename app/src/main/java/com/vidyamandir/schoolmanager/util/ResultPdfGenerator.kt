package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Base64
import com.vidyamandir.schoolmanager.data.ExamResult
import com.vidyamandir.schoolmanager.data.ExamResultComponent
import com.vidyamandir.schoolmanager.data.ExamSubject
import com.vidyamandir.schoolmanager.data.Student
import com.vidyamandir.schoolmanager.data.StudentExamSummary
import com.vidyamandir.schoolmanager.domain.GradeCalculator
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

class ResultPdfGenerator(private val context: Context) {

    private val a4Width = 595
    private val a4Height = 842

    fun generateReportCard(
        student: Student,
        examName: String,
        results: List<ExamResult>,
        outputFile: File,
        componentsByResult: Map<Long, List<ExamResultComponent>> = emptyMap(),
        subjects: List<ExamSubject> = emptyList(),
        highestBySubject: Map<String, Int> = emptyMap(),
        summary: StudentExamSummary? = null,
        academicYear: Int = results.firstOrNull()?.academicYear ?: Calendar.getInstance().get(Calendar.YEAR),
        computedPosition: String = ""
    ) {
        val document = PdfDocument()
        val logoBmp = loadLogoBitmap()
        val classroomBmp = loadClassroomBitmap()
        val studentPhotoBmp = loadStudentPhotoBitmap(student.photoUri)
        try {
            val page1 = document.startPage(PdfDocument.PageInfo.Builder(a4Width, a4Height, 1).create())
            drawPageOne(page1.canvas, student, academicYear, logoBmp, classroomBmp, studentPhotoBmp)
            document.finishPage(page1)

            val page2 = document.startPage(PdfDocument.PageInfo.Builder(a4Width, a4Height, 2).create())
            drawPageTwo(
                page2.canvas, student, results, subjects,
                highestBySubject, summary, computedPosition, academicYear
            )
            document.finishPage(page2)

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { document.writeTo(it) }
        } finally {
            studentPhotoBmp?.recycle()
            logoBmp?.recycle()
            classroomBmp?.recycle()
            document.close()
        }
    }

    fun generateClassReportCards(
        students: List<Student>,
        examName: String,
        resultsByStudent: Map<Long, List<ExamResult>>,
        outputFile: File,
        componentsByStudent: Map<Long, Map<Long, List<ExamResultComponent>>> = emptyMap(),
        subjects: List<ExamSubject> = emptyList(),
        summariesByStudent: Map<Long, StudentExamSummary> = emptyMap(),
        academicYear: Int = resultsByStudent.values.flatten().firstOrNull()?.academicYear
            ?: Calendar.getInstance().get(Calendar.YEAR)
    ) {
        val document = PdfDocument()
        var pageNumber = 1

        val allResults = resultsByStudent.values.flatten()
        val highestBySubject = allResults
            .groupBy { it.subjectName.trim().lowercase() }
            .mapValues { (_, list) -> list.maxOfOrNull { it.obtainedMarks } ?: 0 }

        val totalsByStudent = resultsByStudent.mapValues { (_, list) ->
            list.sumOf { it.obtainedMarks }
        }

        val logoBmp = loadLogoBitmap()
        val classroomBmp = loadClassroomBitmap()

        try {
            for (student in students) {
                val results = resultsByStudent[student.id].orEmpty()
                if (results.isEmpty()) continue

                val myTotal = totalsByStudent[student.id] ?: 0
                val rankNum = GradeCalculator.calculateDenseRank(myTotal, totalsByStudent.values)
                val posText = GradeCalculator.formatRank(rankNum)

                val studentPhotoBmp = loadStudentPhotoBitmap(student.photoUri)
                try {
                    val page1 = document.startPage(PdfDocument.PageInfo.Builder(a4Width, a4Height, pageNumber++).create())
                    drawPageOne(page1.canvas, student, academicYear, logoBmp, classroomBmp, studentPhotoBmp)
                    document.finishPage(page1)
                } finally {
                    studentPhotoBmp?.recycle()
                }

                val page2 = document.startPage(PdfDocument.PageInfo.Builder(a4Width, a4Height, pageNumber++).create())
                drawPageTwo(
                    canvas = page2.canvas,
                    student = student,
                    results = results,
                    subjects = subjects,
                    highestBySubject = highestBySubject,
                    summary = summariesByStudent[student.id],
                    computedPosition = posText,
                    academicYear = academicYear
                )
                document.finishPage(page2)
            }

            require(pageNumber > 1) { "No approved marksheets are available for this class and exam" }
            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { document.writeTo(it) }
        } finally {
            logoBmp?.recycle()
            classroomBmp?.recycle()
            document.close()
        }
    }

    private fun loadLogoBitmap(): Bitmap? {
        val primaryId = context.resources.getIdentifier("school_logo", "drawable", context.packageName)
        if (primaryId != 0) return BitmapFactory.decodeResource(context.resources, primaryId)
        val fallbackId = context.resources.getIdentifier("swami_vivekananda", "drawable", context.packageName)
        return if (fallbackId != 0) BitmapFactory.decodeResource(context.resources, fallbackId) else null
    }

    private fun loadClassroomBitmap(): Bitmap? {
        val resId = context.resources.getIdentifier("report_card_classroom", "drawable", context.packageName)
        return if (resId != 0) BitmapFactory.decodeResource(context.resources, resId) else null
    }

    private fun loadStudentPhotoBitmap(photoUri: String?): Bitmap? {
        if (photoUri.isNullOrBlank()) return null
        val trimmed = photoUri.trim()
        return try {
            if (trimmed.startsWith("content://") || trimmed.startsWith("file://")) {
                context.contentResolver.openInputStream(Uri.parse(trimmed))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            } else if (trimmed.length > 200) {
                val cleanBase64 = if (trimmed.contains(",")) trimmed.substringAfter(",") else trimmed
                val bytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else {
                val f = File(trimmed)
                if (f.exists() && f.isFile) BitmapFactory.decodeFile(f.absolutePath) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun drawCenterCroppedBitmap(canvas: Canvas, bitmap: Bitmap, dst: RectF, paint: Paint) {
        val dstRatio = dst.width() / dst.height()
        val srcRatio = bitmap.width.toFloat() / bitmap.height.toFloat()
        val src = if (srcRatio > dstRatio) {
            val targetW = (bitmap.height * dstRatio).toInt()
            val left = (bitmap.width - targetW) / 2
            Rect(left, 0, left + targetW, bitmap.height)
        } else {
            val targetH = (bitmap.width / dstRatio).toInt()
            val top = (bitmap.height - targetH) / 2
            Rect(0, top, bitmap.width, top + targetH)
        }
        canvas.drawBitmap(bitmap, src, dst, paint)
    }

    private fun drawFittingText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        paint: Paint,
        defaultSize: Float = 10.5f,
        minSize: Float = 7.5f
    ) {
        if (text.isBlank()) return
        var size = defaultSize
        paint.textSize = size
        while (paint.measureText(text) > maxWidth && size > minSize) {
            size -= 0.4f
            paint.textSize = size
        }
        var out = text
        while (out.length > 3 && paint.measureText(out) > maxWidth) {
            out = out.dropLast(1)
        }
        canvas.drawText(out, x, y, paint)
        paint.textSize = defaultSize
    }

    private fun drawPageOne(
        canvas: Canvas,
        student: Student,
        academicYear: Int,
        logoBitmap: Bitmap?,
        classroomBitmap: Bitmap?,
        studentPhotoBitmap: Bitmap?
    ) {
        val bgCream = Color.parseColor("#FFF8E1")
        val panelCream = Color.parseColor("#FFFDF5")
        val navy = Color.parseColor("#0F3D6E")
        val maroon = Color.parseColor("#8B1E1E")
        val gold = Color.parseColor("#D99A26")
        val goldLight = Color.parseColor("#FCE29A")
        val borderBrown = Color.parseColor("#8C5A2B")
        val ink = Color.parseColor("#1E293B")

        canvas.drawColor(bgCream)

        canvas.save()
        canvas.translate(0f, a4Height.toFloat())
        canvas.rotate(-90f)

        val spreadW = a4Height.toFloat() // 842f
        val spreadH = a4Width.toFloat()  // 595f
        val midX = spreadW / 2f          // 421f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Center Fold Line
        strokePaint.color = borderBrown
        strokePaint.strokeWidth = 1.2f
        strokePaint.pathEffect = DashPathEffect(floatArrayOf(6f, 5f), 0f)
        canvas.drawLine(midX, 16f, midX, spreadH - 16f, strokePaint)
        strokePaint.pathEffect = null

        fillPaint.color = bgCream
        canvas.drawRect(midX - 10f, spreadH / 2f - 34f, midX + 10f, spreadH / 2f + 34f, fillPaint)
        canvas.save()
        canvas.rotate(90f, midX, spreadH / 2f)
        textPaint.color = borderBrown
        textPaint.textSize = 8f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("FOLD HERE", midX, spreadH / 2f + 3f, textPaint)
        canvas.restore()

        fun drawDecorativePanelFrame(left: Float, top: Float, right: Float, bottom: Float) {
            fillPaint.color = panelCream
            canvas.drawRect(left, top, right, bottom, fillPaint)

            strokePaint.color = navy
            strokePaint.strokeWidth = 2.6f
            canvas.drawRect(left, top, right, bottom, strokePaint)

            strokePaint.color = gold
            strokePaint.strokeWidth = 1.2f
            canvas.drawRect(left + 6f, top + 6f, right - 6f, bottom - 6f, strokePaint)

            val c = 10f
            fillPaint.color = gold
            canvas.drawRect(left + 3f, top + 3f, left + 3f + c, top + 3f + c, fillPaint)
            canvas.drawRect(right - 3f - c, top + 3f, right - 3f, top + 3f + c, fillPaint)
            canvas.drawRect(left + 3f, bottom - 3f - c, left + 3f + c, bottom - 3f, fillPaint)
            canvas.drawRect(right - 3f - c, bottom - 3f - c, right - 3f, bottom - 3f, fillPaint)
        }

        // ==================== LEFT PANEL: BACK COVER (GRADATION & REMARKS) ====================
        val lLeft = 18f
        val lRight = midX - 16f
        val pTop = 18f
        val pBottom = spreadH - 18f
        val lCx = (lLeft + lRight) / 2f

        drawDecorativePanelFrame(lLeft, pTop, lRight, pBottom)

        val tblLeft = lLeft + 18f
        val tblRight = lRight - 18f
        val tblW = tblRight - tblLeft
        val col1X = tblLeft + tblW * 0.30f
        val col2X = tblLeft + tblW * 0.50f

        val y = pTop + 26f
        fillPaint.color = gold
        canvas.drawRect(tblLeft, y, tblRight, y + 26f, fillPaint)
        textPaint.color = maroon
        textPaint.textSize = 13f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("GRADATION & REMARKS", lCx, y + 17.5f, textPaint)

        val subTop = y + 26f
        fillPaint.color = goldLight
        canvas.drawRect(tblLeft, subTop, tblRight, subTop + 22f, fillPaint)
        textPaint.color = maroon
        textPaint.textSize = 9.5f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("Mark Range %", (tblLeft + col1X) / 2f, subTop + 14.5f, textPaint)
        canvas.drawText("Grade", (col1X + col2X) / 2f, subTop + 14.5f, textPaint)
        canvas.drawText("Remark", (col2X + tblRight) / 2f, subTop + 14.5f, textPaint)

        val gradeRows = listOf(
            Triple("90 - 100", "AA", "Extraordinary/Outstanding"),
            Triple("80 - 89", "A+", "Excellent"),
            Triple("60 - 79", "A", "Very Good"),
            Triple("45 - 59", "B+", "Good"),
            Triple("35 - 44", "B", "Satisfactory"),
            Triple("25 - 34", "C", "Marginal"),
            Triple("00 - 24", "D", "Very Weak")
        )

        var rowY = subTop + 22f
        val rowH = 22f
        strokePaint.color = maroon
        strokePaint.strokeWidth = 0.9f

        for ((range, grade, remark) in gradeRows) {
            textPaint.color = ink
            textPaint.textSize = 9.5f
            textPaint.typeface = Typeface.DEFAULT
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(range, (tblLeft + col1X) / 2f, rowY + 15f, textPaint)
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(grade, (col1X + col2X) / 2f, rowY + 15f, textPaint)
            textPaint.typeface = Typeface.DEFAULT
            canvas.drawText(remark, (col2X + tblRight) / 2f, rowY + 15f, textPaint)
            canvas.drawLine(tblLeft, rowY + rowH, tblRight, rowY + rowH, strokePaint)
            rowY += rowH
        }

        canvas.drawRect(tblLeft, y, tblRight, rowY, strokePaint)
        canvas.drawLine(tblLeft, subTop, tblRight, subTop, strokePaint)
        canvas.drawLine(tblLeft, subTop + 22f, tblRight, subTop + 22f, strokePaint)
        canvas.drawLine(col1X, subTop, col1X, rowY, strokePaint)
        canvas.drawLine(col2X, subTop, col2X, rowY, strokePaint)

        var sy = rowY + 24f
        textPaint.color = maroon
        textPaint.textSize = 11f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSkewX = -0.18f
        canvas.drawText("\"Strength is life weakness is death\"", lCx, sy, textPaint)
        textPaint.textSkewX = 0f

        sy += 20f
        textPaint.color = maroon
        textPaint.textSize = 10.5f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("SUGGESTIONS TO THE PARENTS :", lCx, sy, textPaint)

        val suggestions = listOf(
            "1. The object of the Progress Report is to keep the parents in touch with the student's progress.",
            "2. Parents or Guardians are requested to go through & sign the Progress Report.",
            "3. The Progress Report should be returned to School within three days from the date of issue without fail.",
            "4. Rs. 50/- have to be paid for loss of this Progress Report.",
            "5. No Pupil shall be eligible for promotion unless he/she attends at least 75% of the total number of working days of school in the whole year."
        )

        sy += 18f
        textPaint.color = ink
        textPaint.textSize = 8.6f
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textAlign = Paint.Align.LEFT
        val maxTextW = tblW - 4f

        for (line in suggestions) {
            sy = drawWrappedText(canvas, line, tblLeft + 2f, sy, maxTextW, 11.5f, textPaint)
            sy += 5f
        }

        val prinY = pBottom - 34f
        strokePaint.color = ink
        strokePaint.strokeWidth = 1f
        canvas.drawLine(tblRight - 105f, prinY, tblRight - 8f, prinY, strokePaint)
        textPaint.color = ink
        textPaint.textSize = 9.5f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("PRINCIPAL", tblRight - 56f, prinY + 13f, textPaint)

        // ==================== RIGHT PANEL: FRONT COVER ====================
        val rLeft = midX + 16f
        val rRight = spreadW - 18f
        val rCx = (rLeft + rRight) / 2f

        drawDecorativePanelFrame(rLeft, pTop, rRight, pBottom)

        val schoolProfile = SchoolProfileHelper.load(context)
        val schoolTitleUpper = schoolProfile.schoolName.uppercase()

        // School Title
        textPaint.color = maroon
        textPaint.textSize = if (schoolTitleUpper.length > 26) 15f else 19f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(schoolTitleUpper, rCx, pTop + 30f, textPaint)

        strokePaint.color = gold
        strokePaint.strokeWidth = 1.2f
        canvas.drawLine(rLeft + 30f, pTop + 36f, rRight - 30f, pTop + 36f, strokePaint)

        // U-DISE (Left), Official School Logo (Center), Regd. No. (Right)
        val logoTop = pTop + 40f
        val logoMaxW = 104f
        val logoMaxH = 78f
        val metaY = logoTop + 33f

        textPaint.color = ink
        textPaint.textSize = 8.6f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("U-DISE -", rLeft + 62f, metaY, textPaint)
        canvas.drawText("19020311101", rLeft + 62f, metaY + 11.5f, textPaint)

        canvas.drawText("Regd. No. -", rRight - 64f, metaY, textPaint)
        textPaint.textSize = 7.8f
        canvas.drawText("IV-0702-00030/2026", rRight - 64f, metaY + 11.5f, textPaint)

        if (logoBitmap != null) {
            val scale = minOf(logoMaxW / logoBitmap.width.toFloat(), logoMaxH / logoBitmap.height.toFloat())
            val dw = logoBitmap.width * scale
            val dh = logoBitmap.height * scale
            val dst = RectF(
                rCx - dw / 2f,
                logoTop + (logoMaxH - dh) / 2f,
                rCx + dw / 2f,
                logoTop + (logoMaxH + dh) / 2f
            )
            canvas.drawBitmap(logoBitmap, null, dst, bmpPaint)
        } else {
            strokePaint.color = maroon
            strokePaint.strokeWidth = 2f
            canvas.drawCircle(rCx, logoTop + logoMaxH / 2f, 34f, strokePaint)
        }

        // Address & ESTD Pill
        var fy = logoTop + logoMaxH + 10f
        textPaint.color = ink
        textPaint.textSize = 9.2f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        if (schoolProfile.address.isNotBlank()) {
            val addrUpper = schoolProfile.address.uppercase()
            val addrParts = addrUpper.split(",", limit = 2)
            canvas.drawText(addrParts[0].trim().take(36), rCx, fy, textPaint)
            fy += 11.5f
            canvas.drawText(addrParts.getOrNull(1)?.trim()?.take(36).orEmpty(), rCx, fy, textPaint)
        } else {
            canvas.drawText("NETAJEE PARA, WARD NO-03", rCx, fy, textPaint)
            fy += 11.5f
            canvas.drawText("DHUPGURI : JALPAIGURI", rCx, fy, textPaint)
        }

        fy += 5f
        val pillW = 92f
        val pillH = 15.5f
        fillPaint.color = navy
        canvas.drawRoundRect(rCx - pillW / 2f, fy, rCx + pillW / 2f, fy + pillH, 8f, 8f, fillPaint)
        textPaint.color = Color.WHITE
        textPaint.textSize = 8.4f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("ESTD.- 1994", rCx, fy + 10.8f, textPaint)

        // Larger Middle Classroom Illustration
        val imgTop = fy + pillH + 5f
        val imgMaxW = 316f
        val imgMaxH = 196f
        if (classroomBitmap != null) {
            val scale = minOf(imgMaxW / classroomBitmap.width.toFloat(), imgMaxH / classroomBitmap.height.toFloat())
            val dw = classroomBitmap.width * scale
            val dh = classroomBitmap.height * scale
            val dst = RectF(
                rCx - dw / 2f,
                imgTop + (imgMaxH - dh) / 2f,
                rCx + dw / 2f,
                imgTop + (imgMaxH + dh) / 2f
            )
            canvas.drawBitmap(classroomBitmap, null, dst, bmpPaint)
        }

        // REPORT CARD Ribbon Banner
        fy = imgTop + imgMaxH + 5f
        val ribW = 196f
        val ribH = 24f
        val ribLeft = rCx - ribW / 2f
        val ribRight = rCx + ribW / 2f

        val leftTail = Path().apply {
            moveTo(ribLeft - 14f, fy + 4f)
            lineTo(ribLeft + 6f, fy + 4f)
            lineTo(ribLeft + 6f, fy + ribH + 4f)
            lineTo(ribLeft - 14f, fy + ribH + 4f)
            lineTo(ribLeft - 7f, fy + ribH / 2f + 4f)
            close()
        }
        val rightTail = Path().apply {
            moveTo(ribRight + 14f, fy + 4f)
            lineTo(ribRight - 6f, fy + 4f)
            lineTo(ribRight - 6f, fy + ribH + 4f)
            lineTo(ribRight + 14f, fy + ribH + 4f)
            lineTo(ribRight + 7f, fy + ribH / 2f + 4f)
            close()
        }
        fillPaint.color = gold
        canvas.drawPath(leftTail, fillPaint)
        canvas.drawPath(rightTail, fillPaint)
        strokePaint.color = maroon
        strokePaint.strokeWidth = 1.1f
        canvas.drawPath(leftTail, strokePaint)
        canvas.drawPath(rightTail, strokePaint)

        fillPaint.color = goldLight
        canvas.drawRect(ribLeft, fy, ribRight, fy + ribH, fillPaint)
        strokePaint.color = maroon
        strokePaint.strokeWidth = 1.3f
        canvas.drawRect(ribLeft, fy, ribRight, fy + ribH, strokePaint)

        textPaint.color = maroon
        textPaint.textSize = 14.5f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("REPORT CARD", rCx, fy + 17f, textPaint)

        // SESSION - <Year>
        fy += ribH + 13f
        textPaint.color = maroon
        textPaint.textSize = 11.5f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("SESSION - $academicYear", rCx, fy, textPaint)

        // ==================== COMPACT BOLD STUDENT DETAILS BOX ====================
        val boxLeft = rLeft + 16f
        val boxRight = rRight - 16f
        val boxTop = fy + 6f
        val boxBottom = pBottom - 14f

        fillPaint.color = Color.parseColor("#FFFDF2")
        canvas.drawRoundRect(boxLeft, boxTop, boxRight, boxBottom, 10f, 10f, fillPaint)
        strokePaint.color = maroon
        strokePaint.strokeWidth = 1.3f
        canvas.drawRoundRect(boxLeft, boxTop, boxRight, boxBottom, 10f, 10f, strokePaint)

        // Student Passport Photo Frame (top-right inside Student Details Box)
        val photoW = 62f
        val photoH = 74f
        val photoRight = boxRight - 10f
        val photoLeft = photoRight - photoW
        val photoTop = boxTop + 8f
        val photoBottom = photoTop + photoH
        val photoRect = RectF(photoLeft, photoTop, photoRight, photoBottom)

        fillPaint.color = Color.WHITE
        canvas.drawRect(photoRect, fillPaint)
        if (studentPhotoBitmap != null) {
            val innerRect = RectF(photoLeft + 1.5f, photoTop + 1.5f, photoRight - 1.5f, photoBottom - 1.5f)
            drawCenterCroppedBitmap(canvas, studentPhotoBitmap, innerRect, bmpPaint)
        } else {
            textPaint.color = Color.parseColor("#94A3B8")
            textPaint.textSize = 8f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("STUDENT", photoRect.centerX(), photoRect.centerY() - 3f, textPaint)
            canvas.drawText("PHOTO", photoRect.centerX(), photoRect.centerY() + 8f, textPaint)
        }
        strokePaint.color = maroon
        strokePaint.strokeWidth = 1.1f
        canvas.drawRect(photoRect, strokePaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
            pathEffect = DashPathEffect(floatArrayOf(2f, 2f), 0f)
        }
        val bLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textSize = 9.6f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        val bValPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navy
            textSize = 10.2f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }

        val bx1 = boxLeft + 12f
        val textMaxRightBesidePhoto = photoLeft - 8f
        val bxEnd = boxRight - 10f

        // Compact line spacing (22pt between top 3 lines; 4th line sits cleanly below photo)
        val y1 = boxTop + 23f
        val y2 = y1 + 23f
        val y3 = y2 + 23f
        val y4 = maxOf(y3 + 25f, photoBottom + 14f)

        // Row 1: Student Name
        canvas.drawText("Name :", bx1, y1, bLabelPaint)
        val nameLineStart = bx1 + bLabelPaint.measureText("Name :") + 4f
        canvas.drawLine(nameLineStart, y1 + 2f, textMaxRightBesidePhoto, y1 + 2f, dotPaint)
        drawFittingText(
            canvas, student.fullName.uppercase(),
            nameLineStart + 3f, y1 - 1f, textMaxRightBesidePhoto - nameLineStart - 4f, bValPaint
        )

        // Row 2: Father's Name
        canvas.drawText("Father's Name :", bx1, y2, bLabelPaint)
        val fatherLineStart = bx1 + bLabelPaint.measureText("Father's Name :") + 4f
        canvas.drawLine(fatherLineStart, y2 + 2f, textMaxRightBesidePhoto, y2 + 2f, dotPaint)
        drawFittingText(
            canvas, student.fatherName.uppercase(),
            fatherLineStart + 3f, y2 - 1f, textMaxRightBesidePhoto - fatherLineStart - 4f, bValPaint
        )

        // Row 3: Mother's Name
        canvas.drawText("Mother's Name :", bx1, y3, bLabelPaint)
        val motherLineStart = bx1 + bLabelPaint.measureText("Mother's Name :") + 4f
        canvas.drawLine(motherLineStart, y3 + 2f, textMaxRightBesidePhoto, y3 + 2f, dotPaint)
        drawFittingText(
            canvas, student.motherName.uppercase(),
            motherLineStart + 3f, y3 - 1f, textMaxRightBesidePhoto - motherLineStart - 4f, bValPaint
        )

        // Row 4: Class, [Section if present], and Roll No. on a single line
        val hasSection = student.section.isNotBlank()
        val lineW = bxEnd - bx1
        if (hasSection) {
            val secStart = bx1 + lineW * 0.45f
            val rollStart = bx1 + lineW * 0.72f

            canvas.drawText("Class :", bx1, y4, bLabelPaint)
            val clsLineStart = bx1 + 36f
            canvas.drawLine(clsLineStart, y4 + 2f, secStart - 8f, y4 + 2f, dotPaint)
            drawFittingText(
                canvas, student.className.uppercase(),
                clsLineStart + 3f, y4 - 1f, (secStart - 10f) - clsLineStart, bValPaint
            )

            canvas.drawText("Section :", secStart, y4, bLabelPaint)
            val secLineStart = secStart + 46f
            canvas.drawLine(secLineStart, y4 + 2f, rollStart - 8f, y4 + 2f, dotPaint)
            drawFittingText(
                canvas, student.section.uppercase(),
                secLineStart + 3f, y4 - 1f, (rollStart - 10f) - secLineStart, bValPaint
            )

            canvas.drawText("Roll No. :", rollStart, y4, bLabelPaint)
            val rollLineStart = rollStart + 48f
            canvas.drawLine(rollLineStart, y4 + 2f, bxEnd, y4 + 2f, dotPaint)
            drawFittingText(
                canvas, student.rollNo.toString(),
                rollLineStart + 3f, y4 - 1f, bxEnd - rollLineStart - 2f, bValPaint
            )
        } else {
            val rollStart = bx1 + lineW * 0.62f

            canvas.drawText("Class :", bx1, y4, bLabelPaint)
            val clsLineStart = bx1 + 36f
            canvas.drawLine(clsLineStart, y4 + 2f, rollStart - 12f, y4 + 2f, dotPaint)
            drawFittingText(
                canvas, student.className.uppercase(),
                clsLineStart + 4f, y4 - 1f, (rollStart - 14f) - clsLineStart, bValPaint
            )

            canvas.drawText("Roll No. :", rollStart, y4, bLabelPaint)
            val rollLineStart = rollStart + 48f
            canvas.drawLine(rollLineStart, y4 + 2f, bxEnd, y4 + 2f, dotPaint)
            drawFittingText(
                canvas, student.rollNo.toString(),
                rollLineStart + 4f, y4 - 1f, bxEnd - rollLineStart - 2f, bValPaint
            )
        }

        canvas.restore()
    }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        x: Float,
        startY: Float,
        maxWidth: Float,
        lineHeight: Float,
        paint: Paint
    ): Float {
        val words = text.split(" ")
        var line = ""
        var y = startY
        for (word in words) {
            val test = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(test) <= maxWidth) {
                line = test
            } else {
                canvas.drawText(line, x, y, paint)
                y += lineHeight
                line = word
            }
        }
        if (line.isNotEmpty()) {
            canvas.drawText(line, x, y, paint)
            y += lineHeight
        }
        return y
    }

    private fun drawPageTwo(
        canvas: Canvas,
        student: Student,
        results: List<ExamResult>,
        subjects: List<ExamSubject>,
        highestBySubject: Map<String, Int>,
        summary: StudentExamSummary?,
        computedPosition: String,
        academicYear: Int
    ) {
        canvas.drawColor(Color.WHITE)

        val borderRed = Color.parseColor("#C81E1E")
        val headerTint = Color.parseColor("#E8F1F8")
        val softTint = Color.parseColor("#F1F7FC")
        val navyText = Color.parseColor("#0F2942")
        val maroon = Color.parseColor("#8B1E1E")
        val inkText = Color.parseColor("#0F172A")
        val passGreen = Color.parseColor("#15803D")

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderRed
            style = Paint.Style.STROKE
            strokeWidth = 1.1f
        }
        val redDashLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderRed
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navyText
            style = Paint.Style.FILL
        }
        val markBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkText
            style = Paint.Style.FILL
            typeface = Typeface.DEFAULT_BOLD
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }

        val xSub = 24f
        val xFull = 142f
        val xPass = 180f
        val xT1 = 218f
        val xT2 = 262f
        val xT3W = 306f
        val xT3O = 350f
        val xT3Tot = 394f
        val xTotal = 438f
        val xHigh = 483f
        val xGrade = 531f
        val xEnd = 571f

        val colXs = listOf(xSub, xFull, xPass, xT1, xT2, xT3W, xT3O, xT3Tot, xTotal, xHigh, xGrade, xEnd)

        val schoolProfile = SchoolProfileHelper.load(context)
        val schoolTitleUpper = schoolProfile.schoolName.uppercase()
        val addrLine = if (schoolProfile.address.isNotBlank()) {
            "${schoolProfile.address.uppercase()}  •  ESTD.- 1994"
        } else {
            "NETAJEE PARA, WARD NO-03, DHUPGURI : JALPAIGURI  •  ESTD.- 1994"
        }

        // ==================== SCHOOL DETAILS HEADER (PAGE 2) ====================
        val centerX = a4Width / 2f
        textPaint.color = maroon
        textPaint.textSize = if (schoolTitleUpper.length > 28) 13.5f else 16f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(schoolTitleUpper, centerX, 32f, textPaint)

        textPaint.color = navyText
        textPaint.textSize = 8.8f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(addrLine.take(72), centerX, 45f, textPaint)

        textPaint.color = inkText
        textPaint.textSize = 8.2f
        textPaint.typeface = Typeface.DEFAULT
        canvas.drawText(
            "U-DISE: 19020311101   |   Regd. No.: IV-0702-00030/2026   |   SESSION: $academicYear",
            centerX, 56f, textPaint
        )

        val headerRulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navyText
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        canvas.drawLine(xSub, 63f, xEnd, 63f, headerRulePaint)

        // Student Details Strip
        textPaint.color = navyText
        textPaint.textSize = 9.8f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("Name: ${student.fullName.uppercase().take(34)}", xSub, 78f, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Class: ${student.displayClass}   |   Roll: ${student.rollNo}", xEnd, 78f, textPaint)

        // ==================== 3-TERM MARKSHEET TABLE ====================
        val tableTop = 87f
        val headerH = 50f
        val midHeaderY = tableTop + 25f

        fillPaint.color = headerTint
        canvas.drawRect(xSub, tableTop, xEnd, tableTop + headerH, fillPaint)

        textPaint.color = navyText
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER

        fun drawTwoLineCenter(l1: String, l2: String, x1: Float, x2: Float, yTop: Float, h: Float, size: Float) {
            textPaint.textSize = size
            val cx = (x1 + x2) / 2f
            if (l2.isBlank()) {
                canvas.drawText(l1, cx, yTop + h / 2f + size * 0.35f, textPaint)
            } else {
                canvas.drawText(l1, cx, yTop + h * 0.40f, textPaint)
                canvas.drawText(l2, cx, yTop + h * 0.72f, textPaint)
            }
        }

        drawTwoLineCenter("SUBJECT", "", xSub, xFull, tableTop, headerH, 9.5f)
        drawTwoLineCenter("Full", "Marks", xFull, xPass, tableTop, headerH, 8.5f)
        drawTwoLineCenter("Pass", "Marks", xPass, xT1, tableTop, headerH, 8.5f)
        val t1Vals = subjects.filter { it.hasTerm1 }.map { it.maxTerm1 }.distinct()
        val t2Vals = subjects.filter { it.hasTerm2 }.map { it.maxTerm2 }.distinct()
        val t3Std = subjects.filter { it.hasTerm3Written && it.hasTerm3Oral && !it.term3WrittenLabel.equals("Drill", true) }
        val t3WVals = t3Std.map { it.maxTerm3Written }.distinct()
        val t3OVals = t3Std.map { it.maxTerm3Oral }.distinct()
        val t1Sub = if (t1Vals.size == 1) "(${t1Vals[0]})" else if (subjects.isEmpty()) "(20)" else ""
        val t2Sub = if (t2Vals.size == 1) "(${t2Vals[0]})" else if (subjects.isEmpty()) "(30)" else ""
        val t3Sub = if (t3WVals.size == 1 && t3OVals.size == 1) {
            "(${t3WVals[0]}+${t3OVals[0]}=${t3WVals[0] + t3OVals[0]})"
        } else if (subjects.isEmpty()) "(40+10=50)" else ""

        drawTwoLineCenter("1st Term", t1Sub, xT1, xT2, tableTop, headerH, 8.2f)
        drawTwoLineCenter("2nd Term", t2Sub, xT2, xT3W, tableTop, headerH, 8.2f)

        drawTwoLineCenter("3rd Term", t3Sub, xT3W, xTotal, tableTop, 25f, 8.2f)
        drawTwoLineCenter("Written", "", xT3W, xT3O, midHeaderY, 25f, 7.6f)
        drawTwoLineCenter("Oral/", "Practical", xT3O, xT3Tot, midHeaderY, 25f, 7.2f)
        drawTwoLineCenter("Total", "", xT3Tot, xTotal, midHeaderY, 25f, 7.6f)

        drawTwoLineCenter("Total", "", xTotal, xHigh, tableTop, headerH, 9f)
        drawTwoLineCenter("Highest", "Marks", xHigh, xGrade, tableTop, headerH, 8.2f)
        drawTwoLineCenter("Grade", "", xGrade, xEnd, tableTop, headerH, 9f)

        val subjectMap = subjects.associateBy { it.subjectName.trim().lowercase() }
        val resultMap = results.associateBy { it.subjectName.trim().lowercase() }
        val orderedKeys = if (subjects.isNotEmpty()) {
            subjects.map { it.subjectName.trim().lowercase() } +
                results.map { it.subjectName.trim().lowercase() }.filter { it !in subjectMap }
        } else {
            results.map { it.subjectName.trim().lowercase() }
        }.distinct()

        val rowCount = orderedKeys.size.coerceAtLeast(1)
        val rowH = if (rowCount <= 11) 33f else (363f / rowCount).coerceIn(22f, 33f)
        val totalRowH = 30f
        val bodyTop = tableTop + headerH
        val bodyBottom = bodyTop + rowCount * rowH
        val tableBottom = bodyBottom + totalRowH

        fillPaint.color = softTint
        canvas.drawRect(xSub, bodyTop, xT1, tableBottom, fillPaint)

        canvas.save()
        canvas.clipRect(xSub, bodyTop, xEnd, bodyBottom)
        canvas.rotate(-42f, (xSub + xEnd) / 2f, (bodyTop + bodyBottom) / 2f)
        val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(36, 71, 85, 105)
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(schoolTitleUpper.take(28), (xSub + xEnd) / 2f, (bodyTop + bodyBottom) / 2f + 12f, wmPaint)
        canvas.restore()

        var curY = bodyTop
        var grandFull = 0
        var grandPass = 0
        var grandObt = 0
        var allEnteredPassed = true
        var enteredSubjectsCount = 0
        var missingSubjectsCount = 0

        for (key in orderedKeys) {
            val cfg = subjectMap[key]
            val res = resultMap[key]

            val subName = cfg?.subjectName ?: res?.subjectName ?: ""
            val fullM = cfg?.fullMarks ?: res?.fullMarks ?: 100
            val passM = cfg?.passMarks ?: res?.passMarks ?: (fullM * 40 / 100)

            val hasT1 = cfg?.hasTerm1 ?: ((res?.term1Marks ?: 0) > 0)
            val hasT2 = cfg?.hasTerm2 ?: ((res?.term2Marks ?: 0) > 0)
            val hasT3W = cfg?.hasTerm3Written ?: true
            val hasT3O = cfg?.hasTerm3Oral ?: ((res?.term3OralMarks ?: 0) > 0)

            val isMissing = (res == null)
            val t1 = if (!hasT1 || res == null) 0 else res.term1Marks
            val t2 = if (!hasT2 || res == null) 0 else res.term2Marks
            val t3w = if (!hasT3W || res == null) 0 else if (res.term3WrittenMarks > 0) res.term3WrittenMarks else res.writtenMarks
            val t3o = if (!hasT3O || res == null) 0 else if (res.term3OralMarks > 0) res.term3OralMarks else res.oralMarks
            val t3Tot = t3w + t3o
            val rowTot = t1 + t2 + t3Tot
            val rowHigh = highestBySubject[key] ?: if (isMissing) 0 else rowTot
            val rowGrade = if (isMissing) "—" else GradeCalculator.calculate(rowTot, fullM).grade

            if (isMissing) {
                missingSubjectsCount++
            } else {
                enteredSubjectsCount++
                if (rowTot < passM) allEnteredPassed = false
                grandFull += fullM
                grandPass += passM
                grandObt += rowTot
            }

            val cy = curY + rowH / 2f + 4f

            // Subject name
            textPaint.color = navyText
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.textAlign = Paint.Align.CENTER
            if (subName.length > 15 && subName.contains(" ")) {
                val mid = subName.indexOf(" ", subName.length / 3).takeIf { it > 0 } ?: subName.indexOf(" ")
                val l1 = subName.substring(0, mid)
                val l2 = subName.substring(mid + 1)
                textPaint.textSize = 8.4f
                canvas.drawText(l1, (xSub + xFull) / 2f, curY + rowH * 0.42f, textPaint)
                canvas.drawText(l2, (xSub + xFull) / 2f, curY + rowH * 0.72f, textPaint)
            } else {
                textPaint.textSize = 9f
                canvas.drawText(subName.take(18), (xSub + xFull) / 2f, cy, textPaint)
            }

            // Full Marks & Pass Marks (BOLD)
            markBoldPaint.color = inkText
            markBoldPaint.textSize = 9.8f
            canvas.drawText(fullM.toString(), (xFull + xPass) / 2f, cy, markBoldPaint)
            canvas.drawText(passM.toString(), (xPass + xT1) / 2f, cy, markBoldPaint)

            fun drawCellOrDash(enabled: Boolean, value: Int, x1: Float, x2: Float, subLabel: String? = null) {
                val cx = (x1 + x2) / 2f
                if (!enabled) {
                    val midY = curY + rowH / 2f
                    canvas.drawLine(x1 + 9f, midY, x2 - 9f, midY, redDashLinePaint)
                } else if (isMissing) {
                    markBoldPaint.color = Color.parseColor("#94A3B8")
                    markBoldPaint.textSize = 9.8f
                    canvas.drawText("—", cx, cy, markBoldPaint)
                } else {
                    if (!subLabel.isNullOrBlank()) {
                        textPaint.color = navyText
                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        textPaint.textSize = 7.0f
                        canvas.drawText(subLabel, cx, curY + 10f, textPaint)
                        markBoldPaint.color = inkText
                        markBoldPaint.textSize = 9.4f
                        canvas.drawText(value.toString(), cx, curY + rowH - 6f, markBoldPaint)
                    } else {
                        markBoldPaint.color = inkText
                        markBoldPaint.textSize = 9.8f
                        canvas.drawText(value.toString(), cx, cy, markBoldPaint)
                    }
                }
            }

            val isDrillRow = subName.lowercase().contains("drill") || subName.lowercase().contains("work")
            drawCellOrDash(hasT1, t1, xT1, xT2)
            drawCellOrDash(hasT2, t2, xT2, xT3W)
            drawCellOrDash(hasT3W, t3w, xT3W, xT3O, if (isDrillRow) "Drill" else null)
            drawCellOrDash(hasT3O, t3o, xT3O, xT3Tot, if (isDrillRow) "W.E." else null)

            if (isMissing) {
                markBoldPaint.color = Color.parseColor("#94A3B8")
                markBoldPaint.textSize = 9.8f
                canvas.drawText("—", (xT3Tot + xTotal) / 2f, cy, markBoldPaint)
                canvas.drawText("—", (xTotal + xHigh) / 2f, cy, markBoldPaint)
                canvas.drawText(if (rowHigh > 0) rowHigh.toString() else "—", (xHigh + xGrade) / 2f, cy, markBoldPaint)
                canvas.drawText("—", (xGrade + xEnd) / 2f, cy, markBoldPaint)
            } else {
                markBoldPaint.color = inkText
                markBoldPaint.textSize = 9.8f
                canvas.drawText(t3Tot.toString(), (xT3Tot + xTotal) / 2f, cy, markBoldPaint)

                markBoldPaint.color = navyText
                markBoldPaint.textSize = 10f
                canvas.drawText(rowTot.toString(), (xTotal + xHigh) / 2f, cy, markBoldPaint)

                markBoldPaint.color = inkText
                markBoldPaint.textSize = 9.8f
                canvas.drawText(maxOf(rowHigh, rowTot).toString(), (xHigh + xGrade) / 2f, cy, markBoldPaint)

                markBoldPaint.color = navyText
                markBoldPaint.textSize = 10f
                canvas.drawText(rowGrade, (xGrade + xEnd) / 2f, cy, markBoldPaint)
            }

            canvas.drawLine(xSub, curY + rowH, xEnd, curY + rowH, linePaint)
            curY += rowH
        }

        // ==================== TOTAL ROW (RED LINES FOR 3 TERMS, HIGHEST & GRADE) ====================
        val overallRes = GradeCalculator.calculate(grandObt, grandFull)
        val amberWarn = Color.parseColor("#B45309")
        val isFullyPassed = enteredSubjectsCount > 0 && missingSubjectsCount == 0 && allEnteredPassed && grandObt >= grandPass
        val resultLabel: String
        val resultColor: Int
        when {
            enteredSubjectsCount == 0 -> {
                resultLabel = "PENDING"
                resultColor = amberWarn
            }
            !allEnteredPassed || grandObt < grandPass -> {
                resultLabel = "FAILED"
                resultColor = borderRed
            }
            missingSubjectsCount > 0 -> {
                resultLabel = "INCOMPLETE"
                resultColor = amberWarn
            }
            else -> {
                resultLabel = "PASSED"
                resultColor = passGreen
            }
        }
        val totY = bodyBottom + totalRowH / 2f + 4f
        val totMidY = bodyBottom + totalRowH / 2f

        markBoldPaint.color = navyText
        markBoldPaint.textSize = 10.5f
        canvas.drawText("TOTAL", (xSub + xFull) / 2f, totY, markBoldPaint)

        markBoldPaint.textSize = 10f
        canvas.drawText(grandFull.toString(), (xFull + xPass) / 2f, totY, markBoldPaint)
        canvas.drawText(grandPass.toString(), (xPass + xT1) / 2f, totY, markBoldPaint)
        canvas.drawText(grandObt.toString(), (xTotal + xHigh) / 2f, totY, markBoldPaint)

        fun drawRedCellLine(x1: Float, x2: Float) {
            canvas.drawLine(x1 + 8f, totMidY, x2 - 8f, totMidY, redDashLinePaint)
        }
        drawRedCellLine(xT1, xT2)
        drawRedCellLine(xT2, xT3W)
        drawRedCellLine(xT3W, xT3O)
        drawRedCellLine(xT3O, xT3Tot)
        drawRedCellLine(xT3Tot, xTotal)
        drawRedCellLine(xHigh, xGrade)
        drawRedCellLine(xGrade, xEnd)

        canvas.drawRect(xSub, tableTop, xEnd, tableBottom, linePaint)
        canvas.drawLine(xSub, bodyTop, xEnd, bodyTop, linePaint)
        canvas.drawLine(xT3W, midHeaderY, xTotal, midHeaderY, linePaint)
        for (x in colXs) {
            val topY = if (x == xT3O || x == xT3Tot) midHeaderY else tableTop
            canvas.drawLine(x, topY, x, tableBottom, linePaint)
        }

        // ==================== 3 SUMMARY BOXES: RESULT | PERCENTAGE | OVERALL GRADE ====================
        val sumTop = tableBottom + 12f
        val sumHeaderH = 19f
        val sumValH = 29f
        val sumBottom = sumTop + sumHeaderH + sumValH
        val boxGap = 10f
        val boxW = (xEnd - xSub - boxGap * 2f) / 3f

        val showOverallScore = grandFull > 0 && missingSubjectsCount == 0
        val pctLabel = if (showOverallScore) GradeCalculator.formatPercentage(overallRes.percentage) else "—"
        val gradeLabel = if (showOverallScore) "${overallRes.grade} (${overallRes.remark.substringBefore("/")})" else "—"

        val summaryBoxes = listOf(
            Triple("RESULT", resultLabel, resultColor),
            Triple("PERCENTAGE", pctLabel, navyText),
            Triple("OVERALL GRADE", gradeLabel, maroon)
        )

        val boxBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navyText
            style = Paint.Style.STROKE
            strokeWidth = 1.1f
        }

        summaryBoxes.forEachIndexed { i, (header, value, valColor) ->
            val bx1 = xSub + i * (boxW + boxGap)
            val bx2 = bx1 + boxW
            val bCx = (bx1 + bx2) / 2f

            fillPaint.color = headerTint
            canvas.drawRect(bx1, sumTop, bx2, sumTop + sumHeaderH, fillPaint)
            fillPaint.color = Color.WHITE
            canvas.drawRect(bx1, sumTop + sumHeaderH, bx2, sumBottom, fillPaint)

            canvas.drawRect(bx1, sumTop, bx2, sumBottom, boxBorderPaint)
            canvas.drawLine(bx1, sumTop + sumHeaderH, bx2, sumTop + sumHeaderH, boxBorderPaint)

            textPaint.color = navyText
            textPaint.textSize = 8.8f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(header, bCx, sumTop + 13f, textPaint)

            markBoldPaint.color = valColor
            markBoldPaint.textSize = if (i == 2 && value.length > 14) 10.5f else 12.5f
            canvas.drawText(value, bCx, sumTop + sumHeaderH + 19.5f, markBoldPaint)
        }

        // ==================== EVALUATION CARD (NO DOTTED LINES) + 3 SIGNATURES ====================
        val footerTop = sumBottom + 16f
        val progressVal = summary?.progress?.ifBlank { overallRes.remark } ?: overallRes.remark
        val attendanceVal = summary?.attendance?.ifBlank { "Regular" } ?: "Regular"
        val characterVal = summary?.character?.ifBlank { "Good" } ?: "Good"
        val autoPos = if (isFullyPassed) computedPosition else ""
        val positionVal = summary?.positionInClass?.ifBlank { autoPos } ?: autoPos
        val remarksVal = summary?.remarks.orEmpty()

        val evalLeft = xSub
        val evalSplit = xSub + 116f
        val evalRight = 348f
        val evalRowH = 29f

        val evalRows = listOf(
            "Progress" to progressVal,
            "Attendance" to attendanceVal,
            "Character" to characterVal,
            "Position in Class" to positionVal,
            "Remarks" to remarksVal
        )
        val evalBottom = footerTop + evalRows.size * evalRowH

        // Soft background for label column
        fillPaint.color = softTint
        canvas.drawRect(evalLeft, footerTop, evalSplit, evalBottom, fillPaint)
        fillPaint.color = Color.WHITE
        canvas.drawRect(evalSplit, footerTop, evalRight, evalBottom, fillPaint)

        val evalGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            style = Paint.Style.STROKE
            strokeWidth = 0.9f
        }

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navyText
            textSize = 9.8f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkText
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }

        var ey = footerTop
        evalRows.forEachIndexed { idx, (label, value) ->
            val textY = ey + evalRowH / 2f + 3.5f
            canvas.drawText(label, evalLeft + 10f, textY, labelPaint)
            if (value.isNotBlank()) {
                drawFittingText(
                    canvas, value,
                    evalSplit + 10f, textY, (evalRight - evalSplit) - 18f,
                    valPaint, defaultSize = 10f, minSize = 8f
                )
            }
            if (idx < evalRows.lastIndex) {
                canvas.drawLine(evalLeft, ey + evalRowH, evalRight, ey + evalRowH, evalGridPaint)
            }
            ey += evalRowH
        }

        // Crisp outer frame & vertical divider for Evaluation Card
        canvas.drawLine(evalSplit, footerTop, evalSplit, evalBottom, evalGridPaint)
        canvas.drawRect(evalLeft, footerTop, evalRight, evalBottom, boxBorderPaint)

        // Right-side 3 Signature Blocks aligned evenly with Evaluation Card height
        val sigLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navyText
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        val sigLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navyText
            textSize = 9.8f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        val sigX1 = 382f
        val sigX2 = 564f
        val sigCx = (sigX1 + sigX2) / 2f

        val sig1Y = footerTop + 26f
        canvas.drawLine(sigX1, sig1Y, sigX2, sig1Y, sigLinePaint)
        canvas.drawText("Sign. of Class Teacher", sigCx, sig1Y + 13f, sigLabelPaint)

        val sig2Y = footerTop + 78f
        canvas.drawLine(sigX1, sig2Y, sigX2, sig2Y, sigLinePaint)
        canvas.drawText("Sign. of Guardian", sigCx, sig2Y + 13f, sigLabelPaint)

        val sig3Y = footerTop + 130f
        canvas.drawLine(sigX1, sig3Y, sigX2, sig3Y, sigLinePaint)
        canvas.drawText("Sign. of Principal", sigCx, sig3Y + 13f, sigLabelPaint)
    }
}
