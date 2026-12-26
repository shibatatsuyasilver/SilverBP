package com.silverbp.android.ui.components

import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.ui.theme.MetricAccent
import com.silverbp.android.ui.theme.SilverBpTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MetricCardTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editHistoryAndAddHaveSeparateTouchTargetsOnANarrowCard() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = context.getString(R.string.today_section_glucose)
        val count = context.getString(R.string.today_count_today, 2)
        val add = context.getString(R.string.today_record_glucose_a11y)
        val clicks = mutableListOf<String>()
        compose.setContent {
            SilverBpTheme {
                MetricCard(
                    icon = Icons.Filled.WaterDrop,
                    accent = MetricAccent.Glucose,
                    title = title,
                    value = "5.4",
                    time = count,
                    onClick = { clicks += "edit" },
                    onTimeClick = { clicks += "history" },
                    onAddAnother = { clicks += "add" },
                    addLabel = context.getString(R.string.today_record_one),
                    addCd = add,
                    modifier = Modifier.width(176.dp),
                )
            }
        }

        val bounds = listOf(hasText(title), hasText(count), hasContentDescription(add)).map { label ->
            val button = compose.onNode(label and hasClickAction())
            button.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
            button.fetchSemanticsNode().boundsInRoot
        }
        assertTrue(bounds.zipWithNext().all { (above, below) -> above.bottom <= below.top })
        compose.runOnIdle { assertEquals(listOf("edit", "history", "add"), clicks) }
    }
}
