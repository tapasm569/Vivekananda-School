package com.vidyamandir.schoolmanager.util

import java.security.MessageDigest

object PasswordHelper {

    private const val PREFIX = "sha256:"

    fun isHashed(value: String?): Boolean = value != null && value.startsWith(PREFIX)

    fun hash(plain: String): String {
        val trimmed = plain.trim()
        if (trimmed.startsWith(PREFIX)) return trimmed
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(trimmed.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return PREFIX + hex
    }

    fun matches(inputPlain: String, stored: String?): Boolean {
        if (stored.isNullOrBlank()) return false
        val cleanInput = inputPlain.trim()
        val cleanStored = stored.trim()
        return if (isHashed(cleanStored)) {
            hash(cleanInput).equals(cleanStored, ignoreCase = true)
        } else {
            cleanInput == cleanStored
        }
    }
}
