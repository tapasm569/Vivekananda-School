package com.vidyamandir.schoolmanager.domain

object SyncConflictResolver {

    /**
     * Inbound conflict check (Cloud -> Local):
     * Accept cloud record if missing locally, if local has no timestamp (legacy), or if cloud is newer/equal.
     * Preserve local record if it has a strictly newer unsynced offline edit.
     */
    fun shouldAcceptCloud(localUpdatedAt: Long?, cloudUpdatedAt: Long): Boolean {
        if (localUpdatedAt == null) return true
        if (localUpdatedAt <= 0L) return true
        if (cloudUpdatedAt <= 0L) return false
        return cloudUpdatedAt >= localUpdatedAt
    }

    /**
     * Outbound conflict check (Local -> Cloud during manual Upload Cloud):
     * Upload local record ONLY if missing in cloud, if cloud has no timestamp (legacy), or if local is strictly newer.
     * Never let an out-of-date phone overwrite a newer cloud record.
     */
    fun shouldUploadLocal(localUpdatedAt: Long, cloudUpdatedAt: Long?): Boolean {
        if (cloudUpdatedAt == null) return true
        if (cloudUpdatedAt <= 0L && localUpdatedAt > 0L) return true
        return localUpdatedAt > cloudUpdatedAt
    }
}
