package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupPendingStoreTest {

    @Test
    fun `consume returns ids once`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences(BackupPendingStore.PREFS, 0).edit().clear().commit()
        val store = BackupPendingStore(context)
        store.setPendingDownloadIds(listOf("a", "b"))
        assertTrue(store.hasPendingHeal())
        assertEquals(listOf("a", "b"), store.consumePendingDownloadIds())
        assertFalse(store.hasPendingHeal())
        assertEquals(emptyList<String>(), store.consumePendingDownloadIds())
    }

    @Test
    fun `peek returns ids without clearing`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences(BackupPendingStore.PREFS, 0).edit().clear().commit()
        val store = BackupPendingStore(context)
        store.setPendingDownloadIds(listOf("a", "b"))
        assertEquals(listOf("a", "b"), store.peekPendingDownloadIds())
        assertTrue(store.hasPendingHeal())
        assertEquals(listOf("a", "b"), store.peekPendingDownloadIds())
        store.clearPending()
        assertEquals(emptyList<String>(), store.peekPendingDownloadIds())
    }

    @Test
    fun `clearPending drops heal without consume`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences(BackupPendingStore.PREFS, 0).edit().clear().commit()
        val store = BackupPendingStore(context)
        store.setPendingDownloadIds(listOf("x"))
        store.clearPending()
        assertFalse(store.hasPendingHeal())
        assertEquals(emptyList<String>(), store.consumePendingDownloadIds())
    }
}
