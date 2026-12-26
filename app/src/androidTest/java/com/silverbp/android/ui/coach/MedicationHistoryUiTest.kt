package com.silverbp.android.ui.coach

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.coach.MedicationTimeline
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.ui.theme.SilverBpTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MedicationHistoryUiTest {
    @get:Rule val compose = createComposeRule()
    private val med = MedicationEntity("med", "Current item", "current dose", startedAt = 0)
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Test fun doseTabDisplaysOnlyTheLinkedPrescriptionAndFlagsUnlinkedLogs() {
        val revision = MedicationRevisionEntity(
            id = "rev", medicationId = med.id, name = "Past item", dose = "past dose", kind = med.kind,
            schedulesJson = "[]", startedAt = 0, discontinuedAt = null, status = MedicationStatus.ACTIVE,
            changeType = MedicationChange.START, reason = null, effectiveAt = 0, recordedAt = 0,
        )
        val log = MedicationDoseEntity(
            id = "dose", medicationId = med.id, dayStart = 0, scheduledHour = 8, taken = true,
            updatedAt = 0, revisionId = revision.id,
        )
        val timeline = MedicationTimeline(
            med, listOf(revision), listOf(log, log.copy(id = "legacy", revisionId = null, scheduledHour = 9)),
        )
        compose.setContent { SilverBpTheme { MedicationHistory(timeline) } }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText(text(R.string.medication_changed_start)))
        val tab = text(R.string.medication_dose_history)
        list.performScrollToNode(hasText(tab))
        compose.onNodeWithText(tab).assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        list.performScrollToNode(hasText("Past item · past dose"))
        list.performScrollToNode(hasText(text(R.string.medication_legacy_dose)))
        compose.onNodeWithText("current dose", substring = true).assertDoesNotExist()
    }

    @Test fun cancellingThePermanentDeleteWarningDoesNotDelete() {
        var cancelled = 0
        var confirmed = 0
        compose.setContent {
            SilverBpTheme {
                MedicationLifecycleDialog(
                    medication = med,
                    action = MedicationAction.PermanentDelete,
                    onDismiss = { cancelled++ },
                    onConfirm = { _, _ -> confirmed++ },
                )
            }
        }
        compose.onNodeWithText(text(R.string.medication_delete_warning)).assertExists()
        compose.onNode(hasClickAction() and hasText(text(R.string.medication_delete_permanently)))
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(text(R.string.cancel)).assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle {
            assertEquals(1, cancelled)
            assertEquals(0, confirmed)
        }
    }
}
