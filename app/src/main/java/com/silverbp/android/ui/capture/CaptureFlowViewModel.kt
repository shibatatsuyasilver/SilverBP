package com.silverbp.android.ui.capture

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.capture.CaptureSessionHolder
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionStep
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.RecognizerFactory
import com.silverbp.android.recognition.recognitionReadinessFlow
import com.silverbp.android.ui.confirm.BpReadingDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeParseException

sealed class CapturePhase {
    data object Idle : CapturePhase()
    data object Capturing : CapturePhase()
    data object Recognizing : CapturePhase()
    data object SessionDraftReady : CapturePhase()
    data class Error(val message: String) : CapturePhase()
}

class CaptureFlowViewModel(
    private val context: Context = ServiceLocator.context,
) : ViewModel() {

    private val _phase = MutableStateFlow<CapturePhase>(CapturePhase.Idle)
    val phase: StateFlow<CapturePhase> = _phase.asStateFlow()

    /** Gate for the shutter / photo-pick: false when the Local backend has no model loaded. */
    val readiness = recognitionReadinessFlow(viewModelScope)
    internal val photoConsent = PhotoConsent<Bitmap>(ServiceLocator.userSettings.flow, includeBpPrompt = true)

    fun setCapturing() { _phase.value = CapturePhase.Capturing }

    // A camera/recognizer callback may finish on an activity that has rotated.
    // Only the current, resumed session destination may consume the handoff.
    fun sessionDraftReady() { _phase.value = CapturePhase.SessionDraftReady }

    fun consumeSessionDraft(): Boolean =
        _phase.compareAndSet(CapturePhase.SessionDraftReady, CapturePhase.Idle)

    /**
     * Process a captured image (camera output OR photo-picker selection).
     * On success: draft is placed in [CaptureSessionHolder] and [onSuccess] invoked.
     * On failure: phase is set to [CapturePhase.Error]; caller should
     * still allow user to switch to manual entry.
     */
    fun processCapturedImage(bitmap: Bitmap, sessionStep: BpSessionStep? = null, onSuccess: () -> Unit) {
        viewModelScope.launch {
            _phase.value = CapturePhase.Recognizing
            // Downsize once up front — error paths below stash the photo into
            // the draft too, and must not hold the full-resolution bitmap.
            val downsized = withContext(Dispatchers.Default) { downsample(bitmap, 1024) }
            fun stage(draft: BpReadingDraft) {
                CaptureSessionHolder.put(draft.forSession(sessionStep))
            }
            try {
                val recognizer = photoConsent.recognizer(downsized, RecognizerFactory::forSettings) {
                    it.isReady()
                } ?: run {
                    _phase.value = CapturePhase.Idle
                    return@launch
                }
                val draft = if (recognizer.isReady()) {
                    val r = recognizer.extract(downsized)
                    BpReadingDraft(
                        systolic = r.systolic ?: 0,
                        diastolic = r.diastolic ?: 0,
                        pulse = r.pulse,
                        timestamp = parseDeviceTimestamp(r.timestampOnDevice) ?: Instant.now(),
                        confidence = r.confidence ?: 0.8,
                        irregularHeartbeat = r.irregularHeartbeat ?: false,
                        photo = downsized,
                        source = Source.CameraGemma,
                    )
                } else {
                    // Local recognizer not ready —
                    // fall through to manual entry with the photo attached.
                    BpReadingDraft(
                        timestamp = Instant.now(),
                        photo = downsized,
                        source = Source.Manual,
                        confidence = 1.0,
                    )
                }
                stage(draft)
                _phase.value = CapturePhase.Idle
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _phase.value = CapturePhase.Error(context.photoError(e, R.string.photo_bp_failed))
                stage(BpReadingDraft(photo = downsized))
            }
        }
    }

    fun loadFromUri(uri: Uri, sessionStep: BpSessionStep? = null, onSuccess: () -> Unit) {
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                com.silverbp.android.recognition.decodeUriWithExif(context, uri)
            } ?: run {
                CaptureSessionHolder.clear()
                _phase.value = CapturePhase.Error(context.getString(R.string.capture_err_load_photo))
                return@launch
            }
            processCapturedImage(bmp, sessionStep, onSuccess)
        }
    }

    /** Parse the model's "YYYY-MM-DDTHH:mm" device stamp to an Instant (local zone); null on any failure. */
    private fun parseDeviceTimestamp(raw: String?): Instant? {
        val t = raw?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            java.time.LocalDateTime.parse(t)
                .atZone(java.time.ZoneId.systemDefault())
                .toInstant()
        }.recoverCatching {
            if (it is DateTimeParseException) null else throw it
        }.getOrNull()
    }

    private fun downsample(src: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(src.width, src.height)
        if (maxSide <= maxDim) return src
        val scale = maxDim.toFloat() / maxSide
        return Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
    }
}
