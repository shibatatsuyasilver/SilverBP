package com.silverbp.android.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.recognition.ProviderConnectionResult
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.theme.SilverBpTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProviderSettingsTest {
    @get:Rule val compose = createComposeRule()

    private val activations = mutableListOf<RecognitionBackend>()
    private val writes = mutableListOf<Triple<RecognitionBackend, String?, String?>>()
    private val checks = mutableListOf<Triple<RecognitionBackend, String, String>>()
    private var consentOpened = false

    private fun show(openAiKey: String = "", beforeWrite: suspend () -> Unit = {}) {
        val settings = mutableStateOf(
            UserSettings(
                recognitionBackend = RecognitionBackend.Cloud,
                geminiApiKey = "AIza-fixture",
                openAiApiKey = openAiKey,
                trainingCloudConsent = true,
            ),
        )
        compose.setContent {
            SilverBpTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ProviderSettings(
                        settings = settings.value,
                        localDownloaded = false,
                        onActivate = {
                            activations += it
                            settings.value = settings.value.copy(recognitionBackend = it)
                        },
                        save = { backend, key, model ->
                            beforeWrite()
                            writes += Triple(backend, key, model)
                            true
                        },
                        onConsent = { consentOpened = true },
                        testConnection = { backend, key, model ->
                            checks += Triple(backend, key, model)
                            ProviderConnectionResult.Connected
                        },
                    )
                }
            }
        }
    }

    private fun node(tag: String) = compose.onNodeWithTag("providers.$tag")
    private fun click(tag: String) = node(tag).performScrollTo().performClick()
    private fun dialogAction(id: Int) = compose.onNode(
        hasText(InstrumentationRegistry.getInstrumentation().targetContext.getString(id)) and
            hasAnyAncestor(isDialog()),
    )

    @Test fun swipesAndTilesBrowseUntilExplicitActivation() {
        show(openAiKey = "sk-fixture")
        node("select.Cloud").assertIsSelected()
        node("deck").performTouchInput { swipeLeft() }
        node("select.OpenAI").assertIsSelected()
        node("deck").performTouchInput { swipeRight() }
        node("select.Cloud").assertIsSelected()
        node("select.Local").performScrollTo().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        node("select.Local").assertIsSelected()
        node("key").assertDoesNotExist()
        click("select.OpenAI")
        node("model").assertExists()
        compose.runOnIdle { assertTrue(activations.isEmpty() && checks.isEmpty() && writes.isEmpty()) }
        click("activate")
        node("activate").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(RecognitionBackend.OpenAI), activations) }
    }

    @Test fun maskedDraftIsDiscardedOnSwitchAndSaveTargetsOnlyTheBrowsedProvider() {
        show()
        click("select.OpenAI")
        node("key").performScrollTo().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .performTextReplacement("sk-ant-wrong-provider")
        node("saveKey").assertIsNotEnabled()
        node("key").performTextReplacement("sk-unsaved")
        click("select.Anthropic")
        val field = node("key").fetchSemanticsNode()
        assertTrue(field.config[SemanticsProperties.EditableText].text.isEmpty())
        node("key").performScrollTo().performTextReplacement("sk-ant-new")
        click("saveKey")
        compose.runOnIdle {
            assertEquals(Triple(RecognitionBackend.Anthropic, "sk-ant-new", null), writes.single())
            assertTrue(activations.isEmpty() && checks.isEmpty())
        }
    }

    @Test fun storedKeyCheckIsReadOnlyAndOnlyConfirmedDeleteRemovesTheKey() {
        show(openAiKey = "sk-fixture")
        click("select.OpenAI")
        node("updateKey").assertExists()
        node("key").assertDoesNotExist()
        compose.onNodeWithText("sk-fixture", substring = true).assertDoesNotExist()
        node("test").performClick()
        val connected = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.provider_connected)
        compose.onNodeWithText(connected).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(Triple(RecognitionBackend.OpenAI, "sk-fixture", "gpt-5.4-mini"), checks.single())
        }
        click("deleteKey")
        dialogAction(R.string.delete).assertIsDisplayed()
        dialogAction(R.string.cancel).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(writes.isEmpty() && activations.isEmpty()) }
        click("deleteKey")
        dialogAction(R.string.delete).performClick()
        compose.runOnIdle { assertEquals(Triple(RecognitionBackend.OpenAI, "", null), writes.single()) }
    }

    @Test fun aSubmittedWriteSurvivesChangingTilesAndKeepsItsOriginalDestination() {
        val ready = CompletableDeferred<Unit>()
        show { ready.await() }
        click("select.OpenAI")
        node("key").performScrollTo().performTextReplacement("sk-new")
        click("saveKey")
        click("select.Anthropic")
        compose.runOnIdle { ready.complete(Unit) }
        compose.runOnIdle {
            assertEquals(Triple(RecognitionBackend.OpenAI, "sk-new", null), writes.single())
            assertTrue(activations.isEmpty())
        }
    }

    @Test fun customModelCannotStoreACredentialAndConsentLinkDoesNotSwitchProviders() {
        show()
        click("select.Anthropic")
        click("custom")
        node("modelDraft").performScrollTo().performTextReplacement("sk-ant-misplaced")
        node("applyModel").assertIsNotEnabled()
        node("modelDraft").performTextReplacement("claude-custom")
        click("applyModel")
        click("consent")
        compose.runOnIdle {
            assertEquals(Triple(RecognitionBackend.Anthropic, null, "claude-custom"), writes.single())
            assertTrue(consentOpened && activations.isEmpty() && checks.isEmpty())
        }
    }
}
