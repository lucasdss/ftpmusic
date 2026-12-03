package com.lucasdss.ftpmusic.app.data.backup

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupKeysExhaustiveTest {
    @Test
    fun `every SecureStorage KEY_ constant is classified as pref or secret`() {
        val keyConstants = SecureStorage::class.java.declaredFields
            .filter { it.name.startsWith("KEY_") }
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { field ->
                field.isAccessible = true
                field.get(null) as String
            }

        assertTrue("Expected SecureStorage KEY_ constants", keyConstants.isNotEmpty())

        val classified = BackupKeys.PREF_KEYS + BackupKeys.SECRET_KEYS
        val missing = keyConstants.filter { it !in classified }
        assertTrue(
            "Unclassified SecureStorage keys (add to BackupKeys): $missing",
            missing.isEmpty(),
        )

        val overlap = BackupKeys.PREF_KEYS.intersect(BackupKeys.SECRET_KEYS)
        assertTrue("Keys must not be both pref and secret: $overlap", overlap.isEmpty())
    }
}
