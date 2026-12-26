package com.silverbp.android.ui.confirm

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.capture.CaptureSessionHolder
import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.PartOfDay
import com.silverbp.android.core.Member
import com.silverbp.android.core.MeasurementQuality
import com.silverbp.android.core.Posture
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionStep
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID

private const val TAG = "ConfirmReading"

class ConfirmReadingViewModel(
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val repo: BpRepository = ServiceLocator.bpRepository
    private val context: Context = ServiceLocator.context
    private val members: MemberRepository = ServiceLocator.memberRepository
    private val currentMember: CurrentMemberStore = ServiceLocator.currentMemberStore
    val selectedMemberId = currentMember.flow

    private val _draft = MutableStateFlow(BpReadingDraft())
    val draft: StateFlow<BpReadingDraft> = _draft.asStateFlow()

    /**
     * Active members for the in-screen attribution row. The row is shown only
     * when there is more than one — single-member installs never see it.
     */
    val activeMembers: StateFlow<List<Member>> = members.observeActive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    /** Non-null when the last save failed; cleared on retry. */
    private val _saveError = MutableStateFlow<String?>(null)
    val saveError: StateFlow<String?> = _saveError.asStateFlow()

    /**
     * Set after saving a crisis-range reading so the screen shows a one-shot,
     * non-diagnostic acknowledgement before returning.
     */
    val crisisWarning: StateFlow<Boolean> = savedState.getStateFlow(KEY_CRISIS, false)

    // A rotation can replace the NavController while the Room write or mirror is
    // in flight. The current confirmation screen handles this return when resumed.
    private val _sessionSaved = MutableStateFlow(false)
    val sessionSaved = _sessionSaved.asStateFlow()

    private val _qualityWarning = MutableStateFlow<MeasurementQuality.Comparison?>(null)
    val qualityWarning: StateFlow<MeasurementQuality.Comparison?> = _qualityWarning.asStateFlow()

    private var editingId: UUID? = null
    private var sessionStep: BpSessionStep? = null
    private var workout = false
    val savedWorkoutReadingId: String? get() = savedState[KEY_WORKOUT_READING]
    private var committed = crisisWarning.value

    /** Guards [initWith] so activity recreation doesn't wipe the surviving draft. */
    private var initialized = false

    /** True when this screen is editing an existing reading (vs. confirming a new one). */
    val isEditing: Boolean get() = editingId != null

    /**
     * Initialise from a navigation argument:
     *  - "new"   → blank manual draft
     *  - "draft" → consume current capture-session draft (with photo + AI confidence)
     *  - <uuid>  → load existing reading for edit
     *
     * Idempotent: re-invocations (e.g. LaunchedEffect re-running after rotation)
     * are no-ops so the surviving ViewModel draft is not overwritten.
     */
    fun initWith(
        arg: String?,
        backfill: MeasurementBackfill? = null,
        sessionStep: BpSessionStep? = null,
        workout: Boolean = false,
    ) {
        if (initialized) return
        initialized = true
        this.sessionStep = sessionStep
        this.workout = workout

        // M5: restore a process-death-surviving draft if one was mirrored.
        editingId = savedState.get<String>(KEY_EDITING_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (savedState.contains(KEY_SYS)) {
            val restored = restoreFromHandle()
            if (isEditing || restored.matches(sessionStep)) {
                _draft.value = restored
                if (workout && savedWorkoutReadingId != null) {
                    committed = true
                    if (!crisisWarning.value) _sessionSaved.value = true
                }
                if (sessionStep != null && !committed) recoverSave(sessionStep)
                return
            }
        }

        if (workout) {
            // Preserve the measurement time on imported photos. Using the time
            // this screen opened could turn an earlier reading into a post BP.
            val captured = if (arg == "draft") CaptureSessionHolder.take() else null
            viewModelScope.launch {
                val owner = members.ownerId()
                setDraft(captured.forWorkout(owner))
            }
            return
        }

        if (sessionStep != null) {
            val captured = if (arg == "draft") CaptureSessionHolder.take() else null
            setDraft(captured?.takeIf { it.matches(sessionStep) } ?: BpReadingDraft().forSession(sessionStep))
            return
        }

        viewModelScope.launch {
            when {
                arg == null || arg == "new" -> {
                    setDraft(
                        BpReadingDraft(
                            timestamp = backfill?.timestamp() ?: Instant.now(),
                            memberId = backfill?.memberId ?: currentMember.current(),
                        ),
                    )
                    editingId = null
                    savedState.remove<String>(KEY_EDITING_ID)
                }
                arg == "draft" -> {
                    val selectedMemberId = currentMember.current()
                    val taken = CaptureSessionHolder.take()?.takeIf { it.matches(null) }
                    setDraft(
                        (taken ?: BpReadingDraft(timestamp = Instant.now()))
                            .let { if (it.memberId.isBlank()) it.copy(memberId = selectedMemberId) else it },
                    )
                    editingId = null
                    savedState.remove<String>(KEY_EDITING_ID)
                }
                else -> {
                    val id = runCatching { UUID.fromString(arg) }.getOrNull()
                    if (id != null) {
                        repo.findById(id)?.let {
                            setDraft(BpReadingDraft.fromReading(it))
                            editingId = it.id
                            savedState[KEY_EDITING_ID] = it.id.toString()
                        }
                    }
                }
            }
        }
    }

    fun update(transform: (BpReadingDraft) -> BpReadingDraft) {
        if (committed || _saving.value) return
        val current = _draft.value
        val updated = transform(current)
        if ((workout || current.measurementSessionId != null) && current.memberId != updated.memberId) return
        _qualityWarning.value = null
        setDraft(updated)
    }

    fun clearCrisisWarning() { savedState[KEY_CRISIS] = false }
    fun clearQualityWarning() { _qualityWarning.value = null }

    /** Re-measuring starts a new measurement time while retaining the chosen member and conditions. */
    fun remeasure() {
        _qualityWarning.value = null
        setDraft(_draft.value.copy(systolic = 0, diastolic = 0, pulse = null, timestamp = Instant.now(),
            photo = null, photoFilename = null, irregularHeartbeat = false, source = Source.Manual, confidence = 1.0))
    }

    /** Single sink for draft mutations that also mirrors to the handle (M5). */
    private fun setDraft(d: BpReadingDraft) {
        _draft.value = d
        mirrorToHandle(d)
    }

    // The process may have stopped between the Room commit and the navigation
    // callback (e.g. during Health Connect mirroring). Reuse the persisted step.
    private fun recoverSave(step: BpSessionStep) {
        _saving.value = true
        viewModelScope.launch {
            try {
                val reading = repo.observeSession(step.memberId, step.sessionId).first()
                    .firstOrNull { it.measurementSequence == step.sequence } ?: return@launch
                setDraft(BpReadingDraft.fromReading(reading))
                afterCommit(reading)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _saveError.value = context.getString(R.string.bp_session_confirm_restore_failed)
            } finally {
                _saving.value = false
            }
        }
    }

    private fun afterCommit(reading: BpReading, onDone: () -> Unit = {}) {
        committed = true
        if (workout) savedState[KEY_WORKOUT_READING] = reading.id.toString()
        if (MeasurementQuality.isCrisis(reading.systolic, reading.diastolic)) {
            savedState[KEY_CRISIS] = true
        } else if (sessionStep != null || workout) {
            _sessionSaved.value = true
        } else {
            onDone()
        }
    }

    fun save(onDone: () -> Unit, acceptQuality: Boolean = false) {
        if (committed || _saving.value || !_draft.value.isValid) return
        _saving.value = true
        _saveError.value = null
        _qualityWarning.value = null
        viewModelScope.launch {
            val current = _draft.value
            try {
                val step = sessionStep
                if ((workout && current.memberId != members.ownerId()) ||
                    (step != null && (!current.matches(step) || currentMember.current() != step.memberId))
                ) {
                    _saveError.value = context.getString(R.string.bp_session_confirm_member_changed)
                    return@launch
                }
                // Compare before writing photos/records. Existing records are never blocked on edit.
                // Crisis acknowledgement takes precedence over this routine consistency hint.
                if (!isEditing && !acceptQuality && !MeasurementQuality.isCrisis(current.systolic, current.diastolic)) {
                    val memberId = current.memberId.ifBlank { members.ownerId() }
                    val recent = repo.observeRange(
                        memberId,
                        current.timestamp.minusSeconds(MeasurementQuality.WINDOW_MINUTES * 60),
                        current.timestamp,
                    ).first()
                    val comparison = MeasurementQuality.reminder(current.toReading(null).copy(memberId = memberId), recent, isEditing, acceptQuality)
                    if (comparison != null) {
                        _qualityWarning.value = comparison
                        return@launch
                    }
                }
                val photoFilename = current.photo?.let { writePhotoToDisk(it) } ?: current.photoFilename
                val updated = current.toReading(photoFilename)
                val reading = editingId?.let { id ->
                    val original = checkNotNull(repo.findById(id))
                    updated.copy(id = id, createdAt = original.createdAt, medicationId = original.medicationId)
                } ?: updated
                if (workout) repo.upsertForOwner(reading) else repo.upsert(reading)
                afterCommit(reading, onDone)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "[Confirm] save failed")
                // 保留草稿並顯示錯誤,讓使用者可以重試
                _saveError.value = context.getString(R.string.confirm_save_failed, e.message ?: context.getString(R.string.err_unknown))
            } finally {
                _saving.value = false
            }
        }
    }

    /** Delete the reading being edited (no-op for a new/unsaved draft). */
    fun delete(onDone: () -> Unit) {
        val id = editingId ?: return onDone()
        viewModelScope.launch {
            runCatching { repo.delete(id) }
                .onFailure { Log.e(TAG, "[Confirm] delete failed") }
            onDone()
        }
    }

    private suspend fun writePhotoToDisk(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "photos").apply { mkdirs() }
        val name = "${UUID.randomUUID()}.jpg"
        FileOutputStream(File(dir, name)).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        name
    }

    // ---- SavedStateHandle mirror (M5) ----
    // The transient photo Bitmap can't survive process death; only the on-disk
    // photo *filename* is mirrored (a fresh camera draft loses just its preview).

    private fun mirrorToHandle(d: BpReadingDraft) {
        savedState[KEY_SYS] = d.systolic
        savedState[KEY_DIA] = d.diastolic
        savedState[KEY_PULSE] = d.pulse ?: -1
        savedState[KEY_TIMESTAMP] = d.timestamp.toEpochMilli()
        savedState[KEY_ARM] = d.arm.name
        savedState[KEY_POSTURE] = d.posture.name
        savedState[KEY_PART] = d.partOfDay.name
        savedState[KEY_BEFORE_MED] = d.beforeMedication
        savedState[KEY_IRREGULAR] = d.irregularHeartbeat
        savedState[KEY_CONFIDENCE] = d.confidence
        savedState[KEY_NOTE] = d.note
        savedState[KEY_PHOTO] = d.photoFilename
        savedState[KEY_SOURCE] = d.source.name
        savedState[KEY_MEMBER_ID] = d.memberId
        savedState[KEY_SESSION_ID] = d.measurementSessionId
        savedState[KEY_SEQUENCE] = d.measurementSequence
        savedState[KEY_TARGET] = d.sessionTargetCount
        savedState[KEY_INTERVAL] = d.sessionIntervalSeconds
        savedState[KEY_ENDED] = d.sessionEndedAt?.toEpochMilli()
    }

    private fun restoreFromHandle(): BpReadingDraft = BpReadingDraft(
        systolic = savedState.get<Int>(KEY_SYS) ?: 0,
        diastolic = savedState.get<Int>(KEY_DIA) ?: 0,
        pulse = (savedState.get<Int>(KEY_PULSE) ?: -1).takeIf { it >= 0 },
        timestamp = Instant.ofEpochMilli(savedState.get<Long>(KEY_TIMESTAMP) ?: System.currentTimeMillis()),
        arm = runCatching { Arm.valueOf(savedState.get<String>(KEY_ARM) ?: "") }.getOrDefault(Arm.Left),
        posture = runCatching { Posture.valueOf(savedState.get<String>(KEY_POSTURE) ?: "") }.getOrDefault(Posture.Sitting),
        partOfDay = runCatching { PartOfDay.valueOf(savedState.get<String>(KEY_PART) ?: "") }.getOrDefault(PartOfDay.Morning),
        beforeMedication = savedState.get<Boolean>(KEY_BEFORE_MED) ?: true,
        irregularHeartbeat = savedState.get<Boolean>(KEY_IRREGULAR) ?: false,
        confidence = savedState.get<Double>(KEY_CONFIDENCE) ?: 1.0,
        note = savedState.get<String>(KEY_NOTE) ?: "",
        photoFilename = savedState.get<String>(KEY_PHOTO),
        source = runCatching { Source.valueOf(savedState.get<String>(KEY_SOURCE) ?: "") }.getOrDefault(Source.Manual),
        memberId = savedState.get<String>(KEY_MEMBER_ID) ?: "",
        measurementSessionId = savedState.get<String>(KEY_SESSION_ID),
        measurementSequence = savedState.get<Int>(KEY_SEQUENCE),
        sessionTargetCount = savedState.get<Int>(KEY_TARGET),
        sessionIntervalSeconds = savedState.get<Int>(KEY_INTERVAL),
        sessionEndedAt = savedState.get<Long>(KEY_ENDED)?.let(Instant::ofEpochMilli),
    )

    private companion object {
        const val KEY_WORKOUT_READING = "bp_workout_reading"
        const val KEY_SYS = "bp_sys"
        const val KEY_DIA = "bp_dia"
        const val KEY_PULSE = "bp_pulse"
        const val KEY_TIMESTAMP = "bp_timestamp"
        const val KEY_ARM = "bp_arm"
        const val KEY_POSTURE = "bp_posture"
        const val KEY_PART = "bp_part"
        const val KEY_BEFORE_MED = "bp_before_med"
        const val KEY_IRREGULAR = "bp_irregular"
        const val KEY_CONFIDENCE = "bp_confidence"
        const val KEY_NOTE = "bp_note"
        const val KEY_PHOTO = "bp_photo"
        const val KEY_SOURCE = "bp_source"
        const val KEY_MEMBER_ID = "bp_member_id"
        const val KEY_EDITING_ID = "bp_editing_id"
        const val KEY_SESSION_ID = "bp_session_id"
        const val KEY_SEQUENCE = "bp_session_sequence"
        const val KEY_TARGET = "bp_session_target"
        const val KEY_INTERVAL = "bp_session_interval"
        const val KEY_ENDED = "bp_session_ended"
        const val KEY_CRISIS = "bp_crisis_pending"
    }
}
