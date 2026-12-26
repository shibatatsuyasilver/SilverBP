package com.silverbp.android.ui.history

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.measurement.BpSessionCalculator
import com.silverbp.android.ui.theme.SilverBpTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BpSessionHistoryCardTest {
    @get:Rule val compose = createComposeRule()

    private val first = BpReading(
        memberId = "member", systolic = 132, diastolic = 81, timestamp = Instant.EPOCH,
        measurementSessionId = "session", measurementSequence = 1, sessionTargetCount = 2,
        sessionIntervalSeconds = 60, sessionEndedAt = Instant.EPOCH.plusSeconds(60),
    )
    private val second = first.copy(
        id = UUID.randomUUID(), systolic = 126, diastolic = 77, measurementSequence = 2,
        timestamp = Instant.EPOCH.plusSeconds(60),
    )

    private fun text(id: Int, vararg args: Any) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    @Test fun filteredGroupUsesFullAverageAndExposesOnlyMatchingReadingsForEditing() {
        val matches = BpSessionCalculator.calculate(listOf(second))
        val full = BpSessionCalculator.calculate(listOf(first, second))
        var edited: BpReading? = null
        compose.setContent {
            SilverBpTheme {
                BpSessionHistoryCard(
                    matches = matches, filtered = true, observeFullSession = { flowOf(full) },
                    guideline = HypertensionGuideline.Taiwan2022,
                    onEdit = { edited = it }, onDelete = {},
                )
            }
        }
        compose.onNodeWithText("129 / 79").assertExists()
        compose.onNodeWithText(text(R.string.bp_session_history_complete, 2, 2)).assertExists()
        compose.onNodeWithText(text(R.string.bp_session_history_matching, 1)).assertExists()
        val reading = compose.onNodeWithText(text(R.string.bp_session_history_sequence, 2))
        reading.assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.bp_session_history_expand))
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(text(R.string.bp_session_history_sequence, 1)).assertDoesNotExist()
        reading.performClick()
        compose.runOnIdle { assertEquals(second.id, edited?.id) }
        compose.onNodeWithContentDescription(text(R.string.bp_session_history_collapse)).performClick()
        reading.assertDoesNotExist()
    }
}
