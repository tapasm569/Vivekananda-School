package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.database.*
import com.vidyamandir.schoolmanager.data.*
import com.vidyamandir.schoolmanager.domain.SyncConflictResolver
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
    private var retryNetworkCallback: ConnectivityManager.NetworkCallback? = null

    fun getDatabase(): FirebaseDatabase {
        rtdbInstance?.let { return it }
        val db = FirebaseDatabase.getInstance(DATABASE_URL)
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

    fun hasPendingBackupPush(context: Context): Boolean =
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PENDING_BACKUP_PUSH, false)

    fun setPendingBackupPush(context: Context, pending: Boolean) {
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PENDING_BACKUP_PUSH, pending)
            .apply()
    }

    fun schedulePendingBackupPush(context: Context) {
        val appContext = context.applicationContext
        synchronized(this) {
            if (retryNetworkCallback != null) return
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!hasPendingBackupPush(appContext)) {
                        unregisterPendingBackupCallback(appContext)
                        resumeRealtimeListeners(appContext)
                        return
                    }
                    if (!FirebaseAuthManager.hasVerifiedCloudSession()) return
                    CoroutineScope(Dispatchers.IO).launch {
                        val pushed = runCatching { replaceCloudWithLocalBackup(appContext) }.getOrDefault(false)
                        if (pushed) {
                            setPendingBackupPush(appContext, false)
                            unregisterPendingBackupCallback(appContext)
                            resumeRealtimeListeners(appContext)
                            Log.d(TAG, "Pending offline backup pushed to cloud; listeners resumed.")
                        }
                    }
                }
            }
            retryNetworkCallback = callback
            runCatching { cm.registerNetworkCallback(request, callback) }
        }
    }

    private fun unregisterPendingBackupCallback(context: Context) {
        synchronized(this) {
            val cb = retryNetworkCallback ?: return
            retryNetworkCallback = null
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
    }

    private fun <T> attachWriteLog(task: Task<T>, label: String) {
        task.addOnFailureListener { e ->
            Log.e(TAG, "Firebase write failed [$label]: ${e.message}", e)
        }
    }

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

    private fun fetchNodeSnapshot(rtdb: FirebaseDatabase, path: String, timeoutSec: Long = 15): DataSnapshot? {
        return try {
            Tasks.await(rtdb.getReference(path).get(), timeoutSec, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Node fetch skipped/failed [$path]: ${e.message}")
            null
        }
    }

    fun init(context: Context) {
        val appContext = context.applicationContext
        try {
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            getDatabase()
            initialized = true

            if (!FirebaseAuthManager.hasVerifiedCloudSession()) {
                return
            }

            if (hasPendingBackupPush(appContext)) {
                CoroutineScope(Dispatchers.IO).launch {
                    val pushed = runCatching { replaceCloudWithLocalBackup(appContext) }.getOrDefault(false)
                    if (pushed) {
                        setPendingBackupPush(appContext, false)
                        unregisterPendingBackupCallback(appContext)
                        resumeRealtimeListeners(appContext)
                    } else {
                        schedulePendingBackupPush(appContext)
                    }
                }
            } else if (listenersPaused) {
                resumeRealtimeListeners(appContext)
            } else {
                startRealtimeListenerOnce(appContext)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Firebase initialization error: ${e.message}", e)
        }
    }

    fun restartListenersForCurrentUser(context: Context) {
        pauseRealtimeListeners()
        if (FirebaseAuthManager.hasVerifiedCloudSession()) {
            resumeRealtimeListeners(context.applicationContext)
        }
    }

    private fun startRealtimeListenerOnce(context: Context) {
        synchronized(this) {
            if (listenersStarted || listenersPaused) return
            if (!FirebaseAuthManager.hasVerifiedCloudSession()) return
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

    suspend fun refreshAuthData(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!FirebaseAuthManager.hasVerifiedCloudSession()) return@withContext false
        try {
            val appContext = context.applicationContext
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
                markCloudProfileSynced(appContext)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun startRealtimeListener(context: Context) {
        if (!FirebaseAuthManager.hasVerifiedCloudSession()) return
        val db = getDatabase()
        val appContext = context.applicationContext
        val scope = CoroutineScope(Dispatchers.IO)
        val isAdminUser = RoleGuard.isAdmin(appContext)
        val currentUid = FirebaseAuthManager.currentUid()

        fun currentDao(): SchoolDao = AppDatabase.getDatabase(appContext, scope).schoolDao()

        fun register(ref: DatabaseReference, listener: ValueEventListener) {
            synchronized(this) {
                if (listenersPaused) return
                ref.addValueEventListener(listener)
                activeListeners.add(ref to listener)
            }
        }

        if (!isAdminUser && !currentUid.isNullOrBlank()) {
            val myRoleRef = db.getReference("user_roles").child(currentUid)
            val myRoleListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (listenersPaused) return
                    val active = snapshot.child("active").getValue(Boolean::class.java) ?: false
                    val role = snapshot.child("role").getValue(String::class.java)
                    if (!snapshot.exists() || !active || role != RoleGuard.ROLE_TEACHER) {
                        RoleGuard.clearSession(appContext)
                        FirebaseAuthManager.signOut()
                        pauseRealtimeListeners()
                        return
                    }
                    val tid = snapshot.child("teacherId").getValue(Long::class.java) ?: -1L
                    val tname = snapshot.child("name").getValue(String::class.java)?.ifBlank { "Teacher" } ?: "Teacher"
                    val permKeys = mutableListOf<String>()
                    snapshot.child("permissions").children.forEach { c ->
                        val k = c.key ?: return@forEach
                        if (c.getValue(Boolean::class.java) == true) permKeys.add(k)
                    }
                    RoleGuard.updateTeacherPermissionsFromServer(
                        appContext, tid, tname, permKeys.joinToString(",")
                    )
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "Role listener cancelled: ${error.message}")
                }
            }
            register(myRoleRef, myRoleListener)
        }

        fun <T : Any> listenList(
            path: String,
            clazz: Class<T>,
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
                    if (list.isNotEmpty()) {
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

        val tombstoneRef = db.getReference("deleted_ids")
        val tombstoneListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (listenersPaused || !snapshot.exists()) return
                val delClasses = snapshot.child("classes").children.mapNotNull { it.key?.toLongOrNull() }
                val delTeachers = snapshot.child("teachers").children.mapNotNull { it.key?.toLongOrNull() }
                val delExams = snapshot.child("exams").children.mapNotNull { it.key?.toLongOrNull() }
                val delSubjects = snapshot.child("exam_subjects").children.mapNotNull { it.key?.toLongOrNull() }
                if (delClasses.isEmpty() && delTeachers.isEmpty() && delExams.isEmpty() && delSubjects.isEmpty()) return

                scope.launch {
                    if (listenersPaused) return@launch
                    try {
                        syncMutex.withLock {
                            val dao = currentDao()
                            delClasses.forEach { dao.deleteClassById(it) }
                            delTeachers.forEach { dao.deleteTeacherById(it) }
                            delExams.forEach { dao.deleteExamById(it) }
                            if (delSubjects.isNotEmpty()) {
                                val delSet = delSubjects.toSet()
                                cachedExamSubjects = cachedExamSubjects.filter { it.id !in delSet }
                                delSubjects.forEach { dao.deleteExamSubjectById(it) }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Tombstone sync error: ${e.message}")
                    }
                }
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "Tombstone listener cancelled: ${error.message}")
            }
        }
        register(tombstoneRef, tombstoneListener)

        listenList("classes", SchoolClass::class.java) { dao, classes ->
            syncMutex.withLock {
                val localMap = dao.getAllClassesList().associateBy { it.id }
                classes.forEach { item ->
                    if (SyncConflictResolver.shouldAcceptCloud(localMap[item.id]?.updatedAt, item.updatedAt)) {
                        dao.insertClass(item)
                    }
                }
            }
        }

        if (isAdminUser) {
            listenList("teachers", Teacher::class.java) { dao, teachers ->
                syncMutex.withLock {
                    val localMap = dao.getAllTeachersList().associateBy { it.id }
                    teachers.forEach { item ->
                        if (SyncConflictResolver.shouldAcceptCloud(localMap[item.id]?.updatedAt, item.updatedAt)) {
                            dao.insertTeacher(item)
                        }
                    }
                }
            }
        }

        listenList("students", Student::class.java, customParser = ::parseStudentSnapshot) { dao, students ->
            syncMutex.withLock {
                val localMap = dao.getAllStudents().associateBy { it.id }
                students.forEach { item ->
                    if (SyncConflictResolver.shouldAcceptCloud(localMap[item.id]?.updatedAt, item.updatedAt)) {
                        dao.insertStudent(item)
                    }
                }
                if (cachedExamResults.isNotEmpty()) mergeResultsWithTimestamps(dao, cachedExamResults)
                if (cachedExamResultComponents.isNotEmpty()) dao.insertExamResultComponents(cachedExamResultComponents)
                if (cachedSummaries.isNotEmpty()) mergeSummariesWithTimestamps(dao, cachedSummaries)
            }
        }

        listenList("exams", ExamDefinition::class.java) { dao, exams ->
            syncMutex.withLock {
                val localMap = dao.getAllExamsList().associateBy { it.id }
                exams.forEach { item ->
                    if (SyncConflictResolver.shouldAcceptCloud(localMap[item.id]?.updatedAt, item.updatedAt)) {
                        dao.insertExam(item)
                    }
                }
                if (cachedExamSubjects.isNotEmpty()) mergeSubjectsWithTimestamps(dao, cachedExamSubjects)
                if (cachedExamSubjectComponents.isNotEmpty()) dao.insertExamSubjectComponents(cachedExamSubjectComponents)
            }
        }

        listenList("exam_subjects", ExamSubject::class.java) { dao, subjects ->
            syncMutex.withLock {
                cachedExamSubjects = subjects
                mergeSubjectsWithTimestamps(dao, subjects)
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
                mergeResultsWithTimestamps(dao, results)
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
                mergeSummariesWithTimestamps(dao, summaries)
            }
        }

        val canReadPayments = isAdminUser || RoleGuard.hasAnyPermission(
            appContext,
            RoleGuard.PERM_COLLECT_FEE,
            RoleGuard.PERM_DUES_PAID,
            RoleGuard.PERM_TRACK_PAYMENT,
            RoleGuard.PERM_STUDENTS
        )
        if (canReadPayments) {
            listenList("fee_payments", FeePayment::class.java, customParser = ::parsePaymentSnapshot) { dao, payments ->
                syncMutex.withLock {
                    val localMap = dao.getAllPaymentsList().associateBy { it.id }
                    payments.forEach { item ->
                        if (SyncConflictResolver.shouldAcceptCloud(localMap[item.id]?.updatedAt, item.updatedAt)) {
                            dao.recordPayment(item)
                        }
                    }
                }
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
                if (listenersPaused || !snapshot.exists()) return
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

    private suspend fun mergeSubjectsWithTimestamps(dao: SchoolDao, subjects: List<ExamSubject>) {
        val localMap = dao.getAllExamSubjects().associateBy { it.id }
        val toApply = subjects.filter {
            SyncConflictResolver.shouldAcceptCloud(localMap[it.id]?.updatedAt, it.updatedAt)
        }
        if (toApply.isNotEmpty()) dao.insertExamSubjects(toApply)
    }

    private suspend fun mergeResultsWithTimestamps(dao: SchoolDao, results: List<ExamResult>) {
        val localMap = dao.getAllExamResults().associateBy { it.id }
        val toApply = results.filter {
            SyncConflictResolver.shouldAcceptCloud(localMap[it.id]?.updatedAt, it.updatedAt)
        }
        if (toApply.isNotEmpty()) dao.insertResults(toApply)
    }

    private suspend fun mergeSummariesWithTimestamps(dao: SchoolDao, summaries: List<StudentExamSummary>) {
        val localMap = dao.getAllStudentExamSummaries().associateBy { it.id }
        val toApply = summaries.filter {
            SyncConflictResolver.shouldAcceptCloud(localMap[it.id]?.updatedAt, it.updatedAt)
        }
        if (toApply.isNotEmpty()) dao.insertStudentExamSummaries(toApply)
    }

    private fun extractCloudTimestamps(parent: DataSnapshot?): Map<Long, Long> {
        if (parent == null) return emptyMap()
        val map = mutableMapOf<Long, Long>()
        parent.children.forEach { child ->
            val id = child.key?.toLongOrNull() ?: return@forEach
            val ts = child.child("updatedAt").getValue(Long::class.java) ?: 0L
            map[id] = ts
        }
        return map
    }

    fun syncAllLocalToCloud(
        context: Context,
        scope: CoroutineScope,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!FirebaseAuthManager.hasVerifiedCloudSession()) {
                    withContext(Dispatchers.Main) {
                        onComplete?.invoke(false, "Sign in with your verified account first.")
                    }
                    return@launch
                }

                val appContext = context.applicationContext
                if (!isNetworkAvailable(appContext)) {
                    withContext(Dispatchers.Main) {
                        onComplete?.invoke(false, "No internet connection available.")
                    }
                    return@launch
                }

                val db = AppDatabase.getDatabase(appContext, scope)
                val dao = db.schoolDao()
                val rtdb = getDatabase()
                val isAdminUser = RoleGuard.isAdmin(appContext)

                val classesSnap = Tasks.await(rtdb.getReference("classes").get(), 15, TimeUnit.SECONDS)
                val teachersSnap = if (isAdminUser) fetchNodeSnapshot(rtdb, "teachers") else null
                val studentsSnap = Tasks.await(rtdb.getReference("students").get(), 15, TimeUnit.SECONDS)
                val examsSnap = Tasks.await(rtdb.getReference("exams").get(), 15, TimeUnit.SECONDS)
                val subjectsSnap = Tasks.await(rtdb.getReference("exam_subjects").get(), 15, TimeUnit.SECONDS)
                val subCompSnap = fetchNodeSnapshot(rtdb, "exam_subject_components")
                val resultsSnap = Tasks.await(rtdb.getReference("exam_results").get(), 15, TimeUnit.SECONDS)
                val resCompSnap = fetchNodeSnapshot(rtdb, "exam_result_components")
                val summariesSnap = Tasks.await(rtdb.getReference("student_exam_summaries").get(), 15, TimeUnit.SECONDS)
                val paymentsSnap = fetchNodeSnapshot(rtdb, "fee_payments")
                val rulesSnap = fetchNodeSnapshot(rtdb, "late_fee_rules")

                val cloudClassTs = extractCloudTimestamps(classesSnap)
                val cloudTeacherTs = extractCloudTimestamps(teachersSnap)
                val cloudStudentTs = extractCloudTimestamps(studentsSnap)
                val cloudExamTs = extractCloudTimestamps(examsSnap)
                val cloudSubjectTs = extractCloudTimestamps(subjectsSnap)
                val cloudResultTs = extractCloudTimestamps(resultsSnap)
                val cloudSummaryTs = extractCloudTimestamps(summariesSnap)
                val cloudPaymentTs = extractCloudTimestamps(paymentsSnap)

                val classes = dao.getAllClassesList()
                val teachers = if (isAdminUser) dao.getAllTeachersList() else emptyList()
                val students = dao.getAllStudents()
                val exams = dao.getAllExamsList()
                val subjects = dao.getAllExamSubjects()
                val subjectComponents = dao.getAllExamSubjectComponents()
                val results = dao.getAllExamResults()
                val resultComponents = dao.getAllExamResultComponents()
                val summaries = dao.getAllStudentExamSummaries()
                val payments = dao.getAllPaymentsList()
                val rules = dao.getAllLateFeeRules()

                val updates = hashMapOf<String, Any?>()
                var skippedStale = 0

                classes.filter { it.id > 0L }.forEach {
                    if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudClassTs[it.id])) {
                        updates["classes/${it.id}"] = it
                    } else skippedStale++
                }
                if (isAdminUser) {
                    teachers.filter { it.id > 0L }.forEach {
                        if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudTeacherTs[it.id])) {
                            updates["teachers/${it.id}"] = it
                        } else skippedStale++
                    }
                }
                students.filter { it.id > 0L }.forEach {
                    if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudStudentTs[it.id])) {
                        updates["students/${it.id}"] = it
                    } else skippedStale++
                }
                exams.filter { it.id > 0L }.forEach {
                    if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudExamTs[it.id])) {
                        updates["exams/${it.id}"] = it
                    } else skippedStale++
                }
                subjects.filter { it.id > 0L }.forEach {
                    if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudSubjectTs[it.id])) {
                        updates["exam_subjects/${it.id}"] = it
                    } else skippedStale++
                }
                subjectComponents.filter { it.id > 0L }.forEach {
                    if (subCompSnap == null || !subCompSnap.hasChild(it.id.toString())) {
                        updates["exam_subject_components/${it.id}"] = it
                    }
                }
                results.filter { it.id > 0L }.forEach {
                    if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudResultTs[it.id])) {
                        updates["exam_results/${it.id}"] = it
                    } else skippedStale++
                }
                resultComponents.filter { it.id > 0L }.forEach {
                    if (resCompSnap == null || !resCompSnap.hasChild(it.id.toString())) {
                        updates["exam_result_components/${it.id}"] = it
                    }
                }
                summaries.filter { it.id > 0L }.forEach {
                    if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudSummaryTs[it.id])) {
                        updates["student_exam_summaries/${it.id}"] = it
                    } else skippedStale++
                }
                if (paymentsSnap != null) {
                    payments.filter { it.id > 0L }.forEach {
                        if (SyncConflictResolver.shouldUploadLocal(it.updatedAt, cloudPaymentTs[it.id])) {
                            updates["fee_payments/${it.id}"] = it
                        } else skippedStale++
                    }
                }
                if (isAdminUser && rules.isNotEmpty() && (rulesSnap == null || !rulesSnap.exists())) {
                    updates["late_fee_rules"] = rules.associateBy { it.id.toString() }
                }

                if (updates.isNotEmpty()) {
                    Tasks.await(rtdb.reference.updateChildren(updates), 30, TimeUnit.SECONDS)
                }

                withContext(Dispatchers.Main) {
                    val msg = if (updates.isEmpty()) {
                        "Cloud is already up-to-date ($skippedStale newer/matching cloud records preserved)."
                    } else {
                        "Uploaded ${updates.size} newer local record(s) ($skippedStale newer/matching cloud records preserved)!"
                    }
                    onComplete?.invoke(true, msg)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Sync to cloud failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(false, "Sync failed: ${e.message ?: "Network error"}")
                }
            }
        }
    }

    suspend fun replaceCloudWithLocalBackup(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            if (!isNetworkAvailable(appContext) || !FirebaseAuthManager.hasVerifiedCloudSession()) {
                return@withContext false
            }

            val scope = CoroutineScope(Dispatchers.IO)
            val dao = AppDatabase.getDatabase(appContext, scope).schoolDao()
            val rtdb = getDatabase()
            val now = System.currentTimeMillis()

            val classes = dao.getAllClassesList().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val teachers = dao.getAllTeachersList().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val students = dao.getAllStudents().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val exams = dao.getAllExamsList().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val subjects = dao.getAllExamSubjects().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val subjectComponents = dao.getAllExamSubjectComponents()
            val results = dao.getAllExamResults().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val resultComponents = dao.getAllExamResultComponents()
            val summaries = dao.getAllStudentExamSummaries().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val payments = dao.getAllPaymentsList().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }
            val rules = dao.getAllLateFeeRules().map { it.copy(updatedAt = maxOf(it.updatedAt, now)) }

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
                "deleted_ids" to null,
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
        scope.launch(Dispatchers.IO) {
            try {
                if (!FirebaseAuthManager.hasVerifiedCloudSession()) {
                    withContext(Dispatchers.Main) {
                        onComplete?.invoke(false, "Sign in with your verified account first.")
                    }
                    return@launch
                }

                val appContext = context.applicationContext
                if (!isNetworkAvailable(appContext)) {
                    withContext(Dispatchers.Main) {
                        onComplete?.invoke(false, "No internet connection available.")
                    }
                    return@launch
                }

                val rtdb = getDatabase()
                val isAdminUser = RoleGuard.isAdmin(appContext)
                val canReadPayments = isAdminUser || RoleGuard.hasAnyPermission(
                    appContext,
                    RoleGuard.PERM_COLLECT_FEE,
                    RoleGuard.PERM_DUES_PAID,
                    RoleGuard.PERM_TRACK_PAYMENT,
                    RoleGuard.PERM_STUDENTS
                )

                val classesSnap = Tasks.await(rtdb.getReference("classes").get(), 15, TimeUnit.SECONDS)
                val teachersSnap = if (isAdminUser) fetchNodeSnapshot(rtdb, "teachers") else null
                val studentsSnap = Tasks.await(rtdb.getReference("students").get(), 15, TimeUnit.SECONDS)
                val examsSnap = Tasks.await(rtdb.getReference("exams").get(), 15, TimeUnit.SECONDS)
                val subjectsSnap = Tasks.await(rtdb.getReference("exam_subjects").get(), 15, TimeUnit.SECONDS)
                val subCompSnap = fetchNodeSnapshot(rtdb, "exam_subject_components")
                val resultsSnap = Tasks.await(rtdb.getReference("exam_results").get(), 15, TimeUnit.SECONDS)
                val resCompSnap = fetchNodeSnapshot(rtdb, "exam_result_components")
                val summariesSnap = Tasks.await(rtdb.getReference("student_exam_summaries").get(), 15, TimeUnit.SECONDS)
                val paymentsSnap = if (canReadPayments) fetchNodeSnapshot(rtdb, "fee_payments") else null
                val rulesSnap = fetchNodeSnapshot(rtdb, "late_fee_rules")
                val tombstonesSnap = fetchNodeSnapshot(rtdb, "deleted_ids")
                val profileSnap = fetchNodeSnapshot(rtdb, "school_profile")

                syncMutex.withLock {
                    val db = AppDatabase.getDatabase(appContext, scope)
                    val dao = db.schoolDao()

                    val localClasses = dao.getAllClassesList().associateBy { it.id }
                    classesSnap.children
                        .mapNotNull { it.getValue(SchoolClass::class.java) }
                        .forEach { item ->
                            if (SyncConflictResolver.shouldAcceptCloud(localClasses[item.id]?.updatedAt, item.updatedAt)) {
                                dao.insertClass(item)
                            }
                        }

                    if (isAdminUser && teachersSnap != null) {
                        val localTeachers = dao.getAllTeachersList().associateBy { it.id }
                        teachersSnap.children
                            .mapNotNull { it.getValue(Teacher::class.java) }
                            .forEach { item ->
                                if (SyncConflictResolver.shouldAcceptCloud(localTeachers[item.id]?.updatedAt, item.updatedAt)) {
                                    dao.insertTeacher(item)
                                }
                            }
                    }

                    val localStudents = dao.getAllStudents().associateBy { it.id }
                    studentsSnap.children
                        .mapNotNull(::parseStudentSnapshot)
                        .forEach { item ->
                            if (SyncConflictResolver.shouldAcceptCloud(localStudents[item.id]?.updatedAt, item.updatedAt)) {
                                dao.insertStudent(item)
                            }
                        }

                    val localExams = dao.getAllExamsList().associateBy { it.id }
                    examsSnap.children
                        .mapNotNull { it.getValue(ExamDefinition::class.java) }
                        .forEach { item ->
                            if (SyncConflictResolver.shouldAcceptCloud(localExams[item.id]?.updatedAt, item.updatedAt)) {
                                dao.insertExam(item)
                            }
                        }

                    val subjects = subjectsSnap.children.mapNotNull { it.getValue(ExamSubject::class.java) }
                    cachedExamSubjects = subjects
                    mergeSubjectsWithTimestamps(dao, subjects)

                    val subComponents = subCompSnap?.children?.mapNotNull { it.getValue(ExamSubjectComponent::class.java) }.orEmpty()
                    cachedExamSubjectComponents = subComponents
                    if (subComponents.isNotEmpty()) dao.insertExamSubjectComponents(subComponents)

                    val results = resultsSnap.children.mapNotNull { it.getValue(ExamResult::class.java) }
                    cachedExamResults = results
                    mergeResultsWithTimestamps(dao, results)

                    val resComponents = resCompSnap?.children?.mapNotNull { it.getValue(ExamResultComponent::class.java) }.orEmpty()
                    cachedExamResultComponents = resComponents
                    if (resComponents.isNotEmpty()) dao.insertExamResultComponents(resComponents)

                    val summaries = summariesSnap.children.mapNotNull { it.getValue(StudentExamSummary::class.java) }
                    cachedSummaries = summaries
                    mergeSummariesWithTimestamps(dao, summaries)

                    if (paymentsSnap != null) {
                        val localPayments = dao.getAllPaymentsList().associateBy { it.id }
                        paymentsSnap.children
                            .mapNotNull(::parsePaymentSnapshot)
                            .forEach { item ->
                                if (SyncConflictResolver.shouldAcceptCloud(localPayments[item.id]?.updatedAt, item.updatedAt)) {
                                    dao.recordPayment(item)
                                }
                            }
                    }

                    val rules = rulesSnap?.children?.mapNotNull { it.getValue(LateFeeRule::class.java) }.orEmpty()
                    if (rules.isNotEmpty()) dao.replaceAllLateFeeRules(rules)

                    if (tombstonesSnap != null && tombstonesSnap.exists()) {
                        tombstonesSnap.child("classes").children.mapNotNull { it.key?.toLongOrNull() }
                            .forEach { dao.deleteClassById(it) }
                        tombstonesSnap.child("teachers").children.mapNotNull { it.key?.toLongOrNull() }
                            .forEach { dao.deleteTeacherById(it) }
                        tombstonesSnap.child("exams").children.mapNotNull { it.key?.toLongOrNull() }
                            .forEach { dao.deleteExamById(it) }
                        val delSubjects = tombstonesSnap.child("exam_subjects").children.mapNotNull { it.key?.toLongOrNull() }
                        if (delSubjects.isNotEmpty()) {
                            val delSet = delSubjects.toSet()
                            cachedExamSubjects = cachedExamSubjects.filter { it.id !in delSet }
                            delSubjects.forEach { dao.deleteExamSubjectById(it) }
                        }
                    }

                    if (profileSnap != null && profileSnap.exists()) {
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
                    onComplete?.invoke(true, "Cloud records merged safely (newer local edits preserved)!")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Pull error: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(false, "Failed to pull records: ${e.message}")
                }
            }
        }
    }

    fun syncSchoolProfile(context: Context) {
        if (!FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val prefs = context.getSharedPreferences("vv_school_profile", Context.MODE_PRIVATE)
            val rawPass = prefs.getString("admin_password", "India360@") ?: "India360@"
            val profileMap = mapOf(
                "school_name" to (prefs.getString("school_name", "Vivekananda Vidyamandir") ?: "Vivekananda Vidyamandir"),
                "contact_number" to (prefs.getString("contact_number", "") ?: ""),
                "email" to (prefs.getString("email", "") ?: ""),
                "address" to (prefs.getString("address", "") ?: ""),
                "admin_password" to PasswordHelper.ensureHashed(rawPass),
                "updatedAt" to System.currentTimeMillis()
            )
            attachWriteLog(getDatabase().getReference("school_profile").setValue(profileMap), "school_profile")
        } catch (e: Exception) {
            Log.e(TAG, "syncSchoolProfile error: ${e.message}", e)
        }
    }

    fun syncLateFeeRules(rules: List<LateFeeRule>) {
        if (!FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val now = System.currentTimeMillis()
            val map = rules.map { it.copy(updatedAt = if (it.updatedAt > 0L) it.updatedAt else now) }
                .associateBy { it.id.toString() }
            attachWriteLog(getDatabase().getReference("late_fee_rules").setValue(map), "late_fee_rules")
        } catch (e: Exception) {
            Log.e(TAG, "syncLateFeeRules error: ${e.message}", e)
        }
    }

    fun syncStudent(student: Student) {
        if (student.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (student.updatedAt > 0L) student else student.copy(updatedAt = System.currentTimeMillis())
            attachWriteLog(getDatabase().getReference("students").child(stamped.id.toString()).setValue(stamped), "student:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncStudent error: ${e.message}", e)
        }
    }

    fun syncPayment(payment: FeePayment) {
        if (payment.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (payment.updatedAt > 0L) payment else payment.copy(updatedAt = System.currentTimeMillis())
            attachWriteLog(getDatabase().getReference("fee_payments").child(stamped.id.toString()).setValue(stamped), "payment:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncPayment error: ${e.message}", e)
        }
    }

    fun syncClass(cls: SchoolClass) {
        if (cls.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (cls.updatedAt > 0L) cls else cls.copy(updatedAt = System.currentTimeMillis())
            val updates = mapOf<String, Any?>(
                "classes/${stamped.id}" to stamped,
                "deleted_ids/classes/${stamped.id}" to null
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "class:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncClass error: ${e.message}", e)
        }
    }

    fun syncTeacher(teacher: Teacher) {
        if (teacher.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (teacher.updatedAt > 0L) teacher else teacher.copy(updatedAt = System.currentTimeMillis())
            val updates = mapOf<String, Any?>(
                "teachers/${stamped.id}" to stamped,
                "deleted_ids/teachers/${stamped.id}" to null
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "teacher:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncTeacher error: ${e.message}", e)
        }
    }

    fun deleteTeacher(teacherId: Long) {
        if (teacherId <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val updates = mapOf<String, Any?>(
                "teachers/$teacherId" to null,
                "deleted_ids/teachers/$teacherId" to System.currentTimeMillis()
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "del_teacher:$teacherId")
        } catch (e: Exception) {
            Log.e(TAG, "deleteTeacher error: ${e.message}", e)
        }
    }

    fun deleteClass(classId: Long) {
        if (classId <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val updates = mapOf<String, Any?>(
                "classes/$classId" to null,
                "deleted_ids/classes/$classId" to System.currentTimeMillis()
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "del_class:$classId")
        } catch (e: Exception) {
            Log.e(TAG, "deleteClass error: ${e.message}", e)
        }
    }

    fun syncExam(exam: ExamDefinition) {
        if (exam.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (exam.updatedAt > 0L) exam else exam.copy(updatedAt = System.currentTimeMillis())
            val updates = mapOf<String, Any?>(
                "exams/${stamped.id}" to stamped,
                "deleted_ids/exams/${stamped.id}" to null
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "exam:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncExam error: ${e.message}", e)
        }
    }

    fun deleteExam(examId: Long) {
        if (examId <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val updates = mapOf<String, Any?>(
                "exams/$examId" to null,
                "deleted_ids/exams/$examId" to System.currentTimeMillis()
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "del_exam:$examId")
        } catch (e: Exception) {
            Log.e(TAG, "deleteExam error: ${e.message}", e)
        }
    }

    fun syncExamSubject(subject: ExamSubject) {
        if (subject.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (subject.updatedAt > 0L) subject else subject.copy(updatedAt = System.currentTimeMillis())
            val updates = mapOf<String, Any?>(
                "exam_subjects/${stamped.id}" to stamped,
                "deleted_ids/exam_subjects/${stamped.id}" to null
            )
            attachWriteLog(getDatabase().reference.updateChildren(updates), "subject:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncExamSubject error: ${e.message}", e)
        }
    }

    fun deleteExamSubjectsForExam(subjectIds: List<Long>) {
        if (!FirebaseAuthManager.hasVerifiedCloudSession()) return
        val validIds = subjectIds.filter { it > 0L }
        if (validIds.isEmpty()) return
        try {
            val now = System.currentTimeMillis()
            val updates = hashMapOf<String, Any?>()
            validIds.forEach { id ->
                updates["exam_subjects/$id"] = null
                updates["deleted_ids/exam_subjects/$id"] = now
            }
            attachWriteLog(getDatabase().reference.updateChildren(updates), "del_subjects:${validIds.size}")
        } catch (e: Exception) {
            Log.e(TAG, "deleteExamSubjectsForExam error: ${e.message}", e)
        }
    }

    fun syncExamResult(result: ExamResult) {
        if (result.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (result.updatedAt > 0L) result else result.copy(updatedAt = System.currentTimeMillis())
            attachWriteLog(getDatabase().getReference("exam_results").child(stamped.id.toString()).setValue(stamped), "result:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncExamResult error: ${e.message}", e)
        }
    }

    fun syncStudentExamSummary(summary: StudentExamSummary) {
        if (summary.id <= 0L || !FirebaseAuthManager.hasVerifiedCloudSession()) return
        try {
            val stamped = if (summary.updatedAt > 0L) summary else summary.copy(updatedAt = System.currentTimeMillis())
            attachWriteLog(getDatabase().getReference("student_exam_summaries").child(stamped.id.toString()).setValue(stamped), "summary:${stamped.id}")
        } catch (e: Exception) {
            Log.e(TAG, "syncStudentExamSummary error: ${e.message}", e)
        }
    }
}
