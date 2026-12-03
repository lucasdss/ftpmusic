package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.data.security.SecretStore
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class PartyPersistedCreds(
    val sessionId: String,
    val memberToken: String,
    val deviceId: String,
)

/**
 * Durable host party credentials for process-death rebind.
 * Uses [SecretStore.commit]-style puts so values survive an immediate kill.
 */
@Singleton
class PartyCredentialStore @Inject constructor(
    private val storage: SecretStore,
) {
    fun load(): PartyPersistedCreds? {
        val sid = storage.get(SecureStorage.KEY_PARTY_SESSION_ID)?.trim().orEmpty()
        val token = storage.get(SecureStorage.KEY_PARTY_MEMBER_TOKEN)?.trim().orEmpty()
        val deviceId = storage.get(SecureStorage.KEY_PARTY_DEVICE_ID)?.trim().orEmpty()
        if (sid.isBlank() || token.isBlank() || deviceId.isBlank()) return null
        return PartyPersistedCreds(sid, token, deviceId)
    }

    fun save(sessionId: String, memberToken: String, deviceId: String) {
        storage.putAll(
            mapOf(
                SecureStorage.KEY_PARTY_SESSION_ID to sessionId,
                SecureStorage.KEY_PARTY_MEMBER_TOKEN to memberToken,
                SecureStorage.KEY_PARTY_DEVICE_ID to deviceId,
            ),
        )
    }

    fun clearSession() {
        storage.remove(SecureStorage.KEY_PARTY_SESSION_ID)
        storage.remove(SecureStorage.KEY_PARTY_MEMBER_TOKEN)
        // Keep KEY_PARTY_DEVICE_ID for lease continuity across parties.
    }

    fun clearAll() {
        storage.remove(SecureStorage.KEY_PARTY_SESSION_ID)
        storage.remove(SecureStorage.KEY_PARTY_MEMBER_TOKEN)
        storage.remove(SecureStorage.KEY_PARTY_DEVICE_ID)
    }

    /** Stable playback-node id for this install; generates once. */
    fun stableDeviceId(): String {
        val existing = storage.get(SecureStorage.KEY_PARTY_DEVICE_ID)?.trim().orEmpty()
        if (existing.isNotBlank()) return existing
        val created = "android-${UUID.randomUUID()}"
        storage.put(SecureStorage.KEY_PARTY_DEVICE_ID, created)
        return created
    }
}
