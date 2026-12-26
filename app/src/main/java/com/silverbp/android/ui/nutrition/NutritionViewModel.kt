package com.silverbp.android.ui.nutrition

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.core.time.localDayFlow
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.nutrition.NutritionInputMethod
import com.silverbp.android.nutrition.NutritionRepository
import com.silverbp.android.nutrition.SodiumLevel
import com.silverbp.android.nutrition.SodiumSource
import com.silverbp.android.nutrition.currentMealType
import com.silverbp.android.recognition.ModelBootstrap
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.NotConfiguredNutritionRecognizer
import com.silverbp.android.recognition.NutritionRecognizerFactory
import com.silverbp.android.recognition.recognitionReadinessFlow
import com.silverbp.android.recognition.decodeUriWithExif
import com.silverbp.android.settings.UserSettingsRepository
import com.silverbp.android.ui.capture.PhotoConsent
import com.silverbp.android.ui.capture.photoError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** One day's summed sodium estimate, for the 7-day trend. */
data class DaySodium(val date: LocalDate, val sodiumMg: Double?)

data class NutritionUiState(
    val recent: List<FoodLog> = emptyList(),
    val today: List<FoodLog> = emptyList(),
    val todayCalories: Double? = null,
    val todaySodiumMg: Double? = null,
    val todaySodiumLow: Double? = null,
    val todaySodiumHigh: Double? = null,
    val todayProteinG: Double? = null,
    val todayCarbsG: Double? = null,
    val todayFatG: Double? = null,
    val sodiumTargetMg: Int = 2000,
    val last7DaysSodium: List<DaySodium> = emptyList(),
    val isLoading: Boolean = true,
)

/** Capture/analysis phase for the camera/gallery → confirm hand-off. */
sealed interface NutritionCapturePhase {
    data object Idle : NutritionCapturePhase
    data object Analyzing : NutritionCapturePhase
    data class Error(val message: String) : NutritionCapturePhase

    /**
     * The selected local backend cannot analyze food. Offer setup or manual entry.
     */
    data object NeedsModel : NutritionCapturePhase

    /**
     * The on-device model is downloaded but the engine is still loading into
     * memory (startup warm-up). Recognition must wait until it is fully loaded,
     * so the UI shows progress rather than silently logging the photo as manual.
     */
    data object ModelLoading : NutritionCapturePhase
}

