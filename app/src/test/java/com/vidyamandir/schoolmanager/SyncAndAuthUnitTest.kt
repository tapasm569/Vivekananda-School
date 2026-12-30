package com.vidyamandir.schoolmanager

import com.vidyamandir.schoolmanager.domain.SyncConflictResolver
import com.vidyamandir.schoolmanager.util.FirebaseAuthManager
import org.junit.Assert.*
import org.junit.Test

class SyncAndAuthUnitTest {

    @Test
    fun conflictResolver_inbound_preservesNewerLocalOfflineEdit() {
        assertTrue(SyncConflictResolver.shouldAcceptCloud(localUpdatedAt = null, cloudUpdatedAt = 1000L))
        assertTrue(SyncConflictResolver.shouldAcceptCloud(localUpdatedAt = 0L, cloudUpdatedAt = 1000L))
        assertTrue(SyncConflictResolver.shouldAcceptCloud(localUpdatedAt = 1000L, cloudUpdatedAt = 2000L))
        assertFalse(SyncConflictResolver.shouldAcceptCloud(localUpdatedAt = 3000L, cloudUpdatedAt = 2000L))
        assertFalse(SyncConflictResolver.shouldAcceptCloud(localUpdatedAt = 3000L, cloudUpdatedAt = 0L))
    }

    @Test
    fun conflictResolver_outbound_preventsStalePhoneOverwritingNewerCloud() {
        assertTrue(SyncConflictResolver.shouldUploadLocal(localUpdatedAt = 1000L, cloudUpdatedAt = null))
        assertTrue(SyncConflictResolver.shouldUploadLocal(localUpdatedAt = 1000L, cloudUpdatedAt = 0L))
        assertTrue(SyncConflictResolver.shouldUploadLocal(localUpdatedAt = 2500L, cloudUpdatedAt = 2000L))
        assertFalse(SyncConflictResolver.shouldUploadLocal(localUpdatedAt = 2000L, cloudUpdatedAt = 2000L))
        assertFalse(SyncConflictResolver.shouldUploadLocal(localUpdatedAt = 1500L, cloudUpdatedAt = 2000L))
    }

    @Test
    fun authManager_phoneNormalizationAndDeterministicLookupHash() {
        assertEquals("9876543210", FirebaseAuthManager.normalizePhoneDigits("+91 98765-43210"))
        assertEquals("9876543210", FirebaseAuthManager.normalizePhoneDigits("09876543210"))
        assertEquals("9876543210", FirebaseAuthManager.normalizePhoneDigits("9876543210"))

        val h1 = FirebaseAuthManager.phoneLookupKey("+91 9876543210")
        val h2 = FirebaseAuthManager.phoneLookupKey("09876543210")
        assertEquals(h1, h2)
        assertEquals(64, h1.length)
    }
}
