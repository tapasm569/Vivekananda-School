package com.vidyamandir.schoolmanager.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.google.firebase.database.Exclude
import com.google.firebase.database.IgnoreExtraProperties
import com.google.firebase.database.PropertyName

@IgnoreExtraProperties
@Entity(tableName = "classes")
data class SchoolClass(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val className: String = "",
    val monthlyFee: Double = 0.0,
    val hasSections: Boolean = false,
    val sections: String = "",
    @ColumnInfo(defaultValue = "''")
    val subjects: String = "",
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
) {
    @Exclude
    fun getDisplayUnits(): List<Pair<String, String>> {
        if (!hasSections || sections.isBlank()) {
            return listOf(Pair(className, ""))
        }
        return sections.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { sec -> Pair(className, sec) }
    }
}

@IgnoreExtraProperties
@Entity(tableName = "teachers")
data class Teacher(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "",
    val phone: String = "",
    val password: String = "",
    val photoUri: String? = null,
    @ColumnInfo(defaultValue = "'PUBLISH_RESULT'")
    val permissions: String = "PUBLISH_RESULT",
    @ColumnInfo(defaultValue = "''")
    val authUid: String = "",
    @ColumnInfo(defaultValue = "''")
    val authEmail: String = "",
    @ColumnInfo(defaultValue = "1")
    val authRevision: Int = 1,
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
)

@IgnoreExtraProperties
@Entity(tableName = "students")
data class Student(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val admissionNo: String = "",
    val fullName: String = "",
    val className: String = "",
    val section: String = "",
    val rollNo: Int = 1,
    val fatherName: String = "",
    val motherName: String = "",
    val parentPhone: String = "",
    val address: String = "",
    val photoUri: String? = null,
    val admissionMonth: Int = 1,
    @ColumnInfo(defaultValue = "2026")
    val admissionYear: Int = 2026,
    val monthlyFee: Double = 0.0,
    @get:PropertyName("isActive")
    @field:PropertyName("isActive")
    val isActive: Boolean = true,
    @ColumnInfo(defaultValue = "''")
    val feeHistory: String = "",
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
) {
    @get:Exclude
    val displayClass: String
        get() = if (section.isNotBlank()) "$className (Sec $section)" else className
}

@IgnoreExtraProperties
@Entity(tableName = "exams")
data class ExamDefinition(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val examName: String = "",
    val targetClass: String = "",
    val examDate: String = "",
    val academicYear: Int = 2026,
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
)

