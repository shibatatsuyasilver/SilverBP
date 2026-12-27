package com.silverbp.android.ui.capture

import com.silverbp.android.recognition.GlucoseRecognizerFactory
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.ImageProviderRequired
import com.silverbp.android.recognition.MachineDisplayRecognizerFactory
import com.silverbp.android.recognition.NutritionRecognizerFactory
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.RecognizerFactory
import com.silverbp.android.recognition.WeightRecognizerFactory
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoConsentTest {
    private val configured = UserSettings(
        recognitionBackend = RecognitionBackend.OpenAI,
        geminiApiKey = "gemini-test",
        geminiPaidConfirmed = true,
        openAiApiKey = "openai-test",
        anthropicApiKey = "anthropic-test",
        systemPrompt = "private BP instructions",
        userNickname = "private nickname",
    )

    @Test fun everyPhotoFeatureWaitsForTheSelectedCloudAndExposesOnlyItsOwnInput() = runTest {
        for (backend in RecognitionBackend.entries.filter { it.isCloud && it.supportsImages }) {
            val settings = MutableStateFlow(configured.copy(recognitionBackend = backend))
            suspend fun <R> review(factory: (UserSettings) -> R, bp: Boolean = false, ready: (R) -> Boolean) {
                val consent = PhotoConsent<String>(settings, includeBpPrompt = bp)
                val analysis = async(start = CoroutineStart.UNDISPATCHED) {
                    consent.recognizer("private photo", factory, ready)
                }
                assertFalse(analysis.isCompleted)
                val request = checkNotNull(consent.pending.value)
                assertEquals(backend, request.backend)
                assertEquals("private photo", request.image)
                assertEquals(if (bp) configured.systemPrompt else null, request.customPrompt)
                assertFalse(request.toString().contains("private"))
                request.decide(true)
                assertNotNull(analysis.await())
                assertNull(consent.pending.value)
            }
            review(RecognizerFactory::forSettings, bp = true) { it.isReady() }
            review(GlucoseRecognizerFactory::forSettings) { it.isReady() }
            review(WeightRecognizerFactory::forSettings) { it.isReady() }
            review(MachineDisplayRecognizerFactory::forSettings) { it.isReady() }
            review(NutritionRecognizerFactory::forSettings) { it.isReady() }
        }
    }

    @Test fun unconfirmedGeminiAndTextOnlyProvidersNeverReachPhotoReview() = runTest {
        val gemini = configured.copy(recognitionBackend = RecognitionBackend.Cloud, geminiPaidConfirmed = false)
        val settings = MutableStateFlow(gemini)
        val consent = PhotoConsent<String>(settings)
        suspend fun blocked() = runCatching {
            consent.recognizer("photo", { error("unexpected recognizer") }) { true }
        }.exceptionOrNull()
        assertTrue(blocked() is GeminiPaidTierRequired)
        settings.value = configured.copy(recognitionBackend = RecognitionBackend.XAI, xaiKeyVersion = 2)
        assertTrue(blocked() is ImageProviderRequired)
        assertNull(consent.pending.value)

        settings.value = gemini.copy(geminiPaidConfirmed = true)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { consent.recognizer("photo", { it }) { true } }
        }
        settings.value = gemini
        checkNotNull(consent.pending.value).decide(true)
        assertTrue(pending.await().exceptionOrNull() is GeminiPaidTierRequired)
    }

    @Test fun dismissalCancellationAndOldApprovalsCannotReleaseANewPhoto() = runTest {
        val consent = PhotoConsent<String>(MutableStateFlow(configured))
        fun capture(image: String) = async(start = CoroutineStart.UNDISPATCHED) {
            consent.recognizer(image, { it.recognitionBackend }) { true }
        }
        val first = capture("first")
        val old = checkNotNull(consent.pending.value)
        old.decide(false)
        assertNull(first.await())

        val second = capture("second")
        old.decide(true)
        assertFalse(second.isCompleted)
        assertEquals("second", consent.pending.value?.image)
        val duplicate = capture("third")
        assertTrue(duplicate.isCancelled)
        assertEquals("second", consent.pending.value?.image)
        second.cancelAndJoin()
        assertNull(consent.pending.value)
    }

    @Test fun changingProviderRemovingKeyOrEditingReviewedPromptInvalidatesApproval() = runTest {
        for (changed in listOf(
            configured.copy(recognitionBackend = RecognitionBackend.Anthropic),
            configured.copy(recognitionBackend = RecognitionBackend.Cloud),
            configured.copy(recognitionBackend = RecognitionBackend.Local),
            configured.copy(openAiApiKey = ""),
            configured.copy(openAiModel = "other-model"),
            configured.copy(systemPrompt = "new instructions"),
        )) {
            val settings = MutableStateFlow(configured)
            val consent = PhotoConsent<String>(settings, includeBpPrompt = true)
            val analysis = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { consent.recognizer("photo", RecognizerFactory::forSettings) { it.isReady() } }
            }
            settings.value = changed
            checkNotNull(consent.pending.value).decide(true)
            assertTrue(analysis.await().exceptionOrNull() is PhotoReviewExpired)
            assertNull(consent.pending.value)
        }
    }

    @Test fun localModelsNeverAskForCloudConsentEvenWithStoredCloudKeys() = runTest {
        for (backend in listOf(RecognitionBackend.Local, RecognitionBackend.AICore)) {
            val settings = MutableStateFlow(configured.copy(recognitionBackend = backend))
            val consent = PhotoConsent<String>(settings)
            val result = consent.recognizer("photo", { it }) { false }
            assertSame(settings.value, result)
            assertNull(consent.pending.value)
        }
    }

    @Test fun missingSelectedKeyFailsWithoutReviewOrNutritionFallback() = runTest {
        val settings = MutableStateFlow(configured.copy(openAiApiKey = ""))
        val consent = PhotoConsent<String>(settings)
        val failure = runCatching {
            consent.recognizer("photo", NutritionRecognizerFactory::forSettings) { it.isReady() }
        }.exceptionOrNull()
        assertTrue(failure is PhotoProviderUnavailable)
        assertNull(consent.pending.value)
    }
}
