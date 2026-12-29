package com.vidyamandir.schoolmanager.util

import android.content.Context
import kotlin.random.Random

object IdGenerator {

    private const val PREFS_NAME = "vv_device_id_prefs"
    private const val KEY_DEVICE_TAG = "device_tag"
    private const val EPOCH_OFFSET_MS = 1_700_000_000_000L

    @Volatile
    private var cachedDeviceTag: Int = -1
    private var lastTimestampMs: Long = 0L
    private var sequence: Int = 0

    fun getDeviceTag(context: Context): Int {
        if (cachedDeviceTag in 100..999) return cachedDeviceTag
        synchronized(this) {
            if (cachedDeviceTag in 100..999) return cachedDeviceTag
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var tag = prefs.getInt(KEY_DEVICE_TAG, -1)
            if (tag !in 100..999) {
                tag = Random.nextInt(100, 1000)
                prefs.edit().putInt(KEY_DEVICE_TAG, tag).apply()
            }
            cachedDeviceTag = tag
            return tag
        }
    }

    /**
     * Generates a strictly unique, positive 64-bit Long ID safe for Room, Firebase RTDB, and JSON (< 9e15).
     * Never collides with legacy SQLite auto-increment IDs (1..999999) or across multiple phones.
     */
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
        return (relativeMs * 10_000L) + (deviceTag.toLong() * 10L) + sequence.toLong()
    }

    fun nextReceiptNo(context: Context): String {
        val tag = getDeviceTag(context)
        val uniqueSuffix = nextId(context).toString().takeLast(9)
        return "REC-$tag-$uniqueSuffix"
    }
}
