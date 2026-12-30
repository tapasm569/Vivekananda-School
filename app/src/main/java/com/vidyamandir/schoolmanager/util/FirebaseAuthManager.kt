package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.vidyamandir.schoolmanager.data.Teacher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AuthOutcome(
    val success: Boolean,
    val message: String,
    val role: String? = null,
    val uid: String = "",
    val teacherId: Long = -1L,
    val teacherName: String = "",
    val permissionsCsv: String = ""
)

data class ProvisionedTeacherAuth(
    val uid: String,
    val email: String,
    val revision: Int
)

object FirebaseAuthManager {

    private const val TAG = "FirebaseAuthManager"
    private const val PROVISIONER_APP_NAME = "vv_teacher_provisioner"
    const val ADMIN_AUTH_EMAIL = "admin@vv001.vidyamandir.app"
    const val MIN_CLOUD_PASSWORD_LEN = 6

    fun normalizePhoneDigits(phone: String): String {
        val digits = phone.filter { it.isDigit() }
        return when {
            digits.length == 12 && digits.startsWith("91") -> digits.substring(2)
            digits.length == 11 && digits.startsWith("0") -> digits.substring(1)
            else -> digits
        }
    }

    fun phoneLookupKey(phone: String): String {
        val normalized = normalizePhoneDigits(phone)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("vv001:$normalized".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun hasVerifiedCloudSession(): Boolean {
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        return user != null && !user.isAnonymous
    }

    fun currentUid(): String? = runCatching {
        val user = FirebaseAuth.getInstance().currentUser
        if (user != null && !user.isAnonymous) user.uid else null
    }.getOrNull()

    fun signOut() {
        runCatching { FirebaseAuth.getInstance().signOut() }
    }

    private fun getOrCreateSecondaryAuth(context: Context): FirebaseAuth {
        val appContext = context.applicationContext
        val primary = FirebaseApp.getInstance()
        val secondary = FirebaseApp.getApps(appContext)
            .firstOrNull { it.name == PROVISIONER_APP_NAME }
            ?: FirebaseApp.initializeApp(appContext, primary.options, PROVISIONER_APP_NAME)
        return FirebaseAuth.getInstance(secondary)
    }

    private fun buildPermissionsMap(permissionsCsv: String): Map<String, Boolean> {
        val map = mutableMapOf<String, Boolean>()
        RoleGuard.parsePermissions(permissionsCsv).forEach { key ->
            map[key] = true
        }
        return map
    }

    private fun parsePermissionsFromSnapshot(permsSnap: com.google.firebase.database.DataSnapshot): String {
        val keys = mutableListOf<String>()
        permsSnap.children.forEach { child ->
            val key = child.key ?: return@forEach
            val enabled = child.getValue(Boolean::class.java) ?: false
            if (enabled) keys.add(key)
        }
        return keys.joinToString(",")
    }

    suspend fun signInAdmin(
        context: Context,
        password: String,
        localLegacyAdminPasswordMatches: Boolean
    ): AuthOutcome = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            val auth = FirebaseAuth.getInstance()
            val rtdb = FirebaseSyncManager.getDatabase()

            var signInErr: Exception? = null
            var signedInUid: String? = null
            try {
                val res = Tasks.await(
                    auth.signInWithEmailAndPassword(ADMIN_AUTH_EMAIL, password),
                    15, TimeUnit.SECONDS
                )
                signedInUid = res.user?.uid
            } catch (e: Exception) {
                signInErr = (e.cause as? Exception) ?: e
            }

            if (signedInUid == null && localLegacyAdminPasswordMatches) {
                val isAuthNotProvisioned = signInErr is FirebaseAuthInvalidUserException ||
                    signInErr is FirebaseAuthInvalidCredentialsException
                if (isAuthNotProvisioned) {
                    if (password.length < MIN_CLOUD_PASSWORD_LEN) {
                        return@withContext AuthOutcome(
                            false,
                            "Admin password must be at least $MIN_CLOUD_PASSWORD_LEN characters for Firebase Cloud Auth."
                        )
                    }
                    try {
                        val created = Tasks.await(
                            auth.createUserWithEmailAndPassword(ADMIN_AUTH_EMAIL, password),
                            15, TimeUnit.SECONDS
                        )
                        signedInUid = created.user?.uid
                    } catch (createErr: Exception) {
                        val cause = (createErr.cause as? Exception) ?: createErr
                        if (cause is FirebaseAuthUserCollisionException) {
                            return@withContext AuthOutcome(false, "Incorrect Admin Password")
                        }
                        return@withContext AuthOutcome(
                            false,
                            "Enable Email/Password Sign-In in Firebase Console first (${cause.message ?: "Auth error"})"
                        )
                    }
                }
            }

            val uid = signedInUid ?: return@withContext AuthOutcome(
                false,
                when (signInErr) {
                    is FirebaseAuthInvalidCredentialsException, is FirebaseAuthInvalidUserException ->
                        "Incorrect Admin Password"
                    else -> "Cloud sign-in failed: ${signInErr?.message ?: "Check internet & Firebase Auth Email/Password"}"
                }
            )

            val roleRef = rtdb.getReference("user_roles").child(uid)
            val roleSnap = runCatching { Tasks.await(roleRef.get(), 10, TimeUnit.SECONDS) }.getOrNull()

            if (roleSnap == null || !roleSnap.exists()) {
                val bootstrapMap = mapOf(
                    "role" to RoleGuard.ROLE_ADMIN,
                    "active" to true,
                    "email" to ADMIN_AUTH_EMAIL,
                    "updatedAt" to System.currentTimeMillis()
                )
                try {
                    Tasks.await(roleRef.setValue(bootstrapMap), 10, TimeUnit.SECONDS)
                } catch (e: Exception) {
                    auth.signOut()
                    return@withContext AuthOutcome(
                        false,
                        "Admin role not authorized on server. Publish database.rules.json first (${e.message})"
                    )
                }
            } else {
                val role = roleSnap.child("role").getValue(String::class.java)
                val active = roleSnap.child("active").getValue(Boolean::class.java) ?: false
                if (role != RoleGuard.ROLE_ADMIN || !active) {
                    auth.signOut()
                    return@withContext AuthOutcome(false, "This account does not have active Admin access.")
                }
            }

            AuthOutcome(
                success = true,
                message = "Logged in as Administrator",
                role = RoleGuard.ROLE_ADMIN,
                uid = uid
            )
        } catch (e: Exception) {
            Log.e(TAG, "signInAdmin failed: ${e.message}", e)
            AuthOutcome(false, "Sign-in error: ${e.message ?: "Network error"}")
        }
    }

