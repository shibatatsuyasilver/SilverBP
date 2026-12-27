package com.silverbp.android.recognition

import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** The only Gemini transport for photos, streaming chat and the single non-streaming fallback. */
internal class GeminiContentClient(
    private val apiKey: String,
    private val modelId: String,
    private val paidConfirmed: Boolean,
    client: OkHttpClient = photoClient,
    private val currentSettings: suspend () -> UserSettings = GeminiUsagePolicy::currentSettings,
) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    val ready = paidConfirmed && NativeCloudClient.isValidApiKey(apiKey, RecognitionBackend.Cloud) &&
        NativeCloudClient.isValidModelId(modelId)

    fun requireReady() {
        if (!paidConfirmed) throw GeminiPaidTierRequired()
        require(ready) { "Invalid Gemini configuration" }
    }

    suspend fun <T> execute(payload: String, stream: Boolean = false, read: suspend (Response) -> T): T {
        requireReady()
        val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$modelId:$action")
            .header("x-goog-api-key", apiKey)
            .apply { if (stream) header("Accept", "text/event-stream") }
            .post(CloudContentBody(payload))
            .build()

        // Re-read immediately before every send. The user may revoke or change the key
        // during image preparation, or between the stream and its explicit fallback.
        GeminiUsagePolicy.requireCurrent(apiKey, currentSettings())
        val call = http.newCall(request)
        val cancellation = Job(currentCoroutineContext().job)
        cancellation.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        return try {
            currentCoroutineContext().ensureActive()
            call.execute().use { read(it) }
        } finally {
            cancellation.complete()
        }
    }

    private companion object {
        val photoClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
