package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.data.security.SecretRead
import com.lucasdss.ftpmusic.app.data.security.SecretStore
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyCredentialStoreTest {
    private class MapSecretStore : SecretStore {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun read(key: String): SecretRead =
            map[key]?.let { SecretRead.Ok(it) } ?: SecretRead.Missing
        override fun put(key: String, value: String): Boolean {
            map[key] = value
            return true
        }
        override fun putAll(values: Map<String, String>): Boolean {
            map.putAll(values)
            return true
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    @Test
    fun saveLoadAndClearSessionKeepsDeviceId() {
        val storage = MapSecretStore()
        val store = PartyCredentialStore(storage)
        store.save("sid", "tok", "android-dev-1")
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals("sid", loaded!!.sessionId)
        assertEquals("tok", loaded.memberToken)
        assertEquals("android-dev-1", loaded.deviceId)

        store.clearSession()
        assertNull(store.load())
        assertEquals("android-dev-1", storage.get(SecureStorage.KEY_PARTY_DEVICE_ID))
    }

    @Test
    fun stableDeviceIdGeneratesOnce() {
        val store = PartyCredentialStore(MapSecretStore())
        val a = store.stableDeviceId()
        val b = store.stableDeviceId()
        assertTrue(a.startsWith("android-"))
        assertEquals(a, b)
    }

    @Test
    fun clearAllRemovesDeviceId() {
        val storage = MapSecretStore()
        val store = PartyCredentialStore(storage)
        store.save("sid", "tok", "android-x")
        store.clearAll()
        assertNull(store.load())
        assertNull(storage.get(SecureStorage.KEY_PARTY_DEVICE_ID))
        val regenerated = store.stableDeviceId()
        assertNotEquals("android-x", regenerated)
    }

    @Test
    fun loadRequiresAllThreeFields() {
        val storage = MapSecretStore()
        val store = PartyCredentialStore(storage)
        storage.put(SecureStorage.KEY_PARTY_SESSION_ID, "sid")
        storage.put(SecureStorage.KEY_PARTY_MEMBER_TOKEN, "tok")
        assertNull(store.load())
        storage.put(SecureStorage.KEY_PARTY_DEVICE_ID, "android-1")
        assertNotNull(store.load())
    }
}
