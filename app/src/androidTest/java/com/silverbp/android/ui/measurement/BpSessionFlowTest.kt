package com.silverbp.android.ui.measurement

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.Member
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionRepository
import com.silverbp.android.ui.confirm.BpReadingDraft
import com.silverbp.android.ui.nav.Routes
import com.silverbp.android.ui.theme.SilverBpTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** Real session UI and ViewModel. Simulate capture/confirmation at their navigation boundary. */
@RunWith(AndroidJUnit4::class)
class BpSessionFlowTest {
    @get:Rule val compose = createComposeRule()

    private val now = Instant.parse("2026-12-26T16:00:00Z")
    private val member = Member(displayName = "Alex")
    private val memberId = member.id.toString()
    private val selected = MutableStateFlow(memberId)
    private val rows = MutableStateFlow(emptyList<BpReading>())
    private var editedId: String? = null

    private fun text(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun showSession() {
        val repository = BpSessionRepository(
            rows = { owner, id -> rows.map { list -> list.filter { it.memberId == owner && it.measurementSessionId == id } } },
            openRows = { owner -> rows.map { list -> list.filter { it.memberId == owner && it.sessionEndedAt == null } } },
            endSession = { owner, id ->
                rows.value = rows.value.map {
                    if (it.memberId == owner && it.measurementSessionId == id) it.copy(sessionEndedAt = now) else it
                }
            },
        )
        compose.setContent {
            val vm = viewModel<BpSessionViewModel> {
                BpSessionViewModel(
                    SavedStateHandle(mapOf(Routes.ARG_BP_SESSION_MEMBER to memberId)),
                    repository, selected, flowOf(listOf(member)), now = { now },
                )
            }
            SilverBpTheme {
                BpSessionScreen(
                    vm = vm,
                    onBack = {},
                    onEdit = { editedId = it },
                    onRecord = { manual ->
                        val step = checkNotNull(vm.pendingStep)
                        // Use past measurements so no wall-clock waiting is needed between clicks.
                        val at = now.minusSeconds((step.targetCount - step.sequence) * step.intervalSeconds.toLong())
                        val draft = BpReadingDraft(
                            systolic = 117 + step.sequence * 3,
                            diastolic = 74 + step.sequence * 2,
                            source = if (manual) Source.Manual else Source.CameraGemma,
                        )
                        rows.value += draft.forSession(step, at).toReading()
                        vm.acknowledge(step.sequence)
                    },
                )
            }
        }
    }

    private fun click(id: Int, vararg args: Any) {
        compose.onNodeWithText(text(id, *args)).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
    }

    @Test fun manualAndCameraActionsKeepSettingsAndExposeIndividualRecords() {
        showSession()
        click(R.string.bp_session_count_option, 3)
        click(R.string.bp_session_seconds, 90)
        click(R.string.arm_right)
        compose.onNodeWithText(text(R.string.arm_right)).assertIsSelected()
        click(R.string.manual_entry)
        click(R.string.bp_session_next)
        click(R.string.manual_entry)

        compose.onNodeWithText(text(R.string.bp_session_history_complete, 3, 3)).assertExists()
        compose.onNodeWithContentDescription("${text(R.string.a11y_blood_pressure_reading)} 123 / 78").assertExists()
        click(R.string.bp_session_full)
        click(R.string.bp_session_history_sequence, 2)
        compose.runOnIdle {
            val saved = rows.value
            assertEquals(listOf(Source.Manual, Source.CameraGemma, Source.Manual), saved.map { it.source })
            assertEquals(listOf(1, 2, 3), saved.map { it.measurementSequence })
            assertTrue(saved.all { it.arm == Arm.Right && it.memberId == memberId && it.sessionIntervalSeconds == 90 })
            assertEquals(saved[1].id.toString(), editedId)
        }
    }

    @Test fun recoveredHighReadingRequiresAcknowledgementBeforeCountdownAndEarlyEnd() {
        val first = BpReading(
            systolic = 180, diastolic = 81, timestamp = now.minusSeconds(120), memberId = memberId,
            measurementSessionId = "restored", measurementSequence = 1, sessionTargetCount = 2, sessionIntervalSeconds = 60,
        )
        rows.value = listOf(first)
        showSession()
        compose.onNodeWithText(text(R.string.bp_crisis_warning_title)).assertExists()
        compose.onNodeWithText(text(R.string.bp_session_countdown)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.confirm)).performClick()
        compose.onNodeWithContentDescription(text(R.string.bp_session_remaining, 60)).assertExists()
        compose.onNodeWithText(text(R.string.bp_session_next)).assertDoesNotExist()
        click(R.string.bp_session_finish_early)
        compose.onNodeWithText(text(R.string.bp_session_history_incomplete, 1, 2)).assertExists()
        compose.runOnIdle { assertEquals(listOf(first.copy(sessionEndedAt = now)), rows.value) }
    }

    @Test fun switchingMemberHidesAllRecordingActions() {
        showSession()
        compose.onNodeWithText(text(R.string.bp_session_start)).assertExists()
        compose.runOnIdle { selected.value = "another" }
        compose.onNodeWithText(text(R.string.bp_session_confirm_member_changed)).assertExists()
        compose.onNodeWithText(text(R.string.bp_session_start)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.manual_entry)).assertDoesNotExist()
    }
}
