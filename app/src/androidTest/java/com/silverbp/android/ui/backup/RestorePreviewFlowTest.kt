package com.silverbp.android.ui.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.MemberMapping
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.backup.RestorePreview
import com.silverbp.android.backup.RestoreResult
import com.silverbp.android.settings.KvValue
import com.silverbp.android.sync.SettingsRestorePlan
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.ui.theme.SilverBpTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestorePreviewFlowTest {
    @get:Rule val compose = createComposeRule()

    private val preview = RestorePreview(
        backupVersion = 2, schemaVersion = 25, createdAt = 1_798_000_000_000,
        careGrantCount = 2,
        memberMappings = listOf(MemberMapping("Alex", "Sam", isOwner = true, remapped = true)),
        counts = mapOf(SyncEntityType.BP_READING to mapOf(RestoreDecision.KeepNewerLocal to 1)),
        recordCounts = mapOf(SyncEntityType.BP_READING to 1),
        localCounts = mapOf(SyncEntityType.BP_READING to 1, SyncEntityType.CHAT_MESSAGE to 12),
        unknownRecords = mapOf(120 to 3),
    )
    private val replacement = preview.copy(
        mode = ImportMode.Replace,
        counts = mapOf(SyncEntityType.BP_READING to mapOf(RestoreDecision.Insert to 1)),
        removedByReplace = mapOf(SyncEntityType.CHAT_MESSAGE to 12),
        memberMappings = listOf(MemberMapping("Alex", "Alex", isOwner = true, replacesOwner = true)),
    )

    private fun text(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun scroll(id: Int, vararg args: Any) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text(id, *args)))
    }

    private fun click(id: Int) {
        scroll(id)
        compose.onNodeWithText(text(id)).assertHeightIsAtLeast(48.dp).performClick()
    }

    @Test fun switchingModesAndChoosingBackupNeverConfirmsTheRestore() {
        var backups = 0
        var confirmations = 0
        compose.setContent {
            var mode by remember { mutableStateOf(ImportMode.Merge) }
            SilverBpTheme {
                RestorePreviewContent(
                    preview = if (mode == ImportMode.Merge) preview else replacement,
                    backupSucceeded = null,
                    onModeChange = { mode = it },
                    onConfirm = { confirmations++ },
                    onBackup = { backups++ },
                    onBack = {},
                )
            }
        }
        scroll(R.string.restore_merge)
        compose.onNodeWithText(text(R.string.restore_merge)).assertIsSelected()
        scroll(R.string.restore_local_newer)
        scroll(R.string.restore_remap_owner, "Alex", "Sam")
        scroll(R.string.restore_unknown_tag, 120, 3)
        click(R.string.restore_replace)
        scroll(R.string.restore_replace_warning, 13)
        scroll(R.string.restore_chat_loss)
        scroll(R.string.restore_grant_impact, 2)
        click(R.string.restore_review_replace)
        compose.onNodeWithText(text(R.string.restore_confirm_replace)).assertExists()
        compose.onNodeWithText(text(R.string.restore_unsupported_warning, 3)).assertExists()
        compose.onNodeWithText(text(R.string.restore_backup_first)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, backups)
            assertEquals(0, confirmations)
        }
        click(R.string.restore_review_replace)
        compose.onNodeWithText(text(R.string.restore_replace_now)).performClick()
        compose.runOnIdle { assertEquals(1, confirmations) }
    }

    @Test fun invalidRoomRecordsDisableReplace() {
        val invalid = replacement.copy(
            counts = mapOf(SyncEntityType.BP_READING to mapOf(RestoreDecision.SkipInvalid to 1)),
        )
        compose.setContent {
            SilverBpTheme { RestorePreviewContent(invalid, null, {}, {}, {}, {}) }
        }
        scroll(R.string.restore_blocked)
        scroll(R.string.restore_review_replace)
        compose.onNodeWithText(text(R.string.restore_review_replace)).assertIsNotEnabled()
    }

    @Test fun partialSuccessOffersASettingsOnlyRetryAndBlocksRepeatTaps() {
        val settings = SettingsRestorePlan(
            localFingerprint = "local",
            counts = mapOf(RestoreDecision.Update to 1),
            changes = mapOf("enable_coach" to KvValue.B(true)),
            expectedFingerprint = "current",
        )
        val failed = runBlocking {
            RestoreResult(counts = preview.counts).finishSettings(settings) { error("test write failure") }
        }
        var retries = 0
        compose.setContent {
            var state by remember { mutableStateOf(BackupOperation.Complete(failed)) }
            SilverBpTheme {
                RestoreResultContent(
                    state,
                    onRetry = {
                        retries++
                        state = state.copy(retrying = true)
                    },
                    onBack = {},
                )
            }
        }
        scroll(R.string.restore_partial)
        click(R.string.restore_retry)
        compose.onNodeWithText(text(R.string.restore_retrying)).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun completedMergeListsRevocationsAndKeepsNewerLocalSeparateFromInserts() {
        val result = RestoreResult(
            counts = preview.counts,
            memberMappings = preview.memberMappings,
            careGrantCount = 2,
            cascadeDeletes = mapOf(SyncEntityType.CHAT_MESSAGE to 2),
        )
        compose.setContent {
            SilverBpTheme { RestoreResultContent(BackupOperation.Complete(result), {}, {}) }
        }
        scroll(R.string.restore_revoked, 2)
        scroll(R.string.restore_local_newer)
        scroll(R.string.restore_cascade)
        scroll(R.string.restore_actual_details)
        scroll(R.string.restore_type_bp)
    }
}