    suspend fun signInTeacher(
        context: Context,
        phoneInput: String,
        password: String
    ): AuthOutcome = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            val normalizedPhone = normalizePhoneDigits(phoneInput)
            if (normalizedPhone.length < 6) {
                return@withContext AuthOutcome(false, "Enter your registered Teacher phone number")
            }

            val rtdb = FirebaseSyncManager.getDatabase()
            val lookupKey = phoneLookupKey(normalizedPhone)
            val lookupSnap = try {
                Tasks.await(rtdb.getReference("auth_lookup").child(lookupKey).get(), 10, TimeUnit.SECONDS)
            } catch (e: Exception) {
                return@withContext AuthOutcome(false, "Cannot reach server to verify Teacher account (${e.message})")
            }

            val authEmail = lookupSnap.child("email").getValue(String::class.java)?.trim().orEmpty()
            if (authEmail.isBlank()) {
                return@withContext AuthOutcome(
                    false,
                    "Teacher account not found or not yet activated for Cloud Auth. Ask Admin to reset your password in Teachers."
                )
            }

            val auth = FirebaseAuth.getInstance()
            val uid = try {
                val res = Tasks.await(
                    auth.signInWithEmailAndPassword(authEmail, password),
                    15, TimeUnit.SECONDS
                )
                res.user?.uid
            } catch (e: Exception) {
                val cause = (e.cause as? Exception) ?: e
                return@withContext AuthOutcome(
                    false,
                    when (cause) {
                        is FirebaseAuthInvalidCredentialsException, is FirebaseAuthInvalidUserException ->
                            "Incorrect Teacher Password"
                        else -> "Teacher sign-in failed: ${cause.message ?: "Network error"}"
                    }
                )
            } ?: return@withContext AuthOutcome(false, "Authentication failed")

            val roleSnap = try {
                Tasks.await(rtdb.getReference("user_roles").child(uid).get(), 10, TimeUnit.SECONDS)
            } catch (e: Exception) {
                auth.signOut()
                return@withContext AuthOutcome(false, "Could not verify teacher permissions on server.")
            }

            val role = roleSnap.child("role").getValue(String::class.java)
            val active = roleSnap.child("active").getValue(Boolean::class.java) ?: false
            if (role != RoleGuard.ROLE_TEACHER || !active) {
                auth.signOut()
                return@withContext AuthOutcome(false, "Your Teacher account has been deactivated by Admin.")
            }

            val teacherId = roleSnap.child("teacherId").getValue(Long::class.java) ?: -1L
            val teacherName = roleSnap.child("name").getValue(String::class.java)?.ifBlank { "Teacher" } ?: "Teacher"
            val permsCsv = parsePermissionsFromSnapshot(roleSnap.child("permissions"))

