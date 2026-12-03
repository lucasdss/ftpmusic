package com.lucasdss.ftpmusic.app.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupPassphraseCryptoTest {

    @Test
    fun `round trip encrypt decrypt`() {
        val plain = """{"server_password":"s3cret","lastfm_api_key":"abc"}"""
        val blob = BackupPassphraseCrypto.encrypt(plain, "correct horse")
        assertNotEquals(plain, blob)
        assertEquals(plain, BackupPassphraseCrypto.decrypt(blob, "correct horse"))
    }

    @Test
    fun `wrong passphrase fails closed`() {
        val blob = BackupPassphraseCrypto.encrypt("hello", "right")
        assertThrows(Exception::class.java) {
            BackupPassphraseCrypto.decrypt(blob, "wrong")
        }
    }

    @Test
    fun `empty passphrase refused on encrypt`() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupPassphraseCrypto.encrypt("x", "")
        }
    }
}
