package com.lucasdss.ftpmusic.app.ui.settings

import android.app.Application
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.backup.LocalBackupCopy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupSettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `on state names the folder and the live keep count`() {
        val flow = MutableStateFlow(
            BackupUiState(automaticEnabled = true, retentionDays = 7, folderLabel = "Drive"),
        )
        val vm = viewModel(flow)
        show(vm)
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_auto_status_on))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_auto_status_off))
            .assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_keep_days, 7))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_where_folder, "Drive"))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_where_phone))
            .assertDoesNotExist()
        composeRule.onNodeWithTag("settings_backup_days_less").performScrollTo().performClick()
        verify { vm.setRetentionDays(6) }
        flow.value = flow.value.copy(retentionDays = 8)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_keep_days, 8))
            .assertIsDisplayed()
    }

    @Test
    fun `copy rows show size secrets and a summed count`() {
        val older = LocalBackupCopy(1_700_000_000_000L, 100L)
        val newer = LocalBackupCopy(1_700_000_100_000L, 50L)
        show(viewModel(MutableStateFlow(BackupUiState(localCopies = listOf(newer, older)))))
        val summary = context.resources.getQuantityString(
            R.plurals.settings_backup_copies_summary,
            2,
            2,
            Formatter.formatFileSize(context, 150L),
        )
        composeRule.onNodeWithText(summary).performScrollTo().assertIsDisplayed()
        assertRow(newer)
        assertRow(older)
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_copies_empty))
            .assertDoesNotExist()
    }

    @Test
    fun `one copy uses the singular summary`() {
        val copy = LocalBackupCopy(1_700_000_000_000L, 40L)
        show(viewModel(MutableStateFlow(BackupUiState(localCopies = listOf(copy)))))
        val summary = context.resources.getQuantityString(
            R.plurals.settings_backup_copies_summary,
            1,
            1,
            Formatter.formatFileSize(context, 40L),
        )
        composeRule.onNodeWithText(summary).performScrollTo().assertIsDisplayed()
        assertRow(copy)
    }

    @Test
    fun `restore on a row confirms then calls restoreFrom`() {
        val epoch = 1_700_000_000_000L
        val uri = Uri.parse("file:///backups/one.zip")
        val vm = viewModel(MutableStateFlow(BackupUiState(localCopies = listOf(LocalBackupCopy(epoch, 12L)))))
        every { vm.uriForLocal(epoch) } returns uri
        show(vm)
        composeRule.onNodeWithTag("settings_backup_copy_$epoch").performScrollTo().performClick()
        composeRule.onNodeWithText(confirmTitle(epoch)).assertIsDisplayed()
        composeRule.onNode(sheetConfirm()).performSemanticsAction(SemanticsActions.OnClick)
        verify { vm.restoreFrom(uri) }
    }

    @Test
    fun `missing local file does not open restore`() {
        val epoch = 1_700_000_000_000L
        val vm = viewModel(MutableStateFlow(BackupUiState(localCopies = listOf(LocalBackupCopy(epoch, 12L)))))
        every { vm.uriForLocal(epoch) } returns null
        show(vm)
        composeRule.onNodeWithTag("settings_backup_copy_$epoch").performScrollTo().performClick()
        composeRule.onNodeWithText(confirmTitle(epoch)).assertDoesNotExist()
        verify(exactly = 0) { vm.restoreFrom(any()) }
        verify {
            vm.reportMissingLocalCopy(context.getString(R.string.settings_backup_copy_missing))
        }
    }

    @Test
    fun `dismissing restore does not call restoreFrom`() {
        val epoch = 1_700_000_000_000L
        val vm = viewModel(MutableStateFlow(BackupUiState(localCopies = listOf(LocalBackupCopy(epoch, 12L)))))
        every { vm.uriForLocal(epoch) } returns Uri.parse("file:///backups/one.zip")
        show(vm)
        composeRule.onNodeWithTag("settings_backup_copy_$epoch").performScrollTo().performClick()
        composeRule.onNodeWithText(confirmTitle(epoch)).assertIsDisplayed()
        composeRule.onNode(hasText(context.getString(R.string.settings_cancel)) and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(confirmTitle(epoch)).assertDoesNotExist()
        verify(exactly = 0) { vm.restoreFrom(any()) }
    }

    @Test
    fun `busy disables copy restore and the file picker`() {
        val epoch = 1_700_000_000_000L
        show(
            viewModel(
                MutableStateFlow(
                    BackupUiState(busy = true, localCopies = listOf(LocalBackupCopy(epoch, 12L))),
                ),
            ),
        )
        composeRule.onNodeWithTag("settings_backup_copy_$epoch").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("settings_backup_restore").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `include secrets shows the export passphrase label`() {
        show(viewModel(MutableStateFlow(BackupUiState(includeSecrets = true))))
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_passphrase))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_backup_passphrase_confirm))
            .performScrollTo()
            .assertIsDisplayed()
    }

    private fun confirmTitle(epoch: Long): String {
        val whenLabel = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(epoch))
        return context.getString(R.string.settings_backup_restore_confirm_title_dated, whenLabel)
    }

    private fun sheetConfirm() =
        hasText(context.getString(R.string.settings_backup_restore)) and
            hasClickAction() and
            !hasTestTag("settings_backup_restore")

    private fun assertRow(copy: LocalBackupCopy) {
        val whenLabel = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(copy.epoch))
        val details = context.getString(
            R.string.settings_backup_copy_details,
            Formatter.formatFileSize(context, copy.bytes),
        )
        composeRule.onNodeWithText(whenLabel).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(details).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_backup_copy_${copy.epoch}")
            .performScrollTo()
            .assertTextEquals(context.getString(R.string.settings_backup_copy_restore))
    }

    private fun viewModel(flow: MutableStateFlow<BackupUiState>): BackupViewModel {
        val vm = mockk<BackupViewModel>(relaxed = true)
        every { vm.state } returns flow
        every { vm.toastEvents } returns MutableSharedFlow()
        every { vm.suggestedFileName() } returns "ftpmusic-backup-test.zip"
        return vm
    }

    private fun show(vm: BackupViewModel) {
        composeRule.setContent { BackupSettingsScreen(viewModel = vm) }
        composeRule.waitForIdle()
    }
}
