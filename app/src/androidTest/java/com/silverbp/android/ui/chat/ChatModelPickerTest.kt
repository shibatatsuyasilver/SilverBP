package com.silverbp.android.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.chatModelDirectory
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.AppThemeMode
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.theme.SilverBpTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatModelPickerTest {
    @get:Rule val compose = createComposeRule()
    private val neon = ChatModel(RecognitionBackend.Cloud, "gemini-4-neon")
    private val selections = mutableListOf<Pair<ChatModel, ReasoningEffort?>>()

    private fun show(theme: AppThemeMode, current: String = neon.id) {
        val directory = UserSettings(
            recognitionBackend = RecognitionBackend.Cloud,
            geminiApiKey = "AIza-fixture",
            geminiPaidConfirmed = true,
            geminiModel = current,
            openAiApiKey = "sk-fixture",
            xaiKeyVersion = 1,
        ).chatModelDirectory(emptySet())
        compose.setContent {
            SilverBpTheme(themeMode = theme) {
                Box(Modifier.requiredSize(360.dp, 460.dp)) {
                    ChatModelPicker(
                        directory = directory,
                        categoryCount = 3,
                        onSelect = { model, effort -> selections += model to effort },
                        onRefresh = {},
                        onManage = {},
                        onDismiss = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    private fun target(action: String) =
        compose.onNodeWithTag("chat.$action.${neon.id}", useUnmergedTree = true)
            .assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    private fun checkFlagshipRow() {
        val name = compose.onNodeWithText("Gemini 4 Neon", useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        name.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        val info = target("info").fetchSemanticsNode().boundsInRoot
        val arrow = target("effort").fetchSemanticsNode().boundsInRoot
        assertFalse(info.overlaps(arrow))
        assertFalse(name.fetchSemanticsNode().boundsInRoot.overlaps(info))
        target("model")
    }

    @Test fun darkInfoAt360dpOpensDetailsWithoutSelecting() {
        show(AppThemeMode.Dark)
        checkFlagshipRow()
        target("info").performClick()
        val details = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.hud_info_gemini)
        compose.onNodeWithText(details, substring = true).assertIsDisplayed()
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
    }

    @Test fun lightModelRowAt360dpSelectsWithoutChangingEffort() {
        show(AppThemeMode.Light, current = "gemini-4-carbon")
        checkFlagshipRow()
        target("model").performClick()
        compose.runOnIdle { assertEquals(neon to null, selections.single()) }
    }

    @Test fun darkEffortAt360dpCommitsOnlyWhenALevelIsChosen() {
        show(AppThemeMode.Dark)
        target("effort").performClick()
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
        for (level in ReasoningEffort.entries) {
            val row = compose.onNodeWithTag("chat.level.${level.name}", useUnmergedTree = true)
            if (!row.isDisplayed()) row.performScrollTo()
            row.assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            if (level == ReasoningEffort.ExtraHigh) row.performClick()
        }
        compose.runOnIdle { assertEquals(neon to ReasoningEffort.ExtraHigh, selections.single()) }
    }
}
