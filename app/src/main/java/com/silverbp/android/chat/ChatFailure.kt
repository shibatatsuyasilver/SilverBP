package com.silverbp.android.chat

import com.silverbp.android.R
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.ImageProviderRequired
import com.silverbp.android.recognition.chat.ChatHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import java.io.IOException

/** Safe UI messages: exception messages can contain cloud response/health content. */
internal fun chatFailureMessage(error: Exception): Int = when (error) {
    is CancellationException -> throw error
    is GeminiPaidTierRequired -> R.string.gemini_paid_required
    is ImageProviderRequired -> R.string.photo_image_provider_required
    is ChatHttpException -> when (error.statusCode) {
        401, 403 -> R.string.capture_err_invalid_key
        429 -> R.string.chat_err_quota
        400, 404 -> R.string.chat_err_model
        else -> R.string.chat_err_retry
    }
    is IOException -> R.string.chat_err_network
    is SerializationException -> R.string.chat_err_parse
    else -> R.string.chat_err_retry
}

/** Optional local context/title data may fail, but coroutine cancellation is never optional. */
internal inline fun <T> chatOptional(block: () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
