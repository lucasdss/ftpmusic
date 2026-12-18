package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * equalizer.json round-trip via production [EqualizerPrefsBackup]:
 * whole floats may serialize as Int; older zips omit the entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerBackupRestoreTest {

    @Test
    fun `whole-number preamp restores as float`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        prefs.edit().clear().apply()

        val json = JSONObject()
            .put("enabled", true)
            .put("preamp", -1)
            .put("bands", "0,0,0,0,0,0,0,0,0,0")

        EqualizerPrefsBackup.apply(context, json)

        val preamp = prefs.getFloat("preamp", 99f)
        assertEquals(-1f, preamp, 0.001f)
        assertTrue(prefs.getBoolean("enabled", false))
    }

    @Test
    fun `null equalizer json leaves device prefs alone`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        prefs.edit().clear().putFloat("preamp", -4f).putBoolean("enabled", true).apply()

        EqualizerPrefsBackup.apply(context, null)

        assertEquals(-4f, prefs.getFloat("preamp", 0f), 0.001f)
        assertTrue(prefs.getBoolean("enabled", false))
    }

    @Test
    fun `snapshot restore puts original curves back`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        prefs.edit().clear().putFloat("preamp", -4f).putBoolean("enabled", true).apply()
        val snap = EqualizerPrefsBackup.snapshot(context)
        EqualizerPrefsBackup.apply(
            context,
            JSONObject().put("enabled", true).put("preamp", 6.0),
        )
        assertEquals(6f, prefs.getFloat("preamp", 0f), 0.001f)
        EqualizerPrefsBackup.restoreSnapshot(context, snap)
        assertEquals(-4f, prefs.getFloat("preamp", 0f), 0.001f)
        assertTrue(prefs.getBoolean("enabled", false))
    }
}
