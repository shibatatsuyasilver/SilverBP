package com.silverbp.android.recognition

import com.silverbp.android.di.ServiceLocator
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal enum class ProviderConnectionResult { Connected, Rejected, ModelUnavailable, RateLimited, Failed }

private val providerClient by lazy { OkHttpClient() }

/** Look up only the saved text model. No key is handed to the UI or used for a voice session. */
internal suspend fun testXaiConnection(version: Long): ProviderConnectionResult = try {
    withContext(Dispatchers.IO) {
        val key = ServiceLocator.userSettings.readXaiApiKey(version)
        testProviderConnection(RecognitionBackend.XAI, key, XaiConfig.TEXT_MODEL)
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    ProviderConnectionResult.Failed
}

/** User-initiated model metadata lookup. No prompt, health context or persistent state is involved. */
internal suspend fun testProviderConnection(
    backend: RecognitionBackend,
    apiKey: String,
    modelId: String,
    client: OkHttpClient = providerClient,
): ProviderConnectionResult {
    if (!NativeCloudClient.isValidApiKey(apiKey, backend)) return ProviderConnectionResult.Rejected
    if (!NativeCloudClient.isValidModelId(modelId) || modelId == apiKey) {
        return ProviderConnectionResult.ModelUnavailable
    }
    val request = Request.Builder().apply {
        when (backend) {
            RecognitionBackend.Cloud -> {
                url("https://generativelanguage.googleapis.com/v1beta/models/$modelId")
                header("x-goog-api-key", apiKey)
            }
            RecognitionBackend.OpenAI -> {
                url("https://api.openai.com/v1/models/$modelId")
                header("Authorization", "Bearer $apiKey")
            }
            RecognitionBackend.Anthropic -> {
                url("https://api.anthropic.com/v1/models/$modelId")
                header("x-api-key", apiKey)
                header("anthropic-version", "2023-06-01")
            }
            RecognitionBackend.XAI -> {
                if (modelId != XaiConfig.TEXT_MODEL) return ProviderConnectionResult.ModelUnavailable
                url("https://api.x.ai/v1/models/$modelId")
                header("Authorization", "Bearer $apiKey")
            }
            else -> return ProviderConnectionResult.Rejected
        }
    }.build()
    // Custom API key headers can survive redirects. Even an injected client must stay on this host.
    val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    return suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(ProviderConnectionResult.Failed)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = when (response.use { it.code }) {
                    in 200..299 -> ProviderConnectionResult.Connected
                    400, 401, 403 -> ProviderConnectionResult.Rejected
                    404 -> ProviderConnectionResult.ModelUnavailable
                    429 -> ProviderConnectionResult.RateLimited
                    else -> ProviderConnectionResult.Failed
                }
                continuation.resume(result)
            }
        })
    }
}
