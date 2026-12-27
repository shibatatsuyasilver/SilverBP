package com.silverbp.android.ui.capture

import android.content.Context
import androidx.annotation.StringRes
import com.silverbp.android.R
import com.silverbp.android.recognition.BpExtractionError
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.recognition.ImageProviderRequired
import com.silverbp.android.recognition.RecognitionReadiness
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/**
 * Photos are explicit input, independent of Chat and Coach record permissions. Each
 * cloud request needs its own review. The pending photo and decision stay in memory
 * in the capture ViewModel and never enter saved state, backups or settings.
 */
internal class PhotoConsent<Image>(
    private val settings: Flow<UserSettings>,
    private val includeBpPrompt: Boolean = false,
) {
    class Review<Image>(
        val image: Image,
        val backend: RecognitionBackend,
        val customPrompt: String?,
    ) {
        private val decision = CompletableDeferred<Boolean>()
        fun decide(send: Boolean) { decision.complete(send) }
        suspend fun approved() = decision.await()
    }

    private val review = MutableStateFlow<Review<Image>?>(null)
    val pending = review.asStateFlow()

    /** Return only the recognizer created for the reviewed destination. Null means dismissed. */
    suspend fun <R> recognizer(
        image: Image,
        create: (UserSettings) -> R,
        ready: (R) -> Boolean,
    ): R? {
        val snapshot = settings.first()
        if (!snapshot.recognitionBackend.supportsImages) throw ImageProviderRequired()
        if (!GeminiUsagePolicy.allows(snapshot)) throw GeminiPaidTierRequired()
        val recognizer = create(snapshot)
        if (!snapshot.recognitionBackend.isCloud) return recognizer
        if (!ready(recognizer)) throw PhotoProviderUnavailable()

        val request = Review(
            image, snapshot.recognitionBackend,
            snapshot.systemPrompt.takeIf { includeBpPrompt && it.isNotBlank() },
        )
        // A second camera callback must never replace the photo being reviewed.
        if (!review.compareAndSet(null, request)) throw CancellationException()
        try {
            if (!request.approved()) return null
            val current = settings.first()
            if (snapshot.recognitionBackend == current.recognitionBackend && !GeminiUsagePolicy.allows(current)) {
                throw GeminiPaidTierRequired()
            }
            if (!snapshot.sameCloudProvider(current) ||
                (includeBpPrompt && current.systemPrompt != snapshot.systemPrompt)
            ) throw PhotoReviewExpired()
            return recognizer
        } finally {
            review.compareAndSet(request, null)
        }
    }
}

internal class PhotoProviderUnavailable : IllegalStateException()
internal class PhotoReviewExpired : IllegalStateException()

@get:StringRes
internal val RecognitionReadiness.photoRestriction: Int?
    get() = when {
        needsPaidConfirmation -> R.string.gemini_paid_required
        !backend.supportsImages -> R.string.photo_image_provider_required
        else -> null
    }

/** Never include exception messages or response bodies in user-visible errors. */
internal fun Context.photoError(error: Throwable, @StringRes fallback: Int): String = when (error) {
    is GeminiPaidTierRequired -> getString(R.string.gemini_paid_required)
    is ImageProviderRequired -> getString(R.string.photo_image_provider_required)
    is PhotoReviewExpired -> getString(R.string.photo_review_expired)
    is PhotoProviderUnavailable -> getString(R.string.photo_provider_unavailable)
    is BpExtractionError.NetworkError -> getString(R.string.capture_err_no_network)
    is BpExtractionError.ApiError -> when (error.code) {
        429 -> getString(R.string.capture_err_quota)
        401, 403 -> getString(R.string.capture_err_invalid_key)
        else -> getString(R.string.capture_err_cloud_http, error.code)
    }
    is BpExtractionError.InvalidReading -> getString(R.string.capture_err_invalid_reading)
    is BpExtractionError.LowConfidence ->
        getString(R.string.capture_err_low_confidence, (error.confidence * 100).toInt())
    else -> getString(fallback)
}
