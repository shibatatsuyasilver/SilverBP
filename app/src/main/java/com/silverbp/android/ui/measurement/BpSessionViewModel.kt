package com.silverbp.android.ui.measurement

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.Arm
import com.silverbp.android.core.MeasurementQuality
import com.silverbp.android.core.Member
import com.silverbp.android.core.Posture
import com.silverbp.android.core.measurement.BpMeasurementSession
import com.silverbp.android.core.measurement.BpSessionCalculator
import com.silverbp.android.core.measurement.BpSessionRepository
import com.silverbp.android.core.measurement.BpSessionStep
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.nav.Routes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

internal data class BpSessionSettings(
    val targetCount: Int = 2,
    val intervalSeconds: Int = MeasurementQuality.MIN_INTERVAL_SECONDS.toInt(),
    val arm: Arm = Arm.Left,
    val posture: Posture = Posture.Sitting,
    val beforeMedication: Boolean = true,
)

internal sealed interface BpSessionState {
    data object Loading : BpSessionState
    data object Error : BpSessionState
    data object Removed : BpSessionState
    data class MemberChanged(val original: Member?) : BpSessionState
    data class Setup(val member: Member, val settings: BpSessionSettings) : BpSessionState
    data class Crisis(val session: BpMeasurementSession) : BpSessionState
    data class Progress(
        val member: Member,
        val session: BpMeasurementSession,
        val remainingSeconds: Int,
    ) : BpSessionState
    data class Summary(val member: Member, val session: BpMeasurementSession) : BpSessionState
}

internal enum class FinishStatus { Idle, Saving, Failed }

@OptIn(ExperimentalCoroutinesApi::class)
internal class BpSessionViewModel(
    private val saved: SavedStateHandle,
    private val repository: BpSessionRepository,
    currentMember: Flow<String>,
    members: Flow<List<Member>>,
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {
    constructor(saved: SavedStateHandle) : this(
        saved,
        ServiceLocator.bpSessionRepository,
        ServiceLocator.currentMemberStore.flow,
        ServiceLocator.memberRepository.observeActive(),
    )

    private val memberId = requireNotNull(saved.get<String>(Routes.ARG_BP_SESSION_MEMBER))
    private val settings = MutableStateFlow(
        BpSessionSettings(
            targetCount = saved[COUNT] ?: 2,
            intervalSeconds = saved[INTERVAL] ?: MeasurementQuality.MIN_INTERVAL_SECONDS.toInt(),
            arm = saved.get<String>(ARM)?.let(Arm::valueOf) ?: Arm.Left,
            posture = saved.get<String>(POSTURE)?.let(Posture::valueOf) ?: Posture.Sitting,
            beforeMedication = saved[BEFORE] ?: true,
        ),
    )
    private val acknowledged = saved.getStateFlow(ACKNOWLEDGED, 0)
    private val finishStatus = MutableStateFlow(FinishStatus.Idle)
    val finish = finishStatus.asStateFlow()

    // Choose an open group once. Switching to the exact id keeps the summary visible
    // after the final save, when the open-session query no longer returns this group.
    private val session = flow {
        val id = saved.get<String>(SESSION) ?: repository.observeOpen(memberId).first()?.sessionId
            ?: UUID.randomUUID().toString()
        saved[SESSION] = id
        emitAll(repository.observe(memberId, id).onEach { if (it != null) saved[HAS_ROWS] = true })
    }

    val state = combine(currentMember, members, session, acknowledged, settings) { selected, active, group, ack, config ->
        val member = active.firstOrNull { it.id.toString() == memberId }
        when {
            selected != memberId || member == null -> flowOf(BpSessionState.MemberChanged(member))
            // Deleting the final row in the editor must not reuse the group's UUID.
            group == null && saved.get<Boolean>(HAS_ROWS) == true -> flowOf(BpSessionState.Removed)
            group == null -> flowOf(BpSessionState.Setup(member, config))
            group.latestIsCrisis && ack != group.lastSequence -> flowOf(BpSessionState.Crisis(group))
            group.isEnded -> flowOf(BpSessionState.Summary(member, group))
            else -> countdown(member, group)
        }
    }.flatMapLatest { it }
        .catch { emit(BpSessionState.Error) }
        // The screen subscribes only at RESUMED. Never replay stale seconds on return.
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), BpSessionState.Loading)

    private fun countdown(member: Member, group: BpMeasurementSession): Flow<BpSessionState> = flow {
        // The confirmation dialog owns crisis acknowledgement. On recovery we show
        // the same warning before starting a new interval from acknowledgement.
        val start = if (group.latestIsCrisis) {
            saved.get<Long>(ACK_TIME)?.let(Instant::ofEpochMilli) ?: group.latest.timestamp
        } else group.latest.timestamp
        while (true) {
            val remaining = BpSessionCalculator.remainingSeconds(start, group.intervalSeconds, now())
            emit(BpSessionState.Progress(member, group, remaining))
            if (remaining == 0) break
            delay(1_000)
        }
    }

    fun configure(config: BpSessionSettings) {
        if (state.value !is BpSessionState.Setup) return
        require(config.targetCount in 2..3 && config.intervalSeconds > 0)
        saveSettings(config)
    }

    private fun saveSettings(config: BpSessionSettings) {
        saved[COUNT] = config.targetCount
        saved[INTERVAL] = config.intervalSeconds
        saved[ARM] = config.arm.name
        saved[POSTURE] = config.posture.name
        saved[BEFORE] = config.beforeMedication
        settings.value = config
    }

    /** Stable even after a save invalidates the Room query beneath the confirmation screen. */
    val pendingStep: BpSessionStep?
        get() {
            val id = saved.get<String>(SESSION) ?: return null
            val sequence = saved.get<Int>(SEQUENCE) ?: return null
            val config = settings.value
            return BpSessionStep(id, memberId, sequence, config.targetCount, config.intervalSeconds,
                config.arm, config.posture, config.beforeMedication)
        }

    fun prepareReading(): Boolean {
        if (finishStatus.value == FinishStatus.Saving) return false
        when (val current = state.value) {
            is BpSessionState.Setup -> saved[SEQUENCE] = 1
            is BpSessionState.Progress -> {
                if (current.remainingSeconds != 0) return false
                val next = current.session.nextStep() ?: return false
                saveSettings(BpSessionSettings(next.targetCount, next.intervalSeconds, next.arm,
                    next.posture, next.beforeMedication))
                saved[SEQUENCE] = next.sequence
            }
            else -> return false
        }
        return true
    }

    /** Called on confirmation success (after its warning), or on recovery acknowledgement. */
    fun acknowledge(sequence: Int) {
        saved[ACK_TIME] = now().toEpochMilli()
        saved[ACKNOWLEDGED] = sequence
    }

    fun finishEarly() {
        val group = (state.value as? BpSessionState.Progress)?.session ?: return
        if (finishStatus.value == FinishStatus.Saving) return
        finishStatus.value = FinishStatus.Saving
        viewModelScope.launch {
            try {
                repository.finishEarly(memberId, group)
                finishStatus.value = FinishStatus.Idle
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                finishStatus.value = FinishStatus.Failed
            }
        }
    }

    private companion object {
        const val SESSION = "session"
        const val HAS_ROWS = "hasRows"
        const val SEQUENCE = "sequence"
        const val COUNT = "count"
        const val INTERVAL = "interval"
        const val ARM = "arm"
        const val POSTURE = "posture"
        const val BEFORE = "before"
        const val ACKNOWLEDGED = "acknowledged"
        const val ACK_TIME = "ackTime"
    }
}
