package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.*
import com.vidyamandir.schoolmanager.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object FirebaseSyncManager {

    private val syncMutex = Mutex()
    @Volatile private var cachedExamSubjects: List<ExamSubject> = emptyList()
    @Volatile private var cachedExamSubjectComponents: List<ExamSubjectComponent> = emptyList()
    @Volatile private var cachedExamResults: List<ExamResult> = emptyList()
    @Volatile private var cachedExamResultComponents: List<ExamResultComponent> = emptyList()
    @Volatile private var cachedSummaries: List<StudentExamSummary> = emptyList()

    private const val TAG = "FirebaseSyncManager"
    const val DATABASE_URL = "https://vidyamandir-a3340-default-rtdb.asia-southeast1.firebasedatabase.app"

    private var rtdbInstance: FirebaseDatabase? = null
    @Volatile private var initialized = false
    @Volatile private var listenersStarted = false

    fun getDatabase(): FirebaseDatabase {
        rtdbInstance?.let { return it }
        val db = FirebaseDatabase.getInstance(DATABASE_URL)
        rtdbInstance = db
        return db
    }

    fun init(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext
        try {
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            getDatabase()
            initialized = true

            val auth = FirebaseAuth.getInstance()
            if (auth.currentUser != null) {
                startRealtimeListenerOnce(appContext)
            } else {
                auth.signInAnonymously()
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            Log.d(TAG, "Firebase anonymous auth active (uid=${auth.currentUser?.uid})")
                        } else {
                            Log.w(TAG, "Anonymous auth unavailable (enable it in Firebase Console): ${task.exception?.message}")
                        }
                        startRealtimeListenerOnce(appContext)
                    }
            }
            Log.d(TAG, "Connected to Firebase RTDB: $DATABASE_URL")
        } catch (e: Exception) {
            Log.e(TAG, "Firebase initialization error: ${e.message}", e)
        }
    }

    private fun startRealtimeListenerOnce(context: Context) {
        synchronized(this) {
            if (listenersStarted) return
            listenersStarted = true
        }
        startRealtimeListener(context)
    }

    // Ensures Firebase anonymous auth + pulls latest school_profile & teachers on clear-data login
    suspend fun refreshAuthData(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            val auth = FirebaseAuth.getInstance()
            if (auth.currentUser == null) {
                runCatching { Tasks.await(auth.signInAnonymously(), 6, TimeUnit.SECONDS) }
            }
            val rtdb = getDatabase()
            val profileSnap = Tasks.await(rtdb.getReference("school_profile").get(), 8, TimeUnit.SECONDS)
            if (profileSnap.exists()) {
                val prefs = appContext.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
                val editor = prefs.edit()
                profileSnap.children.forEach { child ->
                    val k = child.key ?: return@forEach
                    val v = child.value?.toString() ?: return@forEach
                    editor.putString(k, v)
                }
                editor.apply()
            }
            val teachersSnap = Tasks.await(rtdb.getReference("teachers").get(), 8, TimeUnit.SECONDS)
            val teachers = teachersSnap.children.mapNotNull { it.getValue(Teacher::class.java) }
            val scope = CoroutineScope(Dispatchers.IO)
            val dao = AppDatabase.getDatabase(appContext, scope).schoolDao()
            syncMutex.withLock {
                if (teachers.isEmpty()) {
                    if (teachersSnap.exists()) dao.deleteAllTeachers()
                } else {
                    teachers.forEach { dao.insertTeacher(it) }
                    dao.deleteTeachersNotIn(teachers.map { it.id })
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "refreshAuthData failed: ${e.message}")
            false
        }
    }

    fun startRealtimeListener(context: Context) {
        val db = getDatabase()
        val appContext = context.applicationContext
        val scope = CoroutineScope(Dispatchers.IO)

        fun currentDao(): SchoolDao = AppDatabase.getDatabase(appContext, scope).schoolDao()

        fun <T : Any> listenList(
            path: String,
            clazz: Class<T>,
            allowEmpty: Boolean = false,
            onData: suspend (SchoolDao, List<T>) -> Unit
        ) {
            db.getReference(path).addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val list = mutableListOf<T>()
                    for (child in snapshot.children) {
                        try {
                            val item = child.getValue(clazz)
                            if (item != null) list.add(item)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error parsing item in $path: ${e.message}")
                        }
                    }
                    if (list.isNotEmpty() || allowEmpty) {
                        scope.launch {
                            try {
                                onData(currentDao(), list)
                            } catch (e: Exception) {
                                Log.e(TAG, "Sync apply error for $path: ${e.message}")
                            }
                        }
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "Listener cancelled for $path: ${error.message}")
                }
            })
        }

        listenList("classes", SchoolClass::class.java, allowEmpty = true) { dao, classes ->
            syncMutex.withLock {
                if (classes.isEmpty()) {
                    dao.deleteAllClasses()
                } else {
                    classes.forEach { dao.insertClass(it) }
                    dao.deleteClassesNotIn(classes.map { it.id })
                }
            }
        }

        listenList("teachers", Teacher::class.java, allowEmpty = true) { dao, teachers ->
            syncMutex.withLock {
                if (teachers.isEmpty()) {
                    dao.deleteAllTeachers()
                } else {
                    teachers.forEach { dao.insertTeacher(it) }
                    dao.deleteTeachersNotIn(teachers.map { it.id })
                }
                RoleGuard.syncActiveTeacherFromList(appContext, teachers)
            }
        }

        listenList("students", Student::class.java) { dao, students ->
            syncMutex.withLock {
                students.forEach { dao.insertStudent(it) }
                if (cachedExamResults.isNotEmpty()) dao.insertResults(cachedExamResults)
                if (cachedExamResultComponents.isNotEmpty()) dao.insertExamResultComponents(cachedExamResultComponents)
                if (cachedSummaries.isNotEmpty()) dao.insertStudentExamSummaries(cachedSummaries)
            }
        }

        listenList("exams", ExamDefinition::class.java, allowEmpty = true) { dao, exams ->
            syncMutex.withLock {
                if (exams.isEmpty()) {
                    dao.deleteAllExams()
                } else {
                    exams.forEach { dao.insertExam(it) }
                    dao.deleteExamsNotIn(exams.map { it.id })
                    if (cachedExamSubjects.isNotEmpty()) dao.insertExamSubjects(cachedExamSubjects)
                    if (cachedExamSubjectComponents.isNotEmpty()) dao.insertExamSubjectComponents(cachedExamSubjectComponents)
                }
            }
        }

        listenList("exam_subjects", ExamSubject::class.java) { dao, subjects ->
            syncMutex.withLock {
                cachedExamSubjects = subjects
                dao.insertExamSubjects(subjects)
                if (cachedExamSubjectComponents.isNotEmpty()) dao.insertExamSubjectComponents(cachedExamSubjectComponents)
            }
        }

        listenList("exam_subject_components", ExamSubjectComponent::class.java) { dao, components ->
            syncMutex.withLock {
                cachedExamSubjectComponents = components
                dao.insertExamSubjectComponents(components)
            }
        }

        listenList("exam_results", ExamResult::class.java) { dao, results ->
            syncMutex.withLock {
                cachedExamResults = results
                dao.insertResults(results)
                if (cachedExamResultComponents.isNotEmpty()) dao.insertExamResultComponents(cachedExamResultComponents)
            }
        }

        listenList("exam_result_components", ExamResultComponent::class.java) { dao, components ->
            syncMutex.withLock {
                cachedExamResultComponents = components
                dao.insertExamResultComponents(components)
            }
        }

        listenList("student_exam_summaries", StudentExamSummary::class.java) { dao, summaries ->
            syncMutex.withLock {
                cachedSummaries = summaries
                dao.insertStudentExamSummaries(summaries)
            }
        }

        listenList("fee_payments", FeePayment::class.java) { dao, payments ->
            syncMutex.withLock {
                payments.forEach { dao.recordPayment(it) }
            }
        }

        listenList("late_fee_rules", LateFeeRule::class.java) { dao, rules ->
            syncMutex.withLock {
                dao.replaceAllLateFeeRules(rules)
            }
        }

        db.getReference("school_profile").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (!snapshot.exists()) return
                val prefs = appContext.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
                val editor = prefs.edit()
                snapshot.children.forEach { child ->
                    val k = child.key ?: return@forEach
                    val v = child.value?.toString() ?: return@forEach
                    editor.putString(k, v)
                }
                editor.apply()
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "Listener error for school_profile: ${error.message}")
            }
        })
    }

    fun syncAllLocalToCloud(
        context: Context,
        scope: CoroutineScope,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getDatabase(context.applicationContext, scope)
                val dao = db.schoolDao()
                val rtdb = getDatabase()

                val classes = dao.getAllClasses().first()
                val teachers = dao.getAllTeachers().first()
                val students = dao.getAllStudents()
                val exams = dao.getAllExams().first()
                val subjects = dao.getAllExamSubjects()
                val subjectComponents = dao.getAllExamSubjectComponents()
                val results = dao.getAllExamResults()
                val resultComponents = dao.getAllExamResultComponents()
                val summaries = dao.getAllStudentExamSummaries()
                val payments = dao.getAllPayments().first()
                val rules = dao.getAllLateFeeRules()

                val profilePrefs = context.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
                val rawPass = profilePrefs.getString("admin_password", "India360@") ?: "India360@"
                val safePass = PasswordHelper.hash(rawPass)
                val profileMap = mapOf(
                    "school_name" to (profilePrefs.getString("school_name", "Vivekananda Vidyamandir") ?: "Vivekananda Vidyamandir"),
                    "contact_number" to (profilePrefs.getString("contact_number", "") ?: ""),
                    "email" to (profilePrefs.getString("email", "") ?: ""),
                    "address" to (profilePrefs.getString("address", "") ?: ""),
                    "admin_password" to safePass
                )

                val rootUpdate = hashMapOf<String, Any?>(
                    "classes" to classes.associateBy { it.id.toString() },
                    "teachers" to teachers.associateBy { it.id.toString() },
                    "students" to students.associateBy { it.id.toString() },
                    "exams" to exams.associateBy { it.id.toString() },
                    "exam_subjects" to subjects.associateBy { it.id.toString() },
                    "exam_subject_components" to subjectComponents.associateBy { it.id.toString() },
                    "exam_results" to results.associateBy { it.id.toString() },
                    "exam_result_components" to resultComponents.associateBy { it.id.toString() },
                    "student_exam_summaries" to summaries.associateBy { it.id.toString() },
                    "fee_payments" to payments.associateBy { it.id.toString() },
                    "late_fee_rules" to rules.associateBy { it.id.toString() },
                    "school_profile" to profileMap
                )

                val totalCount = classes.size + teachers.size + students.size + exams.size +
                    subjects.size + subjectComponents.size + results.size +
                    resultComponents.size + summaries.size + payments.size + rules.size + 1

                Tasks.await(rtdb.reference.updateChildren(rootUpdate), 30, TimeUnit.SECONDS)

                withContext(Dispatchers.Main) {
                    onComplete?.invoke(true, "All $totalCount records successfully synced to Firebase Cloud!")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Sync to cloud failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(false, "Sync failed: ${e.message ?: "Network error"}")
                }
            }
        }
    }

    fun syncAllCloudToLocal(
        context: Context,
        scope: CoroutineScope,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        val rtdb = getDatabase()
        rtdb.reference.addListenerForSingleValueEvent(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                scope.launch(Dispatchers.IO) {
                    try {
                        syncMutex.withLock {
                            val db = AppDatabase.getDatabase(context.applicationContext, scope)
                            val dao = db.schoolDao()

                            val classes = snapshot.child("classes").children.mapNotNull { it.getValue(SchoolClass::class.java) }
                            if (classes.isNotEmpty()) {
                                classes.forEach { dao.insertClass(it) }
                                dao.deleteClassesNotIn(classes.map { it.id })
                            }

                            val teachers = snapshot.child("teachers").children.mapNotNull { it.getValue(Teacher::class.java) }
                            if (teachers.isNotEmpty()) {
                                teachers.forEach { dao.insertTeacher(it) }
                                dao.deleteTeachersNotIn(teachers.map { it.id })
                            }

                            val students = snapshot.child("students").children.mapNotNull { it.getValue(Student::class.java) }
                            students.forEach { dao.insertStudent(it) }

                            val exams = snapshot.child("exams").children.mapNotNull { it.getValue(ExamDefinition::class.java) }
                            if (exams.isNotEmpty()) {
                                exams.forEach { dao.insertExam(it) }
                                dao.deleteExamsNotIn(exams.map { it.id })
                            }

                            val subjects = snapshot.child("exam_subjects").children.mapNotNull { it.getValue(ExamSubject::class.java) }
                            cachedExamSubjects = subjects
                            if (subjects.isNotEmpty()) dao.insertExamSubjects(subjects)

                            val subComponents = snapshot.child("exam_subject_components").children.mapNotNull { it.getValue(ExamSubjectComponent::class.java) }
                            cachedExamSubjectComponents = subComponents
                            if (subComponents.isNotEmpty()) dao.insertExamSubjectComponents(subComponents)

                            val results = snapshot.child("exam_results").children.mapNotNull { it.getValue(ExamResult::class.java) }
                            cachedExamResults = results
                            if (results.isNotEmpty()) dao.insertResults(results)

                            val resComponents = snapshot.child("exam_result_components").children.mapNotNull { it.getValue(ExamResultComponent::class.java) }
                            cachedExamResultComponents = resComponents
                            if (resComponents.isNotEmpty()) dao.insertExamResultComponents(resComponents)

                            val summaries = snapshot.child("student_exam_summaries").children.mapNotNull { it.getValue(StudentExamSummary::class.java) }
                            cachedSummaries = summaries
                            if (summaries.isNotEmpty()) dao.insertStudentExamSummaries(summaries)

                            val payments = snapshot.child("fee_payments").children.mapNotNull { it.getValue(FeePayment::class.java) }
                            payments.forEach { dao.recordPayment(it) }

                            val rules = snapshot.child("late_fee_rules").children.mapNotNull { it.getValue(LateFeeRule::class.java) }
                            if (rules.isNotEmpty()) dao.replaceAllLateFeeRules(rules)

                            val profileSnap = snapshot.child("school_profile")
                            if (profileSnap.exists()) {
                                val prefs = context.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
                                val editor = prefs.edit()
                                profileSnap.children.forEach { child ->
                                    val k = child.key ?: return@forEach
                                    val v = child.value?.toString() ?: return@forEach
                                    editor.putString(k, v)
                                }
                                editor.apply()
                            }
                        }

                        withContext(Dispatchers.Main) {
                            onComplete?.invoke(true, "Cloud records successfully synchronized to local database!")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Pull error: ${e.message}", e)
                        withContext(Dispatchers.Main) {
                            onComplete?.invoke(false, "Failed to pull records: ${e.message}")
                        }
                    }
                }
            }

            override fun onCancelled(error: DatabaseError) {
                scope.launch(Dispatchers.Main) {
                    onComplete?.invoke(false, "Firebase error: ${error.message}")
                }
            }
        })
    }

    fun syncSchoolProfile(context: Context) {
        try {
            val prefs = context.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            val rawPass = prefs.getString("admin_password", "India360@") ?: "India360@"
            val profileMap = mapOf(
                "school_name" to (prefs.getString("school_name", "Vivekananda Vidyamandir") ?: "Vivekananda Vidyamandir"),
                "contact_number" to (prefs.getString("contact_number", "") ?: ""),
                "email" to (prefs.getString("email", "") ?: ""),
                "address" to (prefs.getString("address", "") ?: ""),
                "admin_password" to PasswordHelper.hash(rawPass)
            )
            getDatabase().getReference("school_profile").setValue(profileMap)
        } catch (_: Exception) {}
    }

    fun syncLateFeeRules(rules: List<LateFeeRule>) {
        try {
            val map = rules.associateBy { it.id.toString() }
            getDatabase().getReference("late_fee_rules").setValue(map)
        } catch (_: Exception) {}
    }

    fun syncStudent(student: Student) {
        if (student.id <= 0L) return
        try {
            getDatabase().getReference("students").child(student.id.toString()).setValue(student)
        } catch (_: Exception) {}
    }

    fun syncPayment(payment: FeePayment) {
        if (payment.id <= 0L) return
        try {
            getDatabase().getReference("fee_payments").child(payment.id.toString()).setValue(payment)
        } catch (_: Exception) {}
    }

    fun syncClass(cls: SchoolClass) {
        if (cls.id <= 0L) return
        try {
            getDatabase().getReference("classes").child(cls.id.toString()).setValue(cls)
        } catch (_: Exception) {}
    }

    fun syncTeacher(teacher: Teacher) {
        if (teacher.id <= 0L) return
        try {
            getDatabase().getReference("teachers").child(teacher.id.toString()).setValue(teacher)
        } catch (_: Exception) {}
    }

    fun deleteTeacher(teacherId: Long) {
        if (teacherId <= 0L) return
        try {
            getDatabase().getReference("teachers").child(teacherId.toString()).removeValue()
        } catch (_: Exception) {}
    }

    fun deleteClass(classId: Long) {
        if (classId <= 0L) return
        try {
            getDatabase().getReference("classes").child(classId.toString()).removeValue()
        } catch (_: Exception) {}
    }

    fun syncExam(exam: ExamDefinition) {
        if (exam.id <= 0L) return
        try {
            getDatabase().getReference("exams").child(exam.id.toString()).setValue(exam)
        } catch (_: Exception) {}
    }

    fun deleteExam(examId: Long) {
        if (examId <= 0L) return
        try {
            getDatabase().getReference("exams").child(examId.toString()).removeValue()
        } catch (_: Exception) {}
    }

    fun syncExamSubject(subject: ExamSubject) {
        if (subject.id <= 0L) return
        try {
            getDatabase().getReference("exam_subjects").child(subject.id.toString()).setValue(subject)
        } catch (_: Exception) {}
    }

    fun deleteExamSubjectsForExam(subjectIds: List<Long>) {
        try {
            val ref = getDatabase().getReference("exam_subjects")
            subjectIds.filter { it > 0L }.forEach { id ->
                ref.child(id.toString()).removeValue()
            }
        } catch (_: Exception) {}
    }

    fun syncExamResult(result: ExamResult) {
        if (result.id <= 0L) return
        try {
            getDatabase().getReference("exam_results").child(result.id.toString()).setValue(result)
        } catch (_: Exception) {}
    }

    fun syncStudentExamSummary(summary: StudentExamSummary) {
        if (summary.id <= 0L) return
        try {
            getDatabase().getReference("student_exam_summaries").child(summary.id.toString()).setValue(summary)
        } catch (_: Exception) {}
    }
}
