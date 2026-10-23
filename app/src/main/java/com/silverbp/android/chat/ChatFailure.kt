package com.silverbp.android.chat

import com.silverbp.android.R
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import java.io.IOException

/** Safe UI messages: exception messages can contain cloud response/health content. */
internal fun chatFailureMessage(error: Exception): Int = when (error) {
    is CancellationException -> throw error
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