class NutritionViewModel(
    private val repo: NutritionRepository = ServiceLocator.nutritionRepository,
    settings: UserSettingsRepository = ServiceLocator.userSettings,
    private val appContext: Context = ServiceLocator.context,
) : ViewModel() {

    val state: StateFlow<NutritionUiState> = combine(
        repo.observeAll(),
        settings.flow,
        localDayFlow(),
    ) { all, user, today ->
        nutritionSummary(all, user.dailySodiumTargetMg, today = today)
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(NutritionUiState(isLoading = false)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NutritionUiState())

    private val _capturePhase = MutableStateFlow<NutritionCapturePhase>(NutritionCapturePhase.Idle)
    val capturePhase: StateFlow<NutritionCapturePhase> = _capturePhase.asStateFlow()

    /**
     * Live recognition readiness, combining the chosen backend with the on-device
     * model phase. The screen observes this to gate the photo/gallery buttons and
     * show the download/loading banner for a not-yet-ready local model.
     */
    val readiness = recognitionReadinessFlow(viewModelScope)
    internal val photoConsent = PhotoConsent<Bitmap>(settings.flow)

    fun resetCapture() { _capturePhase.value = NutritionCapturePhase.Idle }

    /**
     * Download + preload the selected on-device model so food recognition can run.
     * Progress is reported via [ServiceLocator.modelLoadStatus]; the Nutrition
     * screen observes it. Wired to the "download model" action on [NutritionCapturePhase.NeedsModel].
     */
    fun downloadModel(allowMetered: Boolean = false) {
        viewModelScope.launch {
            val variant = ModelCatalog.byId(ServiceLocator.userSettings.flow.first().selectedModelId)
            ModelBootstrap.downloadAndPreload(appContext, variant, allowMetered = allowMetered)
        }
    }

    /** Analyse a camera preview bitmap, stage a draft, then [onReady] to navigate. */
    fun analyzeBitmap(bitmap: Bitmap, onReady: () -> Unit) {
        viewModelScope.launch {
            _capturePhase.value = NutritionCapturePhase.Analyzing
            var photoName: String? = null
            try {
                val recognizer = photoConsent.recognizer(bitmap, NutritionRecognizerFactory::forSettings) {
                    it.isReady()
                } ?: run {
                    resetCapture()
                    return@launch
                }
                photoName = withContext(Dispatchers.IO) { runCatching { writePhoto(bitmap) }.getOrNull() }
                if (recognizer.isReady()) {
                    val downsized = withContext(Dispatchers.Default) { downsample(bitmap, MAX_DIM) }
                    val extracted = recognizer.analyze(downsized)
                    NutritionDraftHolder.putMeal(
                        RecognizedMeal(
                            photoFilename = photoName,
                            items = extracted.items,
                            overallConfidence = extracted.confidence,
                            backendTag = recognizer.backendTag,
                        )
                    )
                    _capturePhase.value = NutritionCapturePhase.Idle
                    onReady()
                } else if (recognizer is NotConfiguredNutritionRecognizer) {
                    NutritionDraftHolder.put(manualDraft(photoName))
                    _capturePhase.value = NutritionCapturePhase.NeedsModel
                } else {
                    // Backend is configured but the on-device engine is still
                    // loading into memory (startup warm-up). Don't silently log
                    // the photo as manual — surface progress and let the user
                    // retry once the model is fully loaded.
                    NutritionDraftHolder.put(manualDraft(photoName))
                    _capturePhase.value = NutritionCapturePhase.ModelLoading
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                NutritionDraftHolder.put(manualDraft(photoName))
                _capturePhase.value = NutritionCapturePhase.Error(
                    appContext.photoError(e, R.string.nutrition_analyze_failed),
                )
            }
        }
    }

    /** Decode a gallery Uri then run [analyzeBitmap]. */
    fun analyzeUri(uri: Uri, onReady: () -> Unit) {
        viewModelScope.launch {
            _capturePhase.value = NutritionCapturePhase.Analyzing
            val bmp = withContext(Dispatchers.IO) { decodeUriWithExif(appContext, uri) }
            if (bmp == null) {
                _capturePhase.value = NutritionCapturePhase.Error(appContext.getString(R.string.capture_err_load_photo))
                return@launch
            }
            analyzeBitmap(bmp, onReady)
        }
    }

    /** Manual-entry draft (no photo, no analysis) for the "手動新增" entry point. */
    fun stageManual() { NutritionDraftHolder.put(manualDraft(null)) }

    private fun manualDraft(photoName: String?) = FoodLog(
        timestamp = Instant.now(),
        mealType = currentMealType(),
        inputMethod = if (photoName != null) NutritionInputMethod.Photo else NutritionInputMethod.Manual,
        photoFilename = photoName,
        sodiumLevel = SodiumLevel.Mid,
        sodiumSource = SodiumSource.Manual,
        analysisBackend = "manual",
        confidence = 1.0,
    )

    private fun writePhoto(bitmap: Bitmap): String {
        val dir = File(appContext.filesDir, "photos").apply { mkdirs() }
        val name = "${UUID.randomUUID()}.jpg"
        FileOutputStream(File(dir, name)).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return name
    }

    private fun downsample(src: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(src.width, src.height)
        if (maxSide <= maxDim) return src
        val scale = maxDim.toFloat() / maxSide
        return Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
    }

    private companion object {
        const val MAX_DIM = 1024
    }
}

/** Only a recorded zero contributes zero. No known amounts means no total. */
private inline fun List<FoodLog>.knownSum(amount: (FoodLog) -> Double?): Double? =
    mapNotNull(amount).reduceOrNull(Double::plus)

internal fun nutritionSummary(
    all: List<FoodLog>,
    sodiumTargetMg: Int,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
): NutritionUiState {
    val start = today.minusDays(6).atStartOfDay(zone).toInstant()
    val end = today.plusDays(1).atStartOfDay(zone).toInstant()
    val days = all.filter { it.timestamp >= start && it.timestamp < end }
        .groupBy { it.timestamp.atZone(zone).toLocalDate() }
    val meals = days[today].orEmpty()
    return NutritionUiState(
        recent = all,
        today = meals,
        todayCalories = meals.knownSum { it.calories },
        todaySodiumMg = meals.knownSum { it.sodiumMg },
        todaySodiumLow = meals.knownSum { it.sodiumMgLow },
        todaySodiumHigh = meals.knownSum { it.sodiumMgHigh },
        todayProteinG = meals.knownSum { it.proteinG },
        todayCarbsG = meals.knownSum { it.carbsG },
        todayFatG = meals.knownSum { it.fatG },
        sodiumTargetMg = sodiumTargetMg,
        last7DaysSodium = (6 downTo 0).map { offset ->
            val day = today.minusDays(offset.toLong())
            DaySodium(day, days[day].orEmpty().knownSum { it.sodiumMg })
        },
        isLoading = false,
    )
}
