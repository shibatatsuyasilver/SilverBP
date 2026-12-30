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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.job
import kotlinx.serialization.SerializationException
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

    suspend fun streamWithFallback(
        collector: FlowCollector<String>,
        readKey: suspend () -> String,
        model: String,
        chat: NativeChatTurns,
        jpeg: ByteArray? = null,
        effort: ReasoningEffort = ReasoningEffort.Low,
    ) {
        var emitted = false
        execute(readKey(), model, chat.system, chat.turns, jpeg, effort, stream = true)
            .onEach { emitted = true }
            .catch { error ->
                currentCoroutineContext().ensureActive()
                if (emitted) throw error
                when (error) {
                    is ChatHttpException -> if (error.statusCode !in setOf(400, 404, 405, 501)) throw error
                    is IOException -> Unit
                    else -> throw error
                }
                // Recheck the reviewed key version before the single non-streaming retry.
                emit(complete(readKey(), model, chat.system, chat.turns, jpeg, effort))
            }
            .collect(collector)
    }

    suspend fun complete(
        apiKey: String,
        model: String,
        system: String,
        turns: List<ChatMessage>,
        jpeg: ByteArray? = null,
        effort: ReasoningEffort = ReasoningEffort.Low,
    ): String = execute(apiKey, model, system, turns, jpeg, effort, stream = false).single()

    private fun execute(
        apiKey: String,
        model: String,
        system: String,
        turns: List<ChatMessage>,
        jpeg: ByteArray?,
        effort: ReasoningEffort,
        stream: Boolean,
    ): Flow<String> = flow {
        check(NativeCloudClient.isValidApiKey(apiKey, provider)) { "Cloud provider not configured" }
        val body = nativeRequestBody(provider, model, system, turns, jpeg, effort, stream)
        val request = Request.Builder().apply {
            if (stream) header("Accept", "text/event-stream")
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
        // SSE heartbeats can keep the idle read timeout from ever firing.
        if (stream && http.callTimeoutMillis == 0) call.timeout().timeout(10, TimeUnit.MINUTES)
        val cancellation = Job(currentCoroutineContext().job)
        cancellation.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) throw ChatHttpException(response.code)
                val responseBody = response.body ?: throw SerializationException("Missing cloud response")
                if (stream) {
                    responseBody.source().readNativeStream(provider) { emit(it) }
                } else {
                    val raw = responseBody.readLimitedText()
                    currentCoroutineContext().ensureActive()
                    emit(nativeResponseText(provider, raw))
                }
            }
        } finally {
            cancellation.complete()
        }
    }.catch { error ->
        // Flow.catch leaves downstream exceptions alone. Discard transport diagnostics and causes.
        currentCoroutineContext().ensureActive()
        when (error) {
            is CancellationException, is ChatHttpException, is SerializationException -> throw error
            is IOException -> throw IOException("Cloud request failed")
            is Exception -> throw IllegalStateException("Cloud request failed")
            else -> throw error
        }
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
