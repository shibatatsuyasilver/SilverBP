package com.silverbp.android.ui.training

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.ScheduleAction
import com.silverbp.android.training.TrainingAlternative
import com.silverbp.android.training.TrainingIntent
import com.silverbp.android.training.TrainingPreview
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WeeklyOverview
import com.silverbp.android.training.WeeklyPlan
import com.silverbp.android.training.WeeklyTrainingData
import com.silverbp.android.training.canSchedule
import com.silverbp.android.training.permittedBy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class Interpretation(
    val requested: RecognitionBackend,
    val verified: Boolean,
    val safetyOverride: TrainingSafety? = null,
)

internal data class WeeklyUiState(
    val overview: WeeklyOverview? = null,
    val saving: Boolean = false,
    val error: Boolean = false,
    val preview: TrainingPreview? = null,
    val noMatch: Boolean = false,
    val interpretation: Interpretation? = null,
) {
    val todayTasks get() = overview?.active?.takeIf { it.accepted }?.tasks.orEmpty().filter {
        it.effectiveDate == overview?.snapshot?.today?.toString()
    }

    val canGenerate get() = !saving && overview?.snapshot?.canSchedule == true

    fun canAccept(plan: WeeklyPlan): Boolean {
        if (!canGenerate || plan.accepted || plan.tasks.isEmpty()) return false
        if (overview == null || (plan != overview.draft && plan != overview.next)) return false
        if (plan.tasks.any { plan.needsReduction(overview.snapshot, it) }) return false
        return overview.snapshot.safety.canProgress ||
            (plan.tasks.none { it.statusRaw == "planned" && it.effectiveDate >= overview.snapshot.today.toString() &&
                !it.permittedBy(overview.snapshot.safety) } &&
                plan.cardio.kind != AdjustmentKind.PROGRESS && plan.strength.kind != AdjustmentKind.PROGRESS)
    }

    /** Presentation only. The start control re-reads the official task and goes through the live gate. */
    fun showStart(task: TrainingTaskDetailEntity): Boolean {
        val snapshot = overview?.snapshot ?: return false
        if (!canGenerate || task !in todayTasks || task.held) return false
        if (overview.active?.needsReduction(snapshot, task) == true) return false
        if (snapshot.profile.gentleMode && (task.targetRpeMax ?: 10) > 3) return false
        val cardio = task.trainingTypeRaw == "cardio"
        if (task.statusRaw != "planned" && !(cardio && task.statusRaw == "partial")) return false
        val kind = ActivityKind.entries.find { it.raw == task.activityKindRaw }
        if (cardio && kind?.isGpsTrackable != true) return false
        if (!cardio && task.trainingTypeRaw != "strength") return false
        return task.permittedBy(snapshot.safety) && snapshot.safety.canStart(kind)
    }
}

internal val TrainingTaskDetailEntity.held get() = safetyReasonRaw?.startsWith("hold:") == true

/** One state model for the Coach tab, schedule and review, scoped to each destination. */
class WeeklyTrainingViewModel(
    private val data: WeeklyTrainingData = ServiceLocator.weeklyTraining,
) : ViewModel() {
    private val mutableState = MutableStateFlow(WeeklyUiState())
    internal val state = mutableState.asStateFlow()
    private val mutex = Mutex()
    private var observer: Job? = null

    fun start() {
        stop()
        observer = viewModelScope.launch {
            try {
                data.changes().conflate().collect {
                    mutex.withLock {
                        val overview = data.load()
                        mutableState.update {
                            val stale = it.preview != null && it.overview != overview
                            it.copy(overview = overview, error = stale || (it.error && it.overview != null),
                                preview = it.preview.takeUnless { stale })
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = WeeklyUiState(error = true)
            }
        }
    }

    fun stop() { observer?.cancel() }

    fun generate(nextWeek: Boolean, preference: AdjustmentKind? = null) {
        if (state.value.canGenerate) write { data.generate(nextWeek, preference) }
    }

    fun accept(plan: WeeklyPlan) {
        if (state.value.canAccept(plan)) write { data.accept(plan.week.id) }
    }

    fun revise(taskId: String, action: ScheduleAction, preview: TrainingTaskDetailEntity) {
        if (state.value.overview?.alternatives?.get(taskId)?.get(action) == preview) {
            write { data.revise(taskId, action, preview) }
        }
    }

    internal fun preview(intent: TrainingIntent?, expected: WeeklyOverview, source: Interpretation? = null) {
        val before = state.value
        if (!before.canGenerate || before.preview != null || before.overview != expected ||
            !mutableState.compareAndSet(before, before.copy(saving = true, error = false, noMatch = false))
        ) return
        viewModelScope.launch {
            try {
                mutex.withLock {
                    val preview = if (intent == null || source?.safetyOverride != null) null else data.preview(intent, expected)
                    mutableState.update {
                        val stale = expected != it.overview
                        it.copy(saving = false, preview = preview.takeUnless { stale },
                            noMatch = preview == null && !stale, error = stale, interpretation = source)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.update { it.copy(saving = false, error = true) }
            }
        }
    }

    fun discardPreview() = mutableState.update { it.copy(preview = null, noMatch = false, interpretation = null) }

    fun applyPreview(preview: TrainingPreview) {
        if (state.value.canGenerate && state.value.preview === preview) write { data.applyPreview(preview) }
    }

    fun applyAlternative(alternative: TrainingAlternative, expected: WeeklyOverview) {
        if (state.value.canGenerate && state.value.overview == expected && alternative in expected.rankedAlternatives) {
            write { data.applyAlternative(alternative, expected) }
        }
    }

    fun respond(cardio: Boolean, accept: Boolean, expected: String) {
        val snapshot = state.value.overview?.snapshot ?: return
        val pending = if (cardio) snapshot.profile.pendingCardioLevel else snapshot.profile.pendingStrengthLevel
        if (pending == expected && snapshot.safety.canProgress && !snapshot.report.safetyHold) {
            write { data.respond(cardio, accept, expected) }
        }
    }

    private fun write(action: suspend () -> Boolean) {
        val before = state.value
        if (before.saving || !mutableState.compareAndSet(before, before.copy(saving = true, error = false))) return
        viewModelScope.launch {
            try {
                mutex.withLock {
                    val success = action()
                    mutableState.value = WeeklyUiState(data.load(), error = !success)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = WeeklyUiState(error = true)
            }
        }
    }
}
