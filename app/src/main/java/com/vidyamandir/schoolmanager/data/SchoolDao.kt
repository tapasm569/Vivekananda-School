package com.vidyamandir.schoolmanager.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SchoolDao {

    @Query("SELECT COUNT(*) FROM students WHERE isActive = 1")
    fun getStudentCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM classes")
    fun getClassCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM teachers")
    fun getTeacherCount(): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM exam_results e
        WHERE e.approvalStatus = 'PENDING'
        AND e.id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = e.studentId
            AND x.examName = e.examName
            AND x.academicYear = e.academicYear
            AND x.subjectName = e.subjectName
        )
    """)
    fun getPendingMarksheetCount(): Flow<Int>

    // --- Classes (Safe Upsert + Delete + Sync Pruning) ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertClassIgnore(schoolClass: SchoolClass): Long

    @Update
    suspend fun updateClass(schoolClass: SchoolClass)

    @Delete
    suspend fun deleteClass(schoolClass: SchoolClass)

    @Query("DELETE FROM classes WHERE id = :id")
    suspend fun deleteClassById(id: Long)

    @Query("DELETE FROM classes WHERE id NOT IN (:ids)")
    suspend fun deleteClassesNotIn(ids: List<Long>)

    @Query("DELETE FROM classes")
    suspend fun deleteAllClasses()

    @Transaction
    suspend fun insertClass(schoolClass: SchoolClass): Long {
        val rowId = insertClassIgnore(schoolClass)
        if (rowId == -1L) {
            updateClass(schoolClass)
            return schoolClass.id
        }
        return rowId
    }

    @Query("SELECT * FROM classes ORDER BY id ASC")
    fun getAllClasses(): Flow<List<SchoolClass>>

    @Query("SELECT * FROM classes ORDER BY id ASC")
    suspend fun getAllClassesList(): List<SchoolClass>

    @Query("SELECT * FROM classes WHERE className = :name LIMIT 1")
    suspend fun getClassByName(name: String): SchoolClass?

    // --- Teachers ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTeacher(teacher: Teacher): Long

    @Update
    suspend fun updateTeacher(teacher: Teacher)

    @Delete
    suspend fun deleteTeacher(teacher: Teacher)

    @Query("DELETE FROM teachers WHERE id = :id")
    suspend fun deleteTeacherById(id: Long)

    @Query("DELETE FROM teachers WHERE id NOT IN (:ids)")
    suspend fun deleteTeachersNotIn(ids: List<Long>)

    @Query("DELETE FROM teachers")
    suspend fun deleteAllTeachers()

    @Query("SELECT * FROM teachers ORDER BY name ASC")
    fun getAllTeachers(): Flow<List<Teacher>>

    @Query("SELECT * FROM teachers ORDER BY name ASC")
    suspend fun getAllTeachersList(): List<Teacher>

    @Query("SELECT * FROM teachers WHERE password = :pass LIMIT 1")
    suspend fun getTeacherByPassword(pass: String): Teacher?

    // --- Students (Safe Upsert: NEVER triggers ON DELETE CASCADE on exam_results!) ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStudentIgnore(student: Student): Long

    @Update
    suspend fun updateStudent(student: Student)

    @Transaction
    suspend fun insertStudent(student: Student): Long {
        val rowId = insertStudentIgnore(student)
        if (rowId == -1L) {
            updateStudent(student)
            return student.id
        }
        return rowId
    }

    @Query("SELECT * FROM students WHERE isActive = 1 ORDER BY className ASC, rollNo ASC")
    fun getAllActiveStudents(): Flow<List<Student>>

    @Query("SELECT * FROM students ORDER BY id ASC")
    suspend fun getAllStudents(): List<Student>

    @Query("SELECT * FROM students WHERE id = :studentId LIMIT 1")
    suspend fun getStudentById(studentId: Long): Student?

    @Query("SELECT * FROM students WHERE className = :className")
    suspend fun getStudentsByClassName(className: String): List<Student>

    @Query("UPDATE students SET className = :newName WHERE className = :oldName")
    suspend fun updateStudentsClassName(oldName: String, newName: String)

    // --- Exams & Subjects (Safe Upsert: NEVER triggers ON DELETE CASCADE!) ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExamIgnore(exam: ExamDefinition): Long

    @Update
    suspend fun updateExam(exam: ExamDefinition)

    @Transaction
    suspend fun insertExam(exam: ExamDefinition): Long {
        val rowId = insertExamIgnore(exam)
        if (rowId == -1L) {
            updateExam(exam)
            return exam.id
        }
        return rowId
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExamSubjectIgnore(subject: ExamSubject): Long

    @Update
    suspend fun updateExamSubject(subject: ExamSubject)

    @Transaction
    suspend fun insertExamSubjects(subjects: List<ExamSubject>): List<Long> {
        return subjects.map { subject ->
            val rowId = insertExamSubjectIgnore(subject)
            if (rowId == -1L) {
                updateExamSubject(subject)
                subject.id
            } else {
                rowId
            }
        }
    }

    @Query("SELECT * FROM exams ORDER BY id DESC")
    fun getAllExams(): Flow<List<ExamDefinition>>

    @Query("SELECT * FROM exams ORDER BY id DESC")
    suspend fun getAllExamsList(): List<ExamDefinition>

    @Query("""
        SELECT * FROM exams
        WHERE examName = :examName
        AND targetClass = :targetClass
        AND academicYear = :academicYear
        LIMIT 1
    """)
    suspend fun findExistingExam(
        examName: String,
        targetClass: String,
        academicYear: Int
    ): ExamDefinition?

    @Query("SELECT * FROM exams WHERE targetClass = :targetClass ORDER BY id DESC")
    suspend fun getExamsForClass(targetClass: String): List<ExamDefinition>

    @Query("SELECT * FROM exam_subjects WHERE examId = :examId ORDER BY id ASC")
    suspend fun getSubjectsForExam(examId: Long): List<ExamSubject>

    @Query("SELECT * FROM exam_subjects WHERE examId = :examId ORDER BY id ASC")
    fun observeSubjectsForExam(examId: Long): Flow<List<ExamSubject>>

    @Delete
    suspend fun deleteExam(exam: ExamDefinition)

    @Query("DELETE FROM exams WHERE id = :id")
    suspend fun deleteExamById(id: Long)

    @Query("DELETE FROM exams WHERE id NOT IN (:ids)")
    suspend fun deleteExamsNotIn(ids: List<Long>)

    @Query("DELETE FROM exams")
    suspend fun deleteAllExams()

    @Query("DELETE FROM exam_subjects WHERE examId = :examId")
    suspend fun deleteExamSubjects(examId: Long)

    @Query("DELETE FROM exam_subjects WHERE id = :id")
    suspend fun deleteExamSubjectById(id: Long)

    @Query("""
        SELECT COUNT(*) FROM exam_results
        WHERE examName = :examName
        AND academicYear = :academicYear
    """)
    suspend fun countExamResults(
        examName: String,
        academicYear: Int
    ): Int

    @Query("""
        SELECT COUNT(*) FROM exam_results
        WHERE examName = :examName
        AND academicYear = :academicYear
        AND studentId IN (:studentIds)
    """)
    suspend fun countExamResultsForStudents(
        examName: String,
        academicYear: Int,
        studentIds: List<Long>
    ): Int

    // --- Exam Results (Safe Upsert) ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExamResultIgnore(result: ExamResult): Long

    @Update
    suspend fun updateExamResult(result: ExamResult)

    @Transaction
    suspend fun insertExamResult(result: ExamResult): Long {
        val rowId = insertExamResultIgnore(result)
        if (rowId == -1L) {
            updateExamResult(result)
            return result.id
        }
        return rowId
    }

    @Transaction
    suspend fun insertResults(results: List<ExamResult>) {
        results.forEach { insertExamResult(it) }
    }

    @Query("SELECT * FROM exam_results WHERE id = :id LIMIT 1")
    suspend fun getExamResultById(id: Long): ExamResult?

    @Query("""
        SELECT * FROM exam_results e
        WHERE e.studentId = :studentId
        AND e.examName = :examName
        AND e.id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = e.studentId
            AND x.examName = e.examName
            AND x.academicYear = e.academicYear
            AND x.subjectName = e.subjectName
        )
        ORDER BY e.id ASC
    """)
    suspend fun getStudentExamResults(studentId: Long, examName: String): List<ExamResult>

    @Query("""
        SELECT * FROM exam_results
        WHERE studentId = :studentId
        AND examName = :examName
        AND academicYear = :academicYear
        AND id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = exam_results.studentId
            AND x.examName = exam_results.examName
            AND x.academicYear = exam_results.academicYear
            AND x.subjectName = exam_results.subjectName
        )
        ORDER BY id ASC
    """)
    suspend fun getStudentExamResultsForYear(
        studentId: Long,
        examName: String,
        academicYear: Int
    ): List<ExamResult>

    @Query("""
        SELECT * FROM exam_results
        WHERE studentId = :studentId
        AND examName = :examName
        AND academicYear = :academicYear
        AND LOWER(TRIM(subjectName)) = LOWER(TRIM(:subjectName))
        ORDER BY id DESC
        LIMIT 1
    """)
    suspend fun getExistingExamResult(
        studentId: Long,
        examName: String,
        academicYear: Int,
        subjectName: String
    ): ExamResult?

    @Query("""
        SELECT * FROM exam_results
        WHERE examName = :examName
        AND academicYear = :academicYear
        AND id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = exam_results.studentId
            AND x.examName = exam_results.examName
            AND x.academicYear = exam_results.academicYear
            AND x.subjectName = exam_results.subjectName
        )
        ORDER BY studentId ASC, id ASC
    """)
    suspend fun getResultsForExam(
        examName: String,
        academicYear: Int
    ): List<ExamResult>

    @Query("""
        SELECT * FROM exam_results e
        WHERE e.approvalStatus = 'PENDING'
        AND e.id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = e.studentId
            AND x.examName = e.examName
            AND x.academicYear = e.academicYear
            AND x.subjectName = e.subjectName
        )
        ORDER BY e.id DESC
    """)
    fun getPendingMarksheets(): Flow<List<ExamResult>>


    @Query("""
        SELECT * FROM exam_results
        WHERE studentId = :studentId
        AND examName = :examName
        AND academicYear = :academicYear
        AND approvalStatus = 'APPROVED'
        AND id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = exam_results.studentId
            AND x.examName = exam_results.examName
            AND x.academicYear = exam_results.academicYear
            AND LOWER(TRIM(x.subjectName)) = LOWER(TRIM(exam_results.subjectName))
            AND x.approvalStatus = 'APPROVED'
        )
        ORDER BY id ASC
    """)
    suspend fun getApprovedStudentExamResultsForYear(
        studentId: Long,
        examName: String,
        academicYear: Int
    ): List<ExamResult>

    @Query("""
        SELECT * FROM exam_results
        WHERE examName = :examName
        AND academicYear = :academicYear
        AND approvalStatus = 'APPROVED'
        AND id = (
            SELECT MAX(x.id) FROM exam_results x
            WHERE x.studentId = exam_results.studentId
            AND x.examName = exam_results.examName
            AND x.academicYear = exam_results.academicYear
            AND LOWER(TRIM(x.subjectName)) = LOWER(TRIM(exam_results.subjectName))
            AND x.approvalStatus = 'APPROVED'
        )
        ORDER BY studentId ASC, id ASC
    """)
    suspend fun getApprovedResultsForExam(
        examName: String,
        academicYear: Int
    ): List<ExamResult>

    @Query("UPDATE exam_results SET approvalStatus = :status WHERE id = :id")
    suspend fun updateMarksheetStatus(id: Long, status: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExamSubjectComponents(components: List<ExamSubjectComponent>)

    @Query("SELECT * FROM exam_subject_components WHERE examSubjectId = :subjectId ORDER BY position ASC")
    suspend fun getExamSubjectComponents(subjectId: Long): List<ExamSubjectComponent>

    @Query("DELETE FROM exam_result_components WHERE examResultId = :resultId")
    suspend fun deleteExamResultComponents(resultId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExamResultComponents(components: List<ExamResultComponent>)

    @Query("SELECT * FROM exam_result_components WHERE examResultId = :resultId ORDER BY position ASC")
    suspend fun getExamResultComponents(resultId: Long): List<ExamResultComponent>

    // --- Fee Payments & Late Rules ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPaymentIgnore(payment: FeePayment): Long

    @Update
    suspend fun updatePayment(payment: FeePayment)

    @Transaction
    suspend fun recordPayment(payment: FeePayment): Long {
        val rowId = insertPaymentIgnore(payment)
        if (rowId == -1L) {
            updatePayment(payment)
            return payment.id
        }
        return rowId
    }

    @Query("SELECT * FROM fee_payments WHERE receiptNo = :receiptNo LIMIT 1")
    suspend fun getPaymentByReceiptNo(receiptNo: String): FeePayment?

    @Query("SELECT * FROM fee_payments ORDER BY paymentDate DESC")
    fun getAllPayments(): Flow<List<FeePayment>>

    @Query("SELECT * FROM fee_payments ORDER BY paymentDate DESC")
    suspend fun getAllPaymentsList(): List<FeePayment>

    @Query("SELECT * FROM fee_payments WHERE studentId = :studentId ORDER BY paymentDate DESC")
    fun getAllStudentPayments(studentId: Long): Flow<List<FeePayment>>

    @Query("SELECT * FROM fee_payments WHERE paymentDate >= :startOfDayTimestamp ORDER BY paymentDate DESC")
    fun getTodayPayments(startOfDayTimestamp: Long): Flow<List<FeePayment>>

    @Query("SELECT * FROM fee_payments WHERE studentId = :studentId AND academicYear = :year ORDER BY paymentDate DESC")
    fun getStudentPayments(studentId: Long, year: Int): Flow<List<FeePayment>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLateFeeRule(rule: LateFeeRule): Long

    @Query("SELECT * FROM late_fee_rules ORDER BY dayFrom ASC")
    suspend fun getAllLateFeeRules(): List<LateFeeRule>

    @Query("DELETE FROM late_fee_rules")
    suspend fun deleteAllLateFeeRules()

    @Transaction
    suspend fun replaceAllLateFeeRules(rules: List<LateFeeRule>) {
        deleteAllLateFeeRules()
        rules.forEach { insertLateFeeRule(it) }
    }

    @Query("SELECT * FROM exam_results")
    suspend fun getAllExamResults(): List<ExamResult>

    @Query("SELECT * FROM exam_result_components")
    suspend fun getAllExamResultComponents(): List<ExamResultComponent>

    @Query("SELECT * FROM exam_subjects")
    suspend fun getAllExamSubjects(): List<ExamSubject>

    @Query("SELECT * FROM exam_subject_components")
    suspend fun getAllExamSubjectComponents(): List<ExamSubjectComponent>

    // --- Student Exam Summaries (Safe Upsert) ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStudentExamSummaryIgnore(summary: StudentExamSummary): Long

    @Update
    suspend fun updateStudentExamSummary(summary: StudentExamSummary)

    @Transaction
    suspend fun insertStudentExamSummary(summary: StudentExamSummary): Long {
        val rowId = insertStudentExamSummaryIgnore(summary)
        if (rowId == -1L) {
            updateStudentExamSummary(summary)
            return summary.id
        }
        return rowId
    }

    @Transaction
    suspend fun insertStudentExamSummaries(summaries: List<StudentExamSummary>) {
        summaries.forEach { insertStudentExamSummary(it) }
    }

    @Query("""
        SELECT * FROM student_exam_summaries
        WHERE studentId = :studentId
        AND examName = :examName
        AND academicYear = :academicYear
        ORDER BY id DESC
        LIMIT 1
    """)
    suspend fun getStudentExamSummary(
        studentId: Long,
        examName: String,
        academicYear: Int
    ): StudentExamSummary?

    @Query("""
        SELECT * FROM student_exam_summaries
        WHERE examName = :examName
        AND academicYear = :academicYear
    """)
    suspend fun getExamSummariesForExam(
        examName: String,
        academicYear: Int
    ): List<StudentExamSummary>

    @Query("SELECT * FROM student_exam_summaries")
    suspend fun getAllStudentExamSummaries(): List<StudentExamSummary>
}
