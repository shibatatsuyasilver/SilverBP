package com.silverbp.android.ui.history

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.search.ReadingCriteria
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.search.ValueRange
import com.silverbp.android.ui.theme.SilverBpTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdvancedFilterScreenTest {
    @get:Rule val compose = createComposeRule()

    private var applied: ReadingCriteria? = null
    private var dismissed = false

    private fun show(criteria: ReadingCriteria) {
        compose.setContent {
            SilverBpTheme {
                AdvancedFilterSheet(
                    criteria = criteria,
                    glucoseUnit = GlucoseUnit.Mmol,
                    weightUnit = WeightUnit.Lb,
                    onApply = { applied = it },
                    onDismiss = { dismissed = true },
                )
            }
        }
    }

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun applyButton() = compose.onNodeWithText(text(R.string.history_search_apply))
    private fun choose(id: Int) {
        compose.onNode(hasText(text(id)) and hasClickAction()).performScrollTo().performClick()
    }

    @Test
    fun onlySelectedTypesShowFieldsAndHiddenCriteriaAreDropped() {
        show(ReadingCriteria(arms = setOf(Arm.Left), weightKg = ValueRange(min = 70.0)))
        choose(R.string.measure_bp)
        choose(R.string.measure_weight)
        compose.onNodeWithText(text(R.string.arm_left)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.context_after_meal)).assertExists()
        choose(R.string.measure_glucose)
        applyButton().assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.history_search_select_type)).assertExists()
        choose(R.string.measure_glucose)
        choose(R.string.context_after_meal)
        choose(R.string.context_fasting)
        applyButton().performClick()
        compose.runOnIdle {
            assertEquals(
                ReadingCriteria(
                    types = setOf(ReadingType.Glucose),
                    glucoseContexts = setOf(MeasureContext.AfterMeal, MeasureContext.Fasting),
                ),
                applied,
            )
        }
    }

    @Test
    fun bpGroupsCombineAndAlternativesRemainSelected() {
        show(ReadingCriteria(types = setOf(ReadingType.Bp)))
        choose(R.string.arm_right)
        choose(R.string.posture_standing)
        choose(R.string.posture_supine)
        choose(R.string.history_search_after_medication)
        choose(R.string.history_search_flagged)
        applyButton().performClick()
        compose.runOnIdle {
            assertEquals(
                ReadingCriteria(
                    types = setOf(ReadingType.Bp),
                    arms = setOf(Arm.Right),
                    postures = setOf(Posture.Standing, Posture.Supine),
                    beforeMedication = false,
                    irregularHeartbeat = true,
                ),
                applied,
            )
        }
    }

    @Test
    fun reversedBoundsBlockApplyUntilFixedAndUsePreferredUnit() {
        show(ReadingCriteria(types = setOf(ReadingType.Glucose)))
        val name = "${text(R.string.measure_glucose)} (${text(R.string.glucose_unit_mmol)})"
        val min = compose.onNodeWithContentDescription("$name ${text(R.string.history_search_min)}")
        val max = compose.onNodeWithContentDescription("$name ${text(R.string.history_search_max)}")
        min.performScrollTo().performTextReplacement("7.5")
        max.performScrollTo().performTextReplacement("5")
        applyButton().assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.history_search_invalid_range)).assertExists()
        min.performTextReplacement("4.5")
        applyButton().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(ValueRange(GlucoseUnit.mmolToMgdl(4.5), GlucoseUnit.mmolToMgdl(5.0)), applied?.glucoseMgdl)
        }
    }

    @Test
    fun editingMaximumInPoundsPreservesExactKilogramMinimum() {
        show(ReadingCriteria(types = setOf(ReadingType.Weight), weightKg = ValueRange(min = 70.0)))
        val name = "${text(R.string.measure_weight)} (${text(R.string.weight_unit_lb)})"
        compose.onNodeWithContentDescription("$name ${text(R.string.history_search_max)}")
            .performScrollTo().performTextReplacement("200")
        applyButton().performClick()
        compose.runOnIdle {
            assertEquals(ValueRange(70.0, WeightUnit.lbToKg(200.0)), applied?.weightKg)
        }
    }

    @Test
    fun cancelLeavesAppliedCriteriaAlone() {
        show(ReadingCriteria(types = setOf(ReadingType.Bp)))
        choose(R.string.arm_left)
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.runOnIdle {
            assertTrue(dismissed)
            assertNull(applied)
        }
    }
}
