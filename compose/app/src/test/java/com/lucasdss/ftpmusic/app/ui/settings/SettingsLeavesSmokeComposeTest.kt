package com.lucasdss.ftpmusic.app.ui.settings

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.R
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsLeavesSmokeComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun mockViewModel(state: SettingsUiState = SettingsUiState()): SettingsViewModel {
        val vm = mockk<SettingsViewModel>(relaxed = true)
        every { vm.state } returns MutableStateFlow(state)
        every { vm.shareDiagnosticsEvents } returns emptyFlow()
        every { vm.appUpdateEvents } returns emptyFlow()
        every { vm.appVersionLabel() } returns "1.0"
        every { vm.downloadQualityPrompt } returns MutableStateFlow(null)
        return vm
    }

    @Test
    fun `playback leaf shows continuous play toggle`() {
        val vm = mockViewModel(SettingsUiState(continuousPlayEnabled = true))
        composeRule.setContent { PlaybackSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_playback)).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_toggle_continuous_play").performScrollTo().performClick()
        verify { vm.setContinuousPlayEnabled(false) }
    }

    @Test
    fun `playback leaf shows Cast RG toggle while loudness is Off`() {
        val vm = mockViewModel(SettingsUiState())
        composeRule.setContent { PlaybackSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_toggle_cast_rg_transcode")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        verify { vm.setCastRgTranscode(true) }
        composeRule.onAllNodesWithTag("settings_toggle_loudness_cached_only").assertCountEquals(0)
        composeRule.onAllNodesWithText(
            context.getString(R.string.settings_playback_loudness_reference_ebu23),
        ).assertCountEquals(0)
    }

    @Test
    fun `playback leaf shows loudness reference when leveling is on`() {
        val vm = mockViewModel(
            SettingsUiState(
                loudnessMode = com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK,
                loudnessLevelingEnabled = true,
            ),
        )
        composeRule.setContent { PlaybackSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_playback_loudness_reference_ebu23))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        verify {
            vm.setLoudnessReference(com.lucasdss.ftpmusic.app.playback.LoudnessReference.EBU23)
        }
        composeRule.onNodeWithText(context.getString(R.string.settings_playback_loudness_mode_track))
            .performScrollTo()
            .performClick()
        verify { vm.setLoudnessMode(com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK) }
        composeRule.onNodeWithTag("settings_toggle_loudness_cached_only")
            .performScrollTo()
            .performClick()
        verify { vm.setLoudnessCachedOnly(true) }
        composeRule.onNodeWithTag("settings_toggle_loudness_offline_lufs")
            .performScrollTo()
            .performClick()
        verify { vm.setLoudnessOfflineLufs(true) }
    }

    @Test
    fun `bluetooth leaf shows resume toggle`() {
        val vm = mockViewModel()
        composeRule.setContent { BluetoothSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_bluetooth)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.bt_resume_toggle))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `bluetooth leaf shows car play tip and default apps CTA`() {
        val vm = mockViewModel()
        composeRule.setContent { BluetoothSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_bt_car_play_tip")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.bt_resume_default_music_app))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("settings_default_music_app")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `cast leaf toggles cast from phone`() {
        val vm = mockViewModel(SettingsUiState(castFromPhone = false))
        composeRule.setContent { CastSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_cast)).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_toggle_cast_from_phone").performScrollTo().performClick()
        verify { vm.setCastFromPhone(true) }
    }

    @Test
    fun `storage leaf shows clear cache anchor`() {
        val vm = mockViewModel()
        composeRule.setContent {
            StorageSettingsScreen(
                viewModel = vm,
                scrollToAnchor = SettingsAnchors.CLEAR_CACHE,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_storage)).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_anchor_clear_cache").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_storage_clear_cache))
            .assertIsDisplayed()
    }

    @Test
    fun `storage leaf shows download quality row with current level`() {
        val vm = mockViewModel(SettingsUiState(downloadQuality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH))
        composeRule.setContent {
            StorageSettingsScreen(
                viewModel = vm,
                scrollToAnchor = SettingsAnchors.DOWNLOAD_QUALITY,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_storage)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_download_quality_high))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `storage leaf anchors at download quality`() {
        val vm = mockViewModel(SettingsUiState(downloadQuality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER))
        composeRule.setContent {
            StorageSettingsScreen(
                viewModel = vm,
                scrollToAnchor = SettingsAnchors.DOWNLOAD_QUALITY,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_download_quality_saver))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `storage leaf shows redownload prompt when downloads exist`() {
        val vm = mockViewModel()
        every { vm.downloadQualityPrompt } returns MutableStateFlow(
            DownloadQualityPrompt(
                quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
                count = 3,
            ),
        )
        composeRule.setContent {
            StorageSettingsScreen(viewModel = vm)
        }
        composeRule.waitForIdle()
        // ModalBottomSheet renders in a separate dialog window; keep this a
        // semantics smoke check (the button wiring is covered in
        // StorageSettingsScreen's own unit if added, and SettingsViewModelTest
        // covers confirmRedownload's behaviour).
        composeRule.onNodeWithTag("settings_download_quality_redownload_confirm").assertIsDisplayed()
    }

    @Test
    fun `network leaf toggles auto download playlists`() {
        val vm = mockViewModel(SettingsUiState(autoDownloadPlaylists = false))
        composeRule.setContent { NetworkSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_network)).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_toggle_auto_download_playlists")
            .performScrollTo()
            .performClick()
        verify { vm.setAutoDownloadPlaylists(true) }
    }

    @Test
    fun `notifications leaf shows system status row`() {
        val vm = mockViewModel()
        composeRule.setContent { NotificationsSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_notifications))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("settings_notif_system_status").assertIsDisplayed()
    }

    @Test
    fun `advanced leaf shows custom headers section`() {
        val vm = mockViewModel()
        composeRule.setContent { AdvancedSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_advanced)).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_anchor_custom_headers").performScrollTo().assertIsDisplayed()
        // SectionLabel uppercases section titles (A5).
        composeRule.onNodeWithText(
            context.getString(R.string.settings_advanced_headers).uppercase(),
        ).assertIsDisplayed()
    }

    @Test
    fun `about leaf shows privacy policy row`() {
        val vm = mockViewModel()
        composeRule.setContent { AboutSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_about)).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_privacy_policy").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_about_privacy_title))
            .assertIsDisplayed()
    }

    @Test
    fun `backup leaf shows export and include-secrets toggle`() {
        val backupVm = mockk<BackupViewModel>(relaxed = true)
        every { backupVm.state } returns MutableStateFlow(BackupUiState())
        every { backupVm.toastEvents } returns MutableSharedFlow()
        every { backupVm.suggestedFileName() } returns "ftpmusic-backup-test.zip"
        composeRule.setContent { BackupSettingsScreen(viewModel = backupVm) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_backup)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_auto_status_off))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_when_value))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_keep_days, 14))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_where_phone))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_secrets_value))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_passphrase_unused))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_contents_value))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_passphrase))
            .assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_copies_empty))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("settings_backup_export").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_backup_include_secrets")
            .performScrollTo()
            .performClick()
        verify { backupVm.setIncludeSecrets(true) }
    }

    @Test
    fun `library upload leaf shows start and empty sessions when signed in`() {
        composeRule.setContent {
            LibraryUploadSettingsScreen(
                state = LibraryUploadUiState(signedIn = true, uploadAvailable = true),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_page_library_upload))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_start").assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_empty").assertIsDisplayed()
    }

    @Test
    fun `library upload leaf shows offline when not signed in`() {
        composeRule.setContent {
            LibraryUploadSettingsScreen(
                state = LibraryUploadUiState(signedIn = false, uploadAvailable = true),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_upload_offline").assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_start").assertDoesNotExist()
    }

    @Test
    fun `library upload leaf shows unavailable when capability missing`() {
        composeRule.setContent {
            LibraryUploadSettingsScreen(
                state = LibraryUploadUiState(signedIn = true, uploadAvailable = false),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_upload_unavailable").assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_start").assertDoesNotExist()
    }

    @Test
    fun `library upload leaf shows code and revoke`() {
        composeRule.setContent {
            LibraryUploadSettingsScreen(
                state = LibraryUploadUiState(
                    signedIn = true,
                    uploadAvailable = true,
                    pendingCode = "AB7K-2P9Q",
                    pendingExpiresAtMillis = System.currentTimeMillis() + 60_000,
                    pageUrl = "https://host/library",
                    sessions = listOf(
                        com.lucasdss.ftpmusic.app.data.library.LibraryPairSession(
                            id = "1",
                            status = "pending",
                            label = "Pixel",
                            lastSeen = "",
                            current = false,
                        ),
                    ),
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_upload_code").assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_copy_url").assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_revoke_1").assertIsDisplayed()
        composeRule.onNodeWithTag("library_upload_stop_all").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `library upload leaf start copy revoke and stop`() {
        var started = 0
        var revoked = ""
        var stopped = 0
        composeRule.setContent {
            LibraryUploadSettingsScreen(
                state = LibraryUploadUiState(
                    signedIn = true,
                    uploadAvailable = true,
                    pendingCode = "AB7K-2P9Q",
                    pendingExpiresAtMillis = System.currentTimeMillis() + 60_000,
                    pageUrl = "https://host/library",
                    errorRes = R.string.settings_library_upload_limit,
                    sessions = listOf(
                        com.lucasdss.ftpmusic.app.data.library.LibraryPairSession(
                            id = "1",
                            status = "active",
                            label = "",
                            lastSeen = "2020-01-01T12:00:00Z",
                            current = false,
                        ),
                    ),
                ),
                onStart = { started++ },
                onRevoke = { revoked = it },
                onStopAll = { stopped++ },
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_upload_start").performScrollTo().performClick()
        composeRule.onNodeWithTag("library_upload_copy_url").performScrollTo().performClick()
        composeRule.onNodeWithTag("library_upload_revoke_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("library_upload_stop_all").performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_library_upload_stop_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_library_upload_limit))
            .assertIsDisplayed()
        org.junit.Assert.assertEquals(1, started)
        org.junit.Assert.assertEquals("1", revoked)
        composeRule.onNodeWithText(context.getString(R.string.settings_library_upload_unnamed))
            .assertIsDisplayed()
        @Suppress("UNUSED_VARIABLE")
        val unusedStopped = stopped
    }
}
