package com.silverbp.android.ui.training

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.training.FeedbackSession
import com.silverbp.android.training.TrainingData
import com.silverbp.android.training.TrainingProfileResolver
import com.silverbp.android.training.TrainingSnapshot
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TrainingViewModel(
    private val data: TrainingData = ServiceLocator.trainingAnalytics,
    private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {
    internal var profileDraft by mutableStateOf<TrainingProfileEntity?>(null)
    internal var checkinDraft by mutableStateOf<TrainingCheckinEntity?>(null)
    internal var feedbackDraft by mutableStateOf<FeedbackSession?>(null)

    fun closeEditor() {
        profileDraft = null
        checkinDraft = null
        feedbackDraft = null
        _error.value = false
    }

    private val mutex = Mutex()
    private val _snapshot = MutableStateFlow<TrainingSnapshot?>(null)
    val snapshot = _snapshot.asStateFlow()
    private val _error = MutableStateFlow(false)
    val error = _error.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving = _saving.asStateFlow()
    private var observer: Job? = null

    /** Only observe while visible. A clock tick catches stale BP and a change of local date. */
    fun start() {
        observer?.cancel()
        observer = viewModelScope.launch {
            try {
                val tick = flow { while (true) { delay(60_000); emit(Unit) } }
                merge(data.changes(), tick).conflate().collect {
                    mutex.withLock {
                        val current = data.load()
                        if (_snapshot.value == null) _error.value = false
                        _snapshot.value = current
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _snapshot.value = null
                _error.value = true
            }
        }
    }

    fun stop() { observer?.cancel() }

    fun retry() {
        _error.value = false
        start()
    }

    fun saveProfile(answers: TrainingProfileEntity, done: () -> Unit) = write(done) {
        val current = checkNotNull(_snapshot.value).profile
        require(current.ownerId == answers.ownerId && answers.availableDaysMask in 1..127)
        val now = clock.millis()
        val changed = current.cardioLevel != answers.cardioLevel || current.strengthLevel != answers.strengthLevel
        data.saveProfile(answers.copy(
            assessmentVersion = 1,
            breakReportedAt = when {
                answers.breakDays == 0 -> null
                answers.breakDays != current.breakDays || current.assessmentVersion == 0 -> now
                else -> current.breakReportedAt
            },
            levelChangedAt = if (changed || current.assessmentVersion == 0) now else current.levelChangedAt,
            pendingCardioLevel = null, pendingStrengthLevel = null, updatedAt = now,
        ))
    }

    fun respond(cardio: Boolean, accept: Boolean) {
        val shown = _snapshot.value?.profile ?: return
        write({}) {
            // Re-read eligibility: the banner may predate a new BP measurement or a deleted workout.
            val current = data.load()
            val pending = if (cardio) current.profile.pendingCardioLevel else current.profile.pendingStrengthLevel
            val expected = if (cardio) shown.pendingCardioLevel else shown.pendingStrengthLevel
            if (pending != null && expected == pending && current.safety.canProgress && !current.report.safetyHold) {
                data.saveProfile(TrainingProfileResolver.respond(current.profile, cardio, accept, clock.millis()))
            }
        }
    }

    fun checkin(value: TrainingCheckinEntity, done: () -> Unit) = write(done) { data.saveCheckin(value) }

    fun feedback(value: TrainingFeedbackEntity, delete: Boolean, done: () -> Unit) = write(done) {
        if (delete) data.deleteFeedback(value.sessionType, value.sessionId) else data.saveFeedback(value)
    }

    private fun write(done: () -> Unit, block: suspend () -> Unit) {
        if (!_saving.compareAndSet(false, true)) return
        _error.value = false
        viewModelScope.launch {
            try {
                mutex.withLock {
                    block()
                    _snapshot.value = data.load()
                }
                done()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _error.value = true
            } finally {
                _saving.value = false
            }
        }
    }
}

/** Preselect an initial level from experience, without undoing an existing manual choice. */
internal fun TrainingProfileEntity.answerExperience(cardio: Boolean, months: Int): TrainingProfileEntity {
    val initial = TrainingProfileResolver.initialLevel(months, recentDaysPerWeek).raw
    return if (cardio) copy(
        cardioExperienceMonths = months,
        cardioSelfLevel = initial,
        cardioLevel = if (assessmentVersion == 0) cardioOverrideLevel ?: initial else cardioLevel,
    ) else copy(
        strengthExperienceMonths = months,
        strengthSelfLevel = initial,
        strengthLevel = if (assessmentVersion == 0) strengthOverrideLevel ?: initial else strengthLevel,
    )
}
