package com.vidyamandir.schoolmanager.util

import android.content.Context
import android.provider.Settings
import java.security.SecureRandom
import java.util.UUID
import kotlin.math.abs

object IdGenerator {

    private const val PREFS_NAME = "vv_device_id_prefs"
    private const val KEY_DEVICE_TAG = "device_tag_v2"
    private const val EPOCH_OFFSET_MS = 1_700_000_000_000L

    @Volatile
    private var cachedDeviceTag: Int = -1
    private var lastTimestampMs: Long = 0L
    private var sequence: Int = 0

    fun getDeviceTag(context: Context): Int {
        if (cachedDeviceTag in 1000..9999) return cachedDeviceTag
        synchronized(this) {
            if (cachedDeviceTag in 1000..9999) return cachedDeviceTag
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var tag = prefs.getInt(KEY_DEVICE_TAG, -1)
            if (tag !in 1000..9999) {
                val androidId = runCatching {
                    Settings.Secure.getString(appCtx.contentResolver, Settings.Secure.ANDROID_ID)
                }.getOrNull().orEmpty()
                val rand = SecureRandom().nextInt(9000)
                val combined = abs((androidId.hashCode() xor rand)) % 9000
                tag = 1000 + combined
                prefs.edit().putInt(KEY_DEVICE_TAG, tag).apply()
            }
            cachedDeviceTag = tag
            return tag
        }
    }

    @Synchronized
    fun nextId(context: Context): Long {
        val deviceTag = getDeviceTag(context)
        var now = System.currentTimeMillis()
        if (now < lastTimestampMs) {
            now = lastTimestampMs
        }
        if (now == lastTimestampMs) {
            sequence++
            if (sequence >= 10) {
                now = lastTimestampMs + 1L
                sequence = 0
            }
        } else {
            sequence = 0
        }
        lastTimestampMs = now
        val relativeMs = (now - EPOCH_OFFSET_MS).coerceAtLeast(100_000L)
        return (relativeMs * 100_000L) + (deviceTag.toLong() * 10L) + sequence.toLong()
    }

    fun nextReceiptNo(context: Context): String {
        val tag = getDeviceTag(context)
        val uuidPart = UUID.randomUUID().toString().replace("-", "").substring(0, 8).uppercase()
        return "REC-$tag-$uuidPart"
    }
}
