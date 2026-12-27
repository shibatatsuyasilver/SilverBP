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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
    private val xaiChecks = mutableListOf<Long>()
    private var consentOpened = false

    private fun show(
        openAiKey: String = "",
        xaiKeyVersion: Long = 0,
        browseXai: Boolean = false,
        beforeWrite: suspend () -> Unit = {},
    ) {
        val settings = mutableStateOf(
            UserSettings(
                recognitionBackend = RecognitionBackend.Cloud,
                geminiApiKey = "AIza-fixture",
                openAiApiKey = openAiKey,
                xaiKeyVersion = xaiKeyVersion,
                trainingCloudConsent = true,
            ),
        )
        compose.setContent {
            SilverBpTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ProviderSettings(
                        settings = settings.value,
                        localDownloaded = false,
                        browseXai = browseXai,
                        onActivate = {
                            activations += it
                            settings.value = settings.value.copy(recognitionBackend = it)
                        },
                        save = { backend, key, model ->
                            beforeWrite()
                            writes += Triple(backend, key, model)
                            if (backend == RecognitionBackend.XAI && key != null) {
                                settings.value = settings.value.copy(xaiKeyVersion = if (key.isEmpty()) 0 else xaiKeyVersion + 1)
                            }
                            true
                        },
                        onGeminiPaidConfirmed = { confirmed, expectedKey ->
                            assertEquals(settings.value.geminiApiKey, expectedKey)
                            settings.value = settings.value.copy(geminiPaidConfirmed = confirmed)
                        },
                        onConsent = { consentOpened = true },
                        testConnection = { backend, key, model ->
                            checks += Triple(backend, key, model)
                            ProviderConnectionResult.Connected
                        },
                        testXai = { version ->
                            xaiChecks += version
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

    @Test fun geminiConfirmationIsReversibleAndMetadataTestLeavesItOff() {
        show()
        node("geminiPaid").assertIsOff()
        click("test")
        compose.runOnIdle { assertEquals(RecognitionBackend.Cloud, checks.single().first) }
        node("geminiPaid").assertIsOff()
        click("geminiPaid")
        node("geminiPaid").assertIsOn()
        click("geminiPaid")
        node("geminiPaid").assertIsOff()
        click("select.XAI")
        node("geminiPaid").assertDoesNotExist()
    }

    @Test fun coachShortcutBrowsesXaiWithoutChangingTheActiveTextProvider() {
        show(browseXai = true)
        node("select.XAI").assertIsSelected()
        node("activate").assertExists()
        node("key").assertExists()
        compose.runOnIdle { assertTrue(activations.isEmpty() && writes.isEmpty() && xaiChecks.isEmpty()) }
    }

    @Test fun xaiChecksOnlyTheTextModelAndChangingTheKeyClearsTheResult() {
        show(xaiKeyVersion = 7)
        assertEquals(
            listOf(RecognitionBackend.Cloud, RecognitionBackend.OpenAI, RecognitionBackend.Anthropic,
                RecognitionBackend.XAI, RecognitionBackend.Local),
            deckProviders,
        )
        click("select.XAI")
        node("select.XAI").assertIsSelected()
        node("model").assert(hasText("grok-4.7"))
        node("custom").assertDoesNotExist()
        click("test")
        val connected = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.provider_xai_connected)
        compose.onNodeWithText(connected).assertIsDisplayed()
        click("updateKey")
        node("key").performScrollTo().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .performTextReplacement("xai-replacement")
        click("saveKey")
        node("select.XAI").assertIsSelected()
        compose.onNodeWithText(connected).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(7L), xaiChecks)
            assertEquals(Triple(RecognitionBackend.XAI, "xai-replacement", null), writes.single())
            assertTrue(checks.isEmpty() && activations.isEmpty())
        }
        click("activate")
        compose.runOnIdle { assertEquals(listOf(RecognitionBackend.XAI), activations) }
    }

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
            assertEquals(Triple(RecognitionBackend.OpenAI, "sk-fixture", "gpt-6.2-sol"), checks.single())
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
