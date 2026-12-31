package com.silverbp.android.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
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
    private val carbon = ChatModel(RecognitionBackend.Cloud, "gemini-4-carbon")
    private val grok = ChatModel(RecognitionBackend.XAI, "grok-4.7")
    private val selections = mutableListOf<Pair<ChatModel, ReasoningEffort?>>()
    private val edits = mutableListOf<Pair<ChatModel, ReasoningEffort>>()
    private val openGeneration = mutableIntStateOf(0)
    private val effortSyncNonce = mutableIntStateOf(0)
    private var refreshes = 0
    private var managed = false
    private var dismissed = false

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun show(theme: AppThemeMode, current: ChatModel = neon, paid: Boolean = true) {
        val directory = UserSettings(
            recognitionBackend = current.backend,
            geminiApiKey = "AIza-fixture",
            geminiPaidConfirmed = paid,
            geminiModel = if (current.backend == RecognitionBackend.Cloud) current.id else neon.id,
            openAiApiKey = "sk-fixture",
            xaiKeyVersion = 1,
        ).chatModelDirectory(emptySet())
        compose.setContent {
            SilverBpTheme(themeMode = theme) {
                CompositionLocalProvider(LocalReduceMotion provides true) {
                    Box(Modifier.requiredSize(360.dp, 466.dp)) {
                        ChatModelPicker(
                            directory = directory,
                            categoryCount = 3,
                            onSelect = { model, effort -> selections += model to effort },
                            onEffortChange = { model, effort -> edits += model to effort },
                            onRefresh = { refreshes++ },
                            onManage = { managed = true },
                            onDismiss = { dismissed = true },
                            openGeneration = openGeneration.intValue,
                            effortSyncNonce = effortSyncNonce.intValue,
                            animTimeSeconds = 1f,
                        )
                    }
                }
            }
        }
    }

    private fun target(tag: String) = compose.onNodeWithTag("chat.$tag", useUnmergedTree = true)
        .assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    @Test fun darkInfoAt360dpOpensDetailsWithoutSelecting() {
        show(AppThemeMode.Dark)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Gemini 4 Neon", useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        // The paragraph can occupy the row's full constraint while the label wraps its content.
        with(layouts.single()) {
            assertFalse(didOverflowHeight)
            assertFalse(isLineEllipsized(0))
            assertEquals("Gemini 4 Neon".length, getLineEnd(0, visibleEnd = true))
            assertTrue(getLineRight(0) <= size.width + 1f)
        }
        val info = target("info.${neon.id}")
        val stage = target("model.${neon.id}")
        assertFalse(info.fetchSemanticsNode().boundsInRoot.overlaps(stage.fetchSemanticsNode().boundsInRoot))
        info.performClick()
        compose.onNodeWithText(text(R.string.hud_info_gemini), substring = true).assertIsDisplayed()
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
    }

    @Test fun lightNeighborTapPreviewsAndCenterTapSelects() {
        show(AppThemeMode.Light, current = carbon)
        compose.onNodeWithTag("chat.level.ExtraHigh").assertDoesNotExist()
        target("model.${carbon.id}").performTouchInput { click(Offset(width * .96f, center.y)) }
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
        target("model.${neon.id}").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(neon to null, selections.single()) }
    }

    @Test fun customModelLabelsBothBadgeAndCapabilityWithoutPromisingImages() {
        show(AppThemeMode.Light, current = ChatModel(RecognitionBackend.Cloud, "custom-model"))
        target("model.custom-model")
        compose.onAllNodesWithText(text(R.string.hud_custom), useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText(text(R.string.hud_images)).assertDoesNotExist()
    }

    @Test fun effortDotsAndSlowScrubPersistWithoutDismissal() {
        show(AppThemeMode.Dark)
        ReasoningEffort.entries.forEach { target("level.${it.name}") }
        target("level.ExtraHigh").performClick().assertIsSelected()
        target("model.${neon.id}").performTouchInput {
            swipe(center, Offset(width * .07f, center.y), durationMillis = 650)
        }
        target("level.Low").assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(neon to ReasoningEffort.ExtraHigh, neon to ReasoningEffort.Low), edits)
            assertTrue(selections.isEmpty())
            assertFalse(dismissed)
        }
    }

    @Test fun centerTapIncludesEffortBeforeDirectoryUpdates() {
        show(AppThemeMode.Dark)
        target("level.High").performClick().assertIsSelected()
        target("model.${neon.id}").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(neon to ReasoningEffort.High, selections.single()) }
    }

    @Test fun failedSaveRestoresEffortEvenWithUnchangedDirectory() {
        show(AppThemeMode.Dark)
        target("level.High").performClick().assertIsSelected()
        compose.runOnIdle { effortSyncNonce.intValue++ }
        target("level.Low").assertIsSelected()
        target("model.${neon.id}").performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(neon to ReasoningEffort.High, edits.single())
            assertEquals(neon to null, selections.single())
        }
    }

    @Test fun reopeningRetainedPickerRestoresActiveModelAndProvider() {
        show(AppThemeMode.Light, current = carbon)
        target("model.${carbon.id}").performTouchInput { click(Offset(width * .96f, center.y)) }
        target("model.${neon.id}")
        compose.runOnIdle { openGeneration.intValue++ }
        target("model.${carbon.id}")

        target("provider.XAI").performClick()
        target("model.${grok.id}")
        compose.runOnIdle { openGeneration.intValue++ }
        target("provider.Cloud").assertIsSelected()
        target("model.${carbon.id}")
        compose.runOnIdle { assertTrue(selections.isEmpty() && edits.isEmpty()) }
    }

    @Test fun fastCenterFlickNavigatesWithoutSavingAnEffort() {
        show(AppThemeMode.Dark, current = carbon)
        target("model.${carbon.id}").performTouchInput {
            swipe(center, Offset(width * .05f, center.y), durationMillis = 75)
        }
        target("model.${neon.id}")
        compose.runOnIdle { assertTrue(edits.isEmpty() && selections.isEmpty()) }
    }

    @Test fun xaiDragIsDecorativeOnlyAndProviderActionsRemainAvailable() {
        show(AppThemeMode.Light)
        compose.onNodeWithTag("chat.provider.XAI").performClick()
        compose.onNodeWithTag("chat.level.Low").assertDoesNotExist()
        target("model.${grok.id}").performTouchInput {
            swipe(center, Offset(width * .8f, center.y), durationMillis = 400)
        }
        compose.onNodeWithContentDescription(text(R.string.hud_refresh)).performClick()
        compose.onNodeWithContentDescription(text(R.string.hud_manage)).performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertTrue(managed)
            assertTrue(selections.isEmpty() && edits.isEmpty())
        }
    }

    @Test fun talkBackCanChangeModelAndEffortBeforeConfirming() {
        show(AppThemeMode.Dark, current = carbon)
        val actions = target("model.${carbon.id}").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val next = actions.single { it.label == text(R.string.hud_next_model) }
        val increase = actions.single { it.label == text(R.string.hud_increase_effort) }
        compose.runOnIdle { assertTrue(increase.action()) }
        target("level.Medium").assertIsSelected()
        compose.runOnIdle { assertTrue(next.action()) }
        target("model.${neon.id}").performClick()
        compose.runOnIdle {
            assertEquals(carbon to ReasoningEffort.Medium, edits.single())
            assertEquals(neon to null, selections.single())
        }
    }

    @Test fun gatesDelegateToExistingSelectionPathWithoutChangingEffort() {
        show(AppThemeMode.Light, paid = false)
        target("gate.${neon.id}").performClick()
        compose.onNodeWithTag("chat.provider.Anthropic").performClick()
        target("gate.claude-haiku-5-5").performClick()
        compose.runOnIdle {
            assertEquals(neon to null, selections.first())
            assertEquals(ChatModel(RecognitionBackend.Anthropic, "claude-haiku-5-5") to null, selections.last())
            assertTrue(edits.isEmpty())
        }
    }
}
