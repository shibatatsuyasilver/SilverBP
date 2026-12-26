package com.silverbp.android.ui.capture

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.capture.CaptureSessionHolder
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionStep
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.BpExtractionError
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

private const val TAG = "CaptureFlow"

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
            Log.i(TAG, "[Capture] recognition started")
            // Downsize once up front — error paths below stash the photo into
            // the draft too, and must not hold the full-resolution bitmap.
            val downsized = withContext(Dispatchers.Default) { downsample(bitmap, 1024) }
            fun stage(draft: BpReadingDraft) {
                CaptureSessionHolder.put(draft.forSession(sessionStep))
            }
            try {
                Log.i(TAG, "[Capture] display preparation completed")
                val recognizer = RecognizerFactory.current()
                Log.i(TAG, "[Capture] extraction starting")
                val draft = if (recognizer.isReady()) {
                    val r = recognizer.extract(downsized)
                    Log.i(TAG, "[Capture] extraction completed")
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
                    // Recognizer not ready (no local model loaded / no API key set) —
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
                Log.i(TAG, "[Capture] phase -> confirming")
                onSuccess()
            } catch (e: BpExtractionError.InvalidReading) {
                Log.i(TAG, "[Capture] invalidReading")
                _phase.value = CapturePhase.Error(context.getString(R.string.capture_err_invalid_reading))
                // still allow downstream manual entry with photo attached
                stage(BpReadingDraft(photo = downsized))
            } catch (e: BpExtractionError.LowConfidence) {
                Log.i(TAG, "[Capture] lowConfidence")
                _phase.value = CapturePhase.Error(context.getString(R.string.capture_err_low_confidence, (e.confidence * 100).toInt()))
                // still allow downstream manual entry with photo attached
                stage(BpReadingDraft(photo = downsized))
            } catch (e: BpExtractionError.NetworkError) {
                Log.w(TAG, "[Capture] network error")
                _phase.value = CapturePhase.Error(context.getString(R.string.capture_err_no_network))
                stage(BpReadingDraft(photo = downsized))
            } catch (e: BpExtractionError.ApiError) {
                Log.w(TAG, "[Capture] api error")
                val msg = when (e.code) {
                    429 -> context.getString(R.string.capture_err_quota)
                    401, 403 -> context.getString(R.string.capture_err_invalid_key)
                    else -> context.getString(R.string.capture_err_cloud_http, e.code)
                }
                _phase.value = CapturePhase.Error(msg)
                stage(BpReadingDraft(photo = downsized))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "[Capture] extract threw")
                _phase.value = CapturePhase.Error(context.getString(R.string.capture_err_generic, e.message ?: context.getString(R.string.err_unknown)))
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
