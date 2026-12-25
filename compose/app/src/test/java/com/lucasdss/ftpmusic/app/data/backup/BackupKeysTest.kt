package com.lucasdss.ftpmusic.app.data.backup

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupKeysTest {

    @Test
    fun `password and party tokens are secrets not prefs`() {
        assertTrue(SecureStorage.KEY_PASSWORD in BackupKeys.SECRET_KEYS)
        assertTrue(SecureStorage.KEY_PARTY_MEMBER_TOKEN in BackupKeys.SECRET_KEYS)
        assertFalse(SecureStorage.KEY_PASSWORD in BackupKeys.PREF_KEYS)
    }

    @Test
    fun `url and username are non-secret connection hints`() {
        assertTrue(SecureStorage.KEY_URL in BackupKeys.PREF_KEYS)
        assertTrue(SecureStorage.KEY_USERNAME in BackupKeys.PREF_KEYS)
        assertFalse(SecureStorage.KEY_URL in BackupKeys.SECRET_KEYS)
    }

    @Test
    fun `download quality is a pref backed up but not a secret`() {
        assertTrue(SecureStorage.KEY_DOWNLOAD_QUALITY in BackupKeys.PREF_KEYS)
        assertFalse(SecureStorage.KEY_DOWNLOAD_QUALITY in BackupKeys.SECRET_KEYS)
    }
}
