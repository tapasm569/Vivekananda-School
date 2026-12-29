package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.google.android.gms.tasks.Task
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
    private const val SYNC_PREFS = "vv_sync_state"
    private const val KEY_CLOUD_PROFILE_SYNCED = "cloud_profile_synced"
    private const val KEY_PENDING_BACKUP_PUSH = "pending_backup_cloud_push"

    private var rtdbInstance: FirebaseDatabase? = null
    @Volatile private var initialized = false
    @Volatile private var listenersStarted = false
    @Volatile private var listenersPaused = false

    private val activeListeners = mutableListOf<Pair<DatabaseReference, ValueEventListener>>()

    fun getDatabase(): FirebaseDatabase {
        rtdbInstance?.let { return it }
        val db = FirebaseDatabase.getInstance(DATABASE_URL)
        // Enable offline disk persistence so offline writes survive app kills & flush on reconnect
        runCatching { db.setPersistenceEnabled(true) }
        rtdbInstance = db
        return db
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    fun isCloudProfileSynced(context: Context): Boolean =
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_CLOUD_PROFILE_SYNCED, false)

    private fun markCloudProfileSynced(context: Context) {
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CLOUD_PROFILE_SYNCED, true)
            .apply()
    }

    private fun hasPendingBackupPush(context: Context): Boolean =
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PENDING_BACKUP_PUSH, false)

    fun setPendingBackupPush(context: Context, pending: Boolean) {
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PENDING_BACKUP_PUSH, pending)
            .apply()
    }

    private fun <T> attachWriteLog(task: Task<T>, label: String) {
        task.addOnFailureListener { e ->
            Log.e(TAG, "Firebase write failed [$label]: ${e.message}", e)
        }
    }

    // Properly reads both new "isActive" and legacy "active" keys from Firebase RTDB
    private fun parseStudentSnapshot(child: DataSnapshot): Student? {
        val raw = child.getValue(Student::class.java) ?: return null
        val effectiveActive = when {
            child.hasChild("isActive") -> child.child("isActive").getValue(Boolean::class.java) ?: raw.isActive
            child.hasChild("active") -> child.child("active").getValue(Boolean::class.java) ?: raw.isActive
            else -> raw.isActive
        }
        return if (raw.isActive != effectiveActive) raw.copy(isActive = effectiveActive) else raw
    }

    private fun parsePaymentSnapshot(child: DataSnapshot): FeePayment? {
        val raw = child.getValue(FeePayment::class.java) ?: return null
        val effectiveCancelled = when {
            child.hasChild("isCancelled") -> child.child("isCancelled").getValue(Boolean::class.java) ?: raw.isCancelled
            child.hasChild("cancelled") -> child.child("cancelled").getValue(Boolean::class.java) ?: raw.isCancelled
            else -> raw.isCancelled
        }
        return if (raw.isCancelled != effectiveCancelled) raw.copy(isCancelled = effectiveCancelled) else raw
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

            val startAfterAuth = {
                if (hasPendingBackupPush(appContext)) {
                    CoroutineScope(Dispatchers.IO).launch {
                        val pushed = runCatching { replaceCloudWithLocalBackup(appContext) }.getOrDefault(false)
                        if (pushed) {
                            setPendingBackupPush(appContext, false)
                            startRealtimeListenerOnce(appContext)
                        } else {
                            Log.w(TAG, "Pending backup cloud push deferred until network returns.")
                        }
                    }
                } else {
                    startRealtimeListenerOnce(appContext)
                }
            }

            val auth = FirebaseAuth.getInstance()
            if (auth.currentUser != null) {
                startAfterAuth()
            } else {
                auth.signInAnonymously()
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            Log.d(TAG, "Firebase anonymous auth active (uid=${auth.currentUser?.uid})")
                        } else {
                            Log.w(TAG, "Anonymous auth unavailable: ${task.exception?.message}")
                        }
                        startAfterAuth()
                    }
            }
            Log.d(TAG, "Connected to Firebase RTDB: $DATABASE_URL")
        } catch (e: Exception) {
            Log.e(TAG, "Firebase initialization error: ${e.message}", e)
        }
    }

    private fun startRealtimeListenerOnce(context: Context) {
        synchronized(this) {
            if (listenersStarted || listenersPaused) return
            listenersStarted = true
        }
        startRealtimeListener(context)
    }

    fun pauseRealtimeListeners() {
        synchronized(this) {
            listenersPaused = true
            activeListeners.forEach { (ref, listener) ->
                runCatching { ref.removeEventListener(listener) }
            }
            activeListeners.clear()
            listenersStarted = false
        }
    }

    fun resumeRealtimeListeners(context: Context) {
        synchronized(this) {
            listenersPaused = false
        }
        startRealtimeListenerOnce(context.applicationContext)
    }

    // Ensures live network + downloads latest school_profile & teachers before fresh-install login
    suspend fun refreshAuthData(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            if (!isNetworkAvailable(appContext)) return@withContext false

            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            val auth = FirebaseAuth.getInstance()
            if (auth.currentUser == null) {
                runCatching { Tasks.await(auth.signInAnonymously(), 6, TimeUnit.SECONDS) }
            }
            val rtdb = getDatabase()
            val profileSnap = Tasks.await(rtdb.getReference("school_profile").get(), 10, TimeUnit.SECONDS)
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
            markCloudProfileSynced(appContext)

            val teachersSnap = Tasks.await(rtdb.getReference("teachers").get(), 10, TimeUnit.SECONDS)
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

        fun register(ref: DatabaseReference, listener: ValueEventListener) {
            synchronized(this) {
                if (listenersPaused) return
                ref.addValueEventListener(listener)
                activeListeners.add(ref to listener)
            }
        }

        fun <T : Any> listenList(
            path: String,
            clazz: Class<T>,
            allowEmpty: Boolean = false,
            customParser: ((DataSnapshot) -> T?)? = null,
            onData: suspend (SchoolDao, List<T>) -> Unit
        ) {
            val ref = db.getReference(path)
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (listenersPaused) return
                    val list = mutableListOf<T>()
                    for (child in snapshot.children) {
                        try {
                            val item = customParser?.invoke(child) ?: child.getValue(clazz)
                            if (item != null) list.add(item)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error parsing item in $path: ${e.message}")
                        }
                    }
                    if (list.isNotEmpty() || allowEmpty) {
                        scope.launch {
                            if (listenersPaused) return@launch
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
            }
            register(ref, listener)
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

        listenList("students", Student::class.java, customParser = ::parseStudentSnapshot) { dao, students ->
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

        listenList("fee_payments", FeePayment::class.java, customParser = ::parsePaymentSnapshot) { dao, payments ->
            syncMutex.withLock {
                payments.forEach { dao.recordPayment(it) }
            }
        }

        listenList("late_fee_rules", LateFeeRule::class.java) { dao, rules ->
            syncMutex.withLock {
                dao.replaceAllLateFeeRules(rules)
            }
        }

        val profileRef = db.getReference("school_profile")
        val profileListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (listenersPaused) return
                if (!snapshot.exists()) return
                markCloudProfileSynced(appContext)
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
        }
        register(profileRef, profileListener)
    }

    // SAFE ADDITIVE MERGE: updates individual child paths so an older phone NEVER erases newer cloud records
    fun syncAllLocalToCloud(
        context: Context,
        scope: CoroutineScope,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val appContext = context.applicationContext
                val db = AppDatabase.getDatabase(appContext, scope)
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

                val updates = hashMapOf<String, Any?>()
                classes.filter { it.id > 0L }.forEach { updates["classes/${it.id}"] = it }
                teachers.filter { it.id > 0L }.forEach { updates["teachers/${it.id}"] = it }
                students.filter { it.id > 0L }.forEach { updates["students/${it.id}"] = it }
                exams.filter { it.id > 0L }.forEach { updates["exams/${it.id}"] = it }
                subjects.filter { it.id > 0L }.forEach { updates["exam_subjects/${it.id}"] = it }
                subjectComponents.filter { it.id > 0L }.forEach { updates["exam_subject_components/${it.id}"] = it }
                results.filter { it.id > 0L }.forEach { updates["exam_results/${it.id}"] = it }
                resultComponents.filter { it.id > 0L }.forEach { updates["exam_result_components/${it.id}"] = it }
                summaries.filter { it.id > 0L }.forEach { updates["student_exam_summaries/${it.id}"] = it }
                payments.filter { it.id > 0L }.forEach { updates["fee_payments/${it.id}"] = it }
                if (rules.isNotEmpty()) {
                    updates["late_fee_rules"] = rules.associateBy { it.id.toString() }
                }

                val profilePrefs = appContext.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
                val rawPass = profilePrefs.getString("admin_password", "India360@") ?: "India360@"
                updates["school_profile/school_name"] = profilePrefs.getString("school_name", "Vivekananda Vidyamandir") ?: "Vivekananda Vidyamandir"
                updates["school_profile/contact_number"] = profilePrefs.getString("contact_number", "") ?: ""
                updates["school_profile/email"] = profilePrefs.getString("email", "") ?: ""
                updates["school_profile/address"] = profilePrefs.getString("address", "") ?: ""
                updates["school_profile/admin_password"] = PasswordHelper.ensureHashed(rawPass)

                if (updates.isNotEmpty()) {
                    Tasks.await(rtdb.reference.updateChildren(updates), 30, TimeUnit.SECONDS)
                }

                withContext(Dispatchers.Main) {
                    onComplete?.invoke(true, "Safely merged ${updates.size} local records to Firebase Cloud!")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Sync to cloud failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(false, "Sync failed: ${e.message ?: "Network error"}")
                }
            }
        }
    }

    // FULL CLOUD REPLACE: called ONLY after an explicit Backup Restore so cloud matches the restored snapshot
    suspend fun replaceCloudWithLocalBackup(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            if (!isNetworkAvailable(appContext)) return@withContext false

            val auth = FirebaseAuth.getInstance()
            if (auth.currentUser == null) {
                runCatching { Tasks.await(auth.signInAnonymously(), 6, TimeUnit.SECONDS) }
            }
            val scope = CoroutineScope(Dispatchers.IO)
            val dao = AppDatabase.getDatabase(appContext, scope).schoolDao()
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

            val profilePrefs = appContext.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            val rawPass = profilePrefs.getString("admin_password", "India360@") ?: "India360@"
            val profileMap = mapOf(
                "school_name" to (profilePrefs.getString("school_name", "Vivekananda Vidyamandir") ?: "Vivekananda Vidyamandir"),
                "contact_number" to (profilePrefs.getString("contact_number", "") ?: ""),
                "email" to (profilePrefs.getString("email", "") ?: ""),
                "address" to (profilePrefs.getString("address", "") ?: ""),
                "admin_password" to PasswordHelper.ensureHashed(rawPass)
            )

            val fullReplace = hashMapOf<String, Any?>(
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

            Tasks.await(rtdb.reference.updateChildren(fullReplace), 30, TimeUnit.SECONDS)
            markCloudProfileSynced(appContext)
            true
        } catch (e: Exception) {
            Log.e(TAG, "replaceCloudWithLocalBackup failed: ${e.message}", e)
            false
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
                        val appContext = context.applicationContext
                        syncMutex.withLock {
                            val db = AppDatabase.getDatabase(appContext, scope)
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

                            val students = snapshot.child("students").children.mapNotNull(::parseStudentSnapshot)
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

                            val payments = snapshot.child("fee_payments").children.mapNotNull(::parsePaymentSnapshot)
                            payments.forEach { dao.recordPayment(it) }

                            val rules = snapshot.child("late_fee_rules").children.mapNotNull { it.getValue(LateFeeRule::class.java) }
                            if (rules.isNotEmpty()) dao.replaceAllLateFeeRules(rules)

                            val profileSnap = snapshot.child("school_profile")
                            if (profileSnap.exists()) {
                                markCloudProfileSynced(appContext)
                                val prefs = appContext.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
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
                "admin_password" to PasswordHelper.ensureHashed(rawPass)
            )
            attachWriteLog(getDatabase().getReference("school_profile").setValue(profileMap), "school_profile")
        } catch (e: Exception) {
            Log.e(TAG, "syncSchoolProfile error: ${e.message}", e)
        }
    }

    fun syncLateFeeRules(rules: List<LateFeeRule>) {
        try {
            val map = rules.associateBy { it.id.toString() }
            attachWriteLog(getDatabase().getReference("late_fee_rules").setValue(map), "late_fee_rules")
        } catch (e: Exception) {
            Log.e(TAG, "syncLateFeeRules error: ${e.message}", e)
        }
    }

    fun syncStudent(student: Student) {
        if (student.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("students").child(student.id.toString()).setValue(student), "student:${student.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncStudent error: ${e.message}", e)
        }
    }

    fun syncPayment(payment: FeePayment) {
        if (payment.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("fee_payments").child(payment.id.toString()).setValue(payment), "payment:${payment.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncPayment error: ${e.message}", e)
        }
    }

    fun syncClass(cls: SchoolClass) {
        if (cls.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("classes").child(cls.id.toString()).setValue(cls), "class:${cls.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncClass error: ${e.message}", e)
        }
    }

    fun syncTeacher(teacher: Teacher) {
        if (teacher.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("teachers").child(teacher.id.toString()).setValue(teacher), "teacher:${teacher.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncTeacher error: ${e.message}", e)
        }
    }

    fun deleteTeacher(teacherId: Long) {
        if (teacherId <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("teachers").child(teacherId.toString()).removeValue(), "del_teacher:$teacherId")
        } catch (e: Exception) {
            Log.e(TAG, "deleteTeacher error: ${e.message}", e)
        }
    }

    fun deleteClass(classId: Long) {
        if (classId <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("classes").child(classId.toString()).removeValue(), "del_class:$classId")
        } catch (e: Exception) {
            Log.e(TAG, "deleteClass error: ${e.message}", e)
        }
    }

    fun syncExam(exam: ExamDefinition) {
        if (exam.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("exams").child(exam.id.toString()).setValue(exam), "exam:${exam.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncExam error: ${e.message}", e)
        }
    }

    fun deleteExam(examId: Long) {
        if (examId <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("exams").child(examId.toString()).removeValue(), "del_exam:$examId")
        } catch (e: Exception) {
            Log.e(TAG, "deleteExam error: ${e.message}", e)
        }
    }

    fun syncExamSubject(subject: ExamSubject) {
        if (subject.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("exam_subjects").child(subject.id.toString()).setValue(subject), "subject:${subject.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncExamSubject error: ${e.message}", e)
        }
    }

    fun deleteExamSubjectsForExam(subjectIds: List<Long>) {
        try {
            val ref = getDatabase().getReference("exam_subjects")
            subjectIds.filter { it > 0L }.forEach { id ->
                attachWriteLog(ref.child(id.toString()).removeValue(), "del_subject:$id")
            }
        } catch (e: Exception) {
            Log.e(TAG, "deleteExamSubjectsForExam error: ${e.message}", e)
        }
    }

    fun syncExamResult(result: ExamResult) {
        if (result.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("exam_results").child(result.id.toString()).setValue(result), "result:${result.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncExamResult error: ${e.message}", e)
        }
    }

    fun syncStudentExamSummary(summary: StudentExamSummary) {
        if (summary.id <= 0L) return
        try {
            attachWriteLog(getDatabase().getReference("student_exam_summaries").child(summary.id.toString()).setValue(summary), "summary:${summary.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncStudentExamSummary error: ${e.message}", e)
        }
    }
}
