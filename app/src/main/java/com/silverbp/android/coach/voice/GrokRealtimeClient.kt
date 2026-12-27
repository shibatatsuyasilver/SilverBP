package com.silverbp.android.coach.voice

import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.XaiConfig
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

internal interface VoiceConnection {
    suspend fun connect(keyVersion: Long, onEvent: (GrokEvent) -> Unit)
    fun update(config: VoiceConfig): Boolean
    fun append(pcm: ByteArray): Boolean
    fun cancelResponse(): Boolean
    fun close()
}

/** One socket per reviewed call. The key supplier must return blank for a stale version. */
internal class GrokRealtimeClient(
    client: OkHttpClient = defaultHttp,
    private val readKey: suspend (Long) -> String,
) : VoiceConnection {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var manualTurns = false

    override suspend fun connect(keyVersion: Long, onEvent: (GrokEvent) -> Unit) {
        try {
            val key = if (keyVersion > 0) readKey(keyVersion) else ""
            if (!NativeCloudClient.isValidApiKey(key, RecognitionBackend.XAI)) {
                onEvent(GrokEvent.Failure(if (key.isBlank()) VoiceError.MissingKey else VoiceError.InvalidKey))
                return
            }
            val request = Request.Builder()
                .url("${XaiConfig.REALTIME_ENDPOINT}?model=${XaiConfig.VOICE_MODEL}")
                .header("Authorization", "Bearer $key")
                .build()
            currentCoroutineContext().ensureActive()
            socket = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    onEvent(GrokEvent.Open)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val event = GrokRealtimeProtocol.decode(text) ?: return
                    if (event is GrokEvent.Updated) manualTurns = !event.serverVad
                    onEvent(event)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    onEvent(GrokEvent.Failure(VoiceError.Network))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val error = if (response == null) VoiceError.Network else {
                        val code = runCatching {
                            JSONObject(response.peekBody(8192).string()).optJSONObject("error")?.optString("code")
                        }.getOrNull()
                        VoiceError.from(code.orEmpty(), response.code)
                    }
                    onEvent(GrokEvent.Failure(error))
                }
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onEvent(GrokEvent.Failure(VoiceError.Network))
        }
    }

    override fun update(config: VoiceConfig) = socket?.send(GrokRealtimeProtocol.update(config)) == true

    override fun append(pcm: ByteArray): Boolean {
        val ws = socket ?: return false
        // Limit network backlog to about one second of mono PCM in base64.
        return ws.queueSize() < 65_536 && ws.send(GrokRealtimeProtocol.append(pcm))
    }

    override fun cancelResponse() = socket?.send(GrokRealtimeProtocol.CANCEL) == true

    /** Only for client-controlled sessions. Server VAD drives every in-app turn. */
    fun sendTextTurn(text: String): Boolean {
        if (!manualTurns) return false
        val ws = socket ?: return false
        val content = JSONObject().put("type", "input_text").put("text", text)
        val item = JSONObject().put("type", "message").put("role", "user").put("content", JSONArray().put(content))
        return ws.send(JSONObject().put("type", "conversation.item.create").put("item", item).toString()) &&
            ws.send("""{"type":"response.create","response":{"modalities":["text","audio"]}}""")
    }

    override fun close() {
        // A graceful close can drain queued audio after consent was revoked.
        socket?.cancel()
        socket = null
        manualTurns = false
    }

    private companion object {
        val defaultHttp by lazy { OkHttpClient() }
    }
}
