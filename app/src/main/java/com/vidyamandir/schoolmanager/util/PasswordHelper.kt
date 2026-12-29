package com.vidyamandir.schoolmanager.util

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object PasswordHelper {

    private const val PBKDF2_PREFIX = "pbkdf2:"
    private const val LEGACY_SHA256_PREFIX = "sha256:"
    private const val PBKDF2_ITERATIONS = 10000
    private const val PBKDF2_KEY_BITS = 256
    private const val SALT_BYTES = 16

    fun isHashed(value: String?): Boolean =
        value != null && (value.startsWith(PBKDF2_PREFIX) || value.startsWith(LEGACY_SHA256_PREFIX))

    // Always hashes raw password input with a fresh random salt (prevents pass-the-hash)
    fun hash(plain: String): String {
        val trimmed = plain.trim()
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        val derived = derivePbkdf2(trimmed, salt, PBKDF2_ITERATIONS)
        return "$PBKDF2_PREFIX$PBKDF2_ITERATIONS:${toHex(salt)}:${toHex(derived)}"
    }

    // Used only when syncing an already-stored preference value that may already be hashed
    fun ensureHashed(storedOrPlain: String): String {
        val trimmed = storedOrPlain.trim()
        return if (isHashed(trimmed)) trimmed else hash(trimmed)
    }

    fun matches(inputPlain: String, stored: String?): Boolean {
        if (stored.isNullOrBlank()) return false
        val cleanInput = inputPlain.trim()
        val cleanStored = stored.trim()
        if (cleanInput.isEmpty()) return false

        return when {
            cleanStored.startsWith(PBKDF2_PREFIX) -> verifyPbkdf2(cleanInput, cleanStored)
            cleanStored.startsWith(LEGACY_SHA256_PREFIX) -> verifyLegacySha256(cleanInput, cleanStored)
            else -> {
                if (cleanInput.startsWith(PBKDF2_PREFIX) || cleanInput.startsWith(LEGACY_SHA256_PREFIX)) {
                    false
                } else {
                    MessageDigest.isEqual(
                        cleanInput.toByteArray(Charsets.UTF_8),
                        cleanStored.toByteArray(Charsets.UTF_8)
                    )
                }
            }
        }
    }

    private fun verifyPbkdf2(inputPlain: String, stored: String): Boolean {
        return try {
            val parts = stored.removePrefix(PBKDF2_PREFIX).split(":")
            if (parts.size != 3) return false
            val iterations = parts[0].toIntOrNull()?.coerceIn(1000, 100000) ?: return false
            val salt = fromHex(parts[1]) ?: return false
            val expected = fromHex(parts[2]) ?: return false
            val actual = derivePbkdf2(inputPlain, salt, iterations)
            MessageDigest.isEqual(actual, expected)
        } catch (_: Exception) {
            false
        }
    }

    private fun verifyLegacySha256(inputPlain: String, stored: String): Boolean {
        return try {
            val expected = fromHex(stored.removePrefix(LEGACY_SHA256_PREFIX)) ?: return false
            val actual = MessageDigest.getInstance("SHA-256")
                .digest(inputPlain.toByteArray(Charsets.UTF_8))
            MessageDigest.isEqual(actual, expected)
        } catch (_: Exception) {
            false
        }
    }

    private fun derivePbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, PBKDF2_KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun toHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return try {
            ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: Exception) {
            null
        }
    }
}
