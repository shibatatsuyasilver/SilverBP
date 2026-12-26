package com.silverbp.android.ui.exercise

import com.silverbp.android.analytics.WorkoutBpComparison
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.analytics.WorkoutBpValue
import com.silverbp.android.coach.BpWorkoutAssociationRepository
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.di.ServiceLocator
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update

/** Build the index from the owner's full groups, including members outside a filter or pairing window. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun <T> observeWorkoutBpData(
    bp: BpRepository,
    associations: BpWorkoutAssociationRepository,
    transform: (WorkoutBpComparisonEngine, List<BpReading>) -> T,
): Flow<T> = bp.observeOwnerId().flatMapLatest { owner ->
    combine(bp.observeAll(owner), associations.observeForExistingWorkouts()) { readings, links ->
        transform(WorkoutBpComparisonEngine(owner, readings, links), readings)
    }
}.flowOn(Dispatchers.Default)

internal fun observeWorkoutBpEngine(
    bp: BpRepository = ServiceLocator.bpRepository,
    associations: BpWorkoutAssociationRepository = ServiceLocator.bpWorkoutAssociationRepository,
): Flow<WorkoutBpComparisonEngine> = observeWorkoutBpData(bp, associations) { engine, _ -> engine }

internal const val PRE = "pre"
internal const val POST = "post"

/** A null id after an explicit unlink must stay unpaired on the next Room emission and on Save. */
internal data class WorkoutBpSelection(
    val preId: String? = null,
    val postId: String? = null,
    val suggestPre: Boolean = preId == null,
    val suggestPost: Boolean = postId == null,
) {
    fun select(role: String, id: String?) = when (role) {
        PRE -> copy(preId = id, suggestPre = false)
        POST -> copy(postId = id, suggestPost = false)
        else -> error("Unknown association role")
    }
}

internal data class WorkoutBpPairingState(
    val comparison: WorkoutBpComparison,
    val preCandidates: List<WorkoutBpValue>,
    val postCandidates: List<WorkoutBpValue>,
    val invalidPre: Boolean,
    val invalidPost: Boolean,
) {
    companion object {
        /** No selection means a saved workout. Suggestions are only made for unsaved drafts. */
        fun build(
            engine: WorkoutBpComparisonEngine,
            workout: WorkoutBpSession,
            selection: WorkoutBpSelection? = null,
            now: Instant = Instant.now(),
        ): WorkoutBpPairingState {
            fun candidates(role: String, opposite: String?) =
                engine.candidates(workout, role, opposite).filter { it.lastTimestamp <= now }

            val comparison = if (selection == null) {
                engine.compare(workout)
            } else {
                // Revalidate explicit selections independently. A stale gate reading
                // must not suppress an otherwise eligible post-workout suggestion.
                val chosen = engine.resolve(workout, selection.preId, selection.postId)
                val pre = if (selection.suggestPre) {
                    candidates(PRE, chosen.post?.bpReadingId).firstOrNull()
                } else chosen.pre?.takeIf { it.lastTimestamp <= now }
                val post = if (selection.suggestPost) {
                    candidates(POST, pre?.bpReadingId).firstOrNull()
                } else chosen.post?.takeIf { it.lastTimestamp <= now }
                WorkoutBpComparison(workout, pre, post)
            }
            val hasPre = if (selection == null) engine.hasAssociation(workout, PRE) else selection.preId != null
            val hasPost = if (selection == null) engine.hasAssociation(workout, POST) else selection.postId != null
            return WorkoutBpPairingState(
                comparison = comparison,
                preCandidates = candidates(PRE, comparison.post?.bpReadingId),
                postCandidates = candidates(POST, comparison.pre?.bpReadingId),
                invalidPre = hasPre && comparison.pre == null,
                invalidPost = hasPost && comparison.post == null,
            )
        }
    }
}

/** Both summary ViewModels stage edits locally. Discard never writes a link for an unsaved workout. */
internal class WorkoutBpDraft(
    private val workout: WorkoutBpSession,
    preId: String?,
    engines: Flow<WorkoutBpComparisonEngine>,
) {
    private val selection = MutableStateFlow(WorkoutBpSelection(preId))
    val state = combine(engines, selection) { engine, selected ->
        WorkoutBpPairingState.build(engine, workout, selected)
    }.flowOn(Dispatchers.Default)

    fun select(role: String, id: String?) = selection.update { it.select(role, id) }

    var pairingSkipped = false
        private set

    /** The workout is already saved. Report stale choices or a failed link so it can be corrected in history. */
    suspend fun persist(repo: BpWorkoutAssociationRepository) {
        pairingSkipped = try {
            val current = state.first()
            val pre = current.comparison.pre?.let {
                repo.setAssociation(it.bpReadingId, workout.id, workout.sessionType, PRE)
            }
            val post = current.comparison.post?.let {
                repo.setAssociation(it.bpReadingId, workout.id, workout.sessionType, POST)
            }
            current.invalidPre || current.invalidPost || pre == false || post == false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
    }
}
