package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.core.network.readLimitedText
import com.silverbp.android.recognition.chat.ChatHttpException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import okhttp3.OkHttpClient
import okhttp3.Request

/** One fixed destination for the reviewed request. Credentials are supplied only at send time. */
internal class NativeCloudTransport(private val provider: RecognitionBackend, client: OkHttpClient) {
    // Custom auth headers survive some HTTP redirects. Never follow one, even to another HTTPS URL.
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun complete(
        apiKey: String,
        model: String,
        system: String,
        turns: List<ChatMessage>,
        jpeg: ByteArray? = null,
        effort: ReasoningEffort = ReasoningEffort.Low,
    ): String {
        check(NativeCloudClient.isValidApiKey(apiKey, provider)) { "Cloud provider not configured" }
        val body = nativeRequestBody(provider, model, system, turns, jpeg, effort)
        val request = Request.Builder().apply {
            when (provider) {
                RecognitionBackend.OpenAI -> {
                    url("https://api.openai.com/v1/chat/completions")
                    header("Authorization", "Bearer $apiKey")
                }
                RecognitionBackend.Anthropic -> {
                    url("https://api.anthropic.com/v1/messages")
                    header("x-api-key", apiKey)
                    header("anthropic-version", "2023-06-01")
                }
                RecognitionBackend.XAI -> {
                    url("https://api.x.ai/v1/chat/completions")
                    header("Authorization", "Bearer $apiKey")
                }
                else -> error("Unsupported cloud provider")
            }
        }.post(CloudContentBody(body)).build()

        // execute() and response reads block. A timeout or consent revocation must close the socket.
        val call = http.newCall(request)
        val cancellation = Job(currentCoroutineContext().job)
        cancellation.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        val raw = try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) throw ChatHttpException(response.code)
                response.body?.readLimitedText().orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (http: ChatHttpException) {
            throw http
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            // Transport exceptions may contain headers. Retain neither message nor cause.
            throw IOException("Cloud request failed")
        } finally {
            cancellation.complete()
        }
        currentCoroutineContext().ensureActive()
        return nativeResponseText(provider, raw)
    }

    companion object {
        val defaultClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
