package com.silverbp.android.recognition

import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiUsagePolicyTest {
    private val saved = UserSettings(recognitionBackend = RecognitionBackend.Cloud, geminiApiKey = "test-key")
    private val paid = saved.copy(geminiPaidConfirmed = true)

    @Test fun onlyGeminiCloudRequiresConfirmation() {
        assertFalse(GeminiUsagePolicy.allows(saved))
        assertTrue(GeminiUsagePolicy.allows(paid))
        for (backend in RecognitionBackend.entries.filterNot { it == RecognitionBackend.Cloud }) {
            assertTrue(GeminiUsagePolicy.allows(saved.copy(recognitionBackend = backend)))
        }
    }

    @Test fun allFivePhotoFactoriesRequireConfirmationAndNeverFallbackForXai() {
        fun photoReadiness(settings: UserSettings) = listOf(
            RecognizerFactory.forSettings(settings).isReady(),
            GlucoseRecognizerFactory.forSettings(settings).isReady(),
            WeightRecognizerFactory.forSettings(settings).isReady(),
            MachineDisplayRecognizerFactory.forSettings(settings).isReady(),
            NutritionRecognizerFactory.forSettings(settings).isReady(),
        )
        assertTrue(photoReadiness(saved).none { it })
        assertTrue(photoReadiness(paid).all { it })
        assertTrue(photoReadiness(paid.copy(
            recognitionBackend = RecognitionBackend.XAI,
            modelDownloaded = true,
            openAiApiKey = "other-key",
            xaiKeyVersion = 1L,
        )).none { it })
    }

    @Test fun photoPostChecksCurrentKeyProviderAndPaidConfirmationAtDispatch() = runTest {
        var sends = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sends++
            val request = chain.request()
            assertEquals("POST", request.method)
            assertTrue(request.url.encodedPath.endsWith(":generateContent"))
            assertTrue(checkNotNull(request.body).isOneShot())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("{}".toResponseBody()).build()
        }.build()
        var latest = paid
        val transport = GeminiContentClient(paid.geminiApiKey, paid.geminiModel, true, http) { latest }
        for (changed in listOf(
            saved,
            paid.copy(geminiApiKey = "different-key"),
            paid.copy(recognitionBackend = RecognitionBackend.OpenAI),
        )) {
            latest = changed
            val error = runCatching { transport.execute("{}") { it.code } }.exceptionOrNull()
            assertTrue(error is GeminiPaidTierRequired)
        }
        assertEquals(0, sends)
        latest = paid
        assertEquals(200, transport.execute("{}") { it.code })
        assertEquals(1, sends)
    }
}