@IgnoreExtraProperties
@Entity(
    tableName = "exam_subjects",
    foreignKeys = [
        ForeignKey(
            entity = ExamDefinition::class,
            parentColumns = ["id"],
            childColumns = ["examId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["examId"])]
)
data class ExamSubject(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val examId: Long = 0,
    val subjectName: String = "",
    val fullMarks: Int = 100,
    val hasWritten: Boolean = true,
    val maxWritten: Int = 40,
    val hasOral: Boolean = true,
    val maxOral: Int = 10,
    val hasPractical: Boolean = false,
    val maxPractical: Int = 0,
    @ColumnInfo(defaultValue = "40")
    val passMarks: Int = 40,
    @ColumnInfo(defaultValue = "1")
    val hasTerm1: Boolean = true,
    @ColumnInfo(defaultValue = "20")
    val maxTerm1: Int = 20,
    @ColumnInfo(defaultValue = "1")
    val hasTerm2: Boolean = true,
    @ColumnInfo(defaultValue = "30")
    val maxTerm2: Int = 30,
    @ColumnInfo(defaultValue = "1")
    val hasTerm3Written: Boolean = true,
    @ColumnInfo(defaultValue = "40")
    val maxTerm3Written: Int = 40,
    @ColumnInfo(defaultValue = "1")
    val hasTerm3Oral: Boolean = true,
    @ColumnInfo(defaultValue = "10")
    val maxTerm3Oral: Int = 10,
    @ColumnInfo(defaultValue = "'Written'")
    val term3WrittenLabel: String = "Written",
    @ColumnInfo(defaultValue = "'Oral/Practical'")
    val term3OralLabel: String = "Oral/Practical",
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
)

@IgnoreExtraProperties
@Entity(
    tableName = "exam_results",
    foreignKeys = [
        ForeignKey(
            entity = Student::class,
            parentColumns = ["id"],
            childColumns = ["studentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["studentId"])]
)
data class ExamResult(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val studentId: Long = 0,
    val examName: String = "",
    val academicYear: Int = 2026,
    val subjectName: String = "",
    val fullMarks: Int = 100,
    val writtenMarks: Int = 0,
    val oralMarks: Int = 0,
    val practicalMarks: Int = 0,
    val grade: String = "",
    val submittedByTeacher: String = "Admin",
    val approvalStatus: String = "APPROVED",
    @ColumnInfo(defaultValue = "40")
    val passMarks: Int = 40,
    @ColumnInfo(defaultValue = "0")
    val term1Marks: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val term2Marks: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val term3WrittenMarks: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val term3OralMarks: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
) {
    @get:Exclude
    val term3Total: Int get() = term3WrittenMarks + term3OralMarks

    @get:Exclude
    val obtainedMarks: Int
        get() {
            val threeTerm = term1Marks + term2Marks + term3WrittenMarks + term3OralMarks
            return if (threeTerm > 0) threeTerm else (writtenMarks + oralMarks + practicalMarks)
        }
}

@IgnoreExtraProperties
@Entity(
    tableName = "student_exam_summaries",
    foreignKeys = [
        ForeignKey(
            entity = Student::class,
            parentColumns = ["id"],
            childColumns = ["studentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["studentId"])]
)
data class StudentExamSummary(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val studentId: Long = 0,
    val examName: String = "",
    val academicYear: Int = 2026,
    val progress: String = "",
    val attendance: String = "Regular",
    val character: String = "Good",
    val positionInClass: String = "",
    val remarks: String = "",
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
)

@IgnoreExtraProperties
@Entity(
    tableName = "exam_subject_components",
    foreignKeys = [
        ForeignKey(
            entity = ExamSubject::class,
            parentColumns = ["id"],
            childColumns = ["examSubjectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["examSubjectId"])]
)
data class ExamSubjectComponent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val examSubjectId: Long = 0,
    val componentName: String = "",
    val maxMarks: Int = 0,
    val position: Int = 0
)

@IgnoreExtraProperties
@Entity(
    tableName = "exam_result_components",
    foreignKeys = [
        ForeignKey(
            entity = ExamResult::class,
            parentColumns = ["id"],
            childColumns = ["examResultId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["examResultId"])]
)
data class ExamResultComponent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val examResultId: Long = 0,
    val componentName: String = "",
    val maxMarks: Int = 0,
    val obtainedMarks: Int = 0,
    val position: Int = 0
)

@IgnoreExtraProperties
@Entity(
    tableName = "fee_payments",
    indices = [Index(value = ["studentId"])]
)
data class FeePayment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val studentId: Long = 0,
    val studentName: String = "",
    val receiptNo: String = "",
    val academicYear: Int = 2026,
    val paidMonths: String = "",
    val baseAmount: Double = 0.0,
    val lateFeeAmount: Double = 0.0,
    val totalAmount: Double = 0.0,
    val paymentDate: Long = 0L,
    val waivedFineAmount: Double = 0.0,
    @ColumnInfo(defaultValue = "''")
    val settledMonths: String = "",
    @ColumnInfo(defaultValue = "''")
    val fineDetails: String = "",
    @ColumnInfo(defaultValue = "'Admin'")
    val collectedBy: String = "Admin",
    @ColumnInfo(defaultValue = "0")
    @get:PropertyName("isCancelled")
    @field:PropertyName("isCancelled")
    val isCancelled: Boolean = false,
    @ColumnInfo(defaultValue = "''")
    val cancelReason: String = "",
    @ColumnInfo(defaultValue = "0")
    val cancelledAt: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
)

@IgnoreExtraProperties
@Entity(tableName = "late_fee_rules")
data class LateFeeRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dayFrom: Int = 0,
    val dayTo: Int = 0,
    val fineAmount: Double = 0.0,
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L
)