            AuthOutcome(
                success = true,
                message = "Welcome Teacher $teacherName!",
                role = RoleGuard.ROLE_TEACHER,
                uid = uid,
                teacherId = teacherId,
                teacherName = teacherName,
                permissionsCsv = permsCsv
            )
        } catch (e: Exception) {
            Log.e(TAG, "signInTeacher failed: ${e.message}", e)
            AuthOutcome(false, "Sign-in error: ${e.message ?: "Network error"}")
        }
    }

    suspend fun provisionTeacherAccount(
        context: Context,
        teacherId: Long,
        name: String,
        phone: String,
        plainPassword: String,
        permissionsCsv: String,
        revision: Int,
        oldAuthUid: String = "",
        oldPhone: String = ""
    ): ProvisionedTeacherAuth = withContext(Dispatchers.IO) {
        require(plainPassword.length >= MIN_CLOUD_PASSWORD_LEN) {
            "Password must be at least $MIN_CLOUD_PASSWORD_LEN characters"
        }
        val normalizedPhone = normalizePhoneDigits(phone)
        require(normalizedPhone.length >= 6) {
            "Enter a valid phone number (at least 6 digits)"
        }

        val email = "t.$teacherId.v$revision@vv001.vidyamandir.app"
        val secondaryAuth = getOrCreateSecondaryAuth(context)
        val newUid: String
        try {
            val result = Tasks.await(
                secondaryAuth.createUserWithEmailAndPassword(email, plainPassword),
                15, TimeUnit.SECONDS
            )
            newUid = result.user?.uid ?: error("Could not create teacher auth UID")
        } finally {
            runCatching { secondaryAuth.signOut() }
        }

        val rtdb = FirebaseSyncManager.getDatabase()
        val now = System.currentTimeMillis()
        val updates = hashMapOf<String, Any?>(
            "user_roles/$newUid" to mapOf(
                "role" to RoleGuard.ROLE_TEACHER,
                "active" to true,
                "teacherId" to teacherId,
                "name" to name,
                "email" to email,
                "permissions" to buildPermissionsMap(permissionsCsv),
                "updatedAt" to now
            ),
            "auth_lookup/${phoneLookupKey(normalizedPhone)}" to mapOf(
                "email" to email,
                "teacherId" to teacherId,
                "updatedAt" to now
            )
        )
        if (oldAuthUid.isNotBlank() && oldAuthUid != newUid) {
            updates["user_roles/$oldAuthUid"] = null
        }
        if (oldPhone.isNotBlank() && normalizePhoneDigits(oldPhone) != normalizedPhone) {
            updates["auth_lookup/${phoneLookupKey(oldPhone)}"] = null
        }

        Tasks.await(rtdb.reference.updateChildren(updates), 15, TimeUnit.SECONDS)
        ProvisionedTeacherAuth(uid = newUid, email = email, revision = revision)
    }

    suspend fun syncTeacherRoleInCloud(teacher: Teacher) = withContext(Dispatchers.IO) {
        if (teacher.authUid.isBlank()) return@withContext
        val rtdb = FirebaseSyncManager.getDatabase()
        val updates = mapOf<String, Any?>(
            "user_roles/${teacher.authUid}/permissions" to buildPermissionsMap(teacher.permissions),
            "user_roles/${teacher.authUid}/name" to teacher.name,
            "user_roles/${teacher.authUid}/active" to true,
            "user_roles/${teacher.authUid}/updatedAt" to System.currentTimeMillis()
        )
        Tasks.await(rtdb.reference.updateChildren(updates), 15, TimeUnit.SECONDS)
    }

    suspend fun revokeTeacherInCloud(teacher: Teacher) = withContext(Dispatchers.IO) {
        val rtdb = FirebaseSyncManager.getDatabase()
        val updates = hashMapOf<String, Any?>()
        if (teacher.authUid.isNotBlank()) {
            updates["user_roles/${teacher.authUid}"] = null
        }
        val normPhone = normalizePhoneDigits(teacher.phone)
        if (normPhone.length >= 6) {
            updates["auth_lookup/${phoneLookupKey(normPhone)}"] = null
        }
        if (updates.isNotEmpty()) {
            Tasks.await(rtdb.reference.updateChildren(updates), 15, TimeUnit.SECONDS)
        }
    }

    suspend fun updateAdminPasswordInFirebase(newPassword: String, currentPassword: String? = null): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            try {
                if (newPassword.length < MIN_CLOUD_PASSWORD_LEN) {
                    return@withContext false to "Admin password must be at least $MIN_CLOUD_PASSWORD_LEN characters"
                }
                val user = FirebaseAuth.getInstance().currentUser
                if (user == null || user.isAnonymous) {
                    return@withContext false to "Please sign in as Admin again to change cloud password."
                }
                if (!currentPassword.isNullOrBlank()) {
                    val cred = EmailAuthProvider.getCredential(ADMIN_AUTH_EMAIL, currentPassword)
                    runCatching { Tasks.await(user.reauthenticate(cred), 10, TimeUnit.SECONDS) }
                }
                Tasks.await(user.updatePassword(newPassword), 15, TimeUnit.SECONDS)
                true to "Cloud Admin password updated!"
            } catch (e: Exception) {
                val cause = (e.cause as? Exception) ?: e
                false to "Cloud password update failed (logout & sign in again, then retry): ${cause.message}"
            }
        }
}
