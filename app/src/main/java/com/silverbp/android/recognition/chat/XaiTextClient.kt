package com.silverbp.android.recognition.chat

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.NativeChatTurns
import com.silverbp.android.recognition.NativeCloudTransport
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.XaiConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient

/** A reviewed text turn is bound to the key version selected during review. */
internal class XaiTextClient(
    private val keyVersion: Long,
    client: OkHttpClient = NativeCloudTransport.defaultClient,
    private val readKey: suspend (Long) -> String = { ServiceLocator.userSettings.readXaiApiKey(it) },
) : ChatRecognizer {
    private val transport = NativeCloudTransport(RecognitionBackend.XAI, client)

    override fun isReady() = keyVersion > 0
    override fun supportsImages() = false

    override fun chat(messages: List<ChatMessage>): Flow<String> = flow {
        check(isReady()) { "xAI key not configured" }
        require(messages.none { it.imagePath != null }) { "xAI only accepts text" }
        val chat = NativeChatTurns(messages)
        // A deleted or replaced key yields an empty value and the transport rejects the request.
        emit(transport.complete(readKey(keyVersion), XaiConfig.TEXT_MODEL, chat.system, chat.turns))
    }.flowOn(Dispatchers.IO)
}
