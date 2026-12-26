package com.silverbp.android.ui.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.analytics.CoverageSummary
import com.silverbp.android.analytics.MeasurementCoverageEngine
import com.silverbp.android.analytics.MeasurementCoverageRepository
import com.silverbp.android.analytics.MeasurementCoverageRule
import com.silverbp.android.analytics.MeasurementReadings
import com.silverbp.android.coach.CoachRepository
import com.silverbp.android.coach.DayOfWeekMask
import com.silverbp.android.coach.MedicationActionReceiver
import com.silverbp.android.coach.MedicationRepository
import com.silverbp.android.coach.legacyDoseForSlot
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.WeightGuideline
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.resolveRevision
import com.silverbp.android.core.measurement.BpSessionRepository
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.core.time.calendarTicks
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.ModelLoadStatus
import com.silverbp.android.settings.UserSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Today's combined daily record (owner decision §1/§2): the unified card shows
 * the selected member's **readings taken today** for both blood pressure and
 * blood glucose, on equal footing. This replaced the old "latest-ever" hero +
 * separate glucose card — hence [todayBp]/[todayGlucose] are today-scoped lists
 * (system-tz calendar day), not the single most-recent reading.
 *
 * Both lists arrive in timestamp-ASC order (the DAO's `observeRange` ordering),
 * so the UI takes [List.lastOrNull] for "the latest reading today" and uses the
 * list size for the "N readings today" affordance.
 */
data class TodayUiState(
    val memberId: String = "",
    val week: Map<ReadingType, CoverageSummary> = emptyMap(),
    /** The selected member's BP readings taken today, timestamp-ASC. */
    val todayBp: List<BpReading> = emptyList(),
    /** The selected member's glucose readings taken today, timestamp-ASC. */
    val todayGlucose: List<GlucoseReading> = emptyList(),
    /**
     * The selected member's doses scheduled for today (one row per
     * medication × schedule firing planned for today's day-of-week), sorted by
     * time then name, each carrying its taken/not-taken state. Empty when the
     * member has no medications, or has medications but none scheduled today —
     * use [hasMedications] to tell those two cases apart in the Today card.
     */
    val todayMeds: List<TodayMedDose> = emptyList(),
    /**
     * Whether the selected member has any saved medication at all. Drives the
     * Today medication card's empty state: false → first-run "add medication"
     * CTA; true with an empty [todayMeds] → a compact "nothing due today" card.
     */
    val hasMedications: Boolean = false,
    /**
     * The selected member's latest weight reading **for today** (today-scoped like
     * [todayBp]/[todayGlucose] — the home card shows only today's data; older
     * weigh-ins live in 數據 → 紀錄). null = no weigh-in today (→ empty card).
     */
    val latestWeight: WeightReading? = null,
    /**
     * Today's selected-member weight readings count (today-scoped). >1 drives the
     * "今天 N 筆" history affordance, mirroring the glucose card.
     */
    val weightCount: Int = 0,
    /**
     * BMI for [latestWeight] using the selected member's profile height, or null
     * when there's no weight reading or the member's heightCm is missing/invalid.
     * Computed here (not in the screen) so the card can render the 過輕/正常/過重/
     * 肥胖 band without re-reading the member row. See [WeightGuideline].
     */
    val weightBmi: Double? = null,
    /** Local calendar date the card is scoped to (drives the "今天 M/D (週X)" title). */
    val today: LocalDate = LocalDate.now(),
    val modelPhase: ModelLoadPhase = ModelLoadPhase.Idle,
    /** Selected member's guideline — classifies the BP section's colour/label. */
    val guideline: HypertensionGuideline = HypertensionGuideline.Taiwan2022,
    /** User's preferred glucose display unit (mg/dL default). */
    val glucoseUnit: GlucoseUnit = GlucoseUnit.Mgdl,
    /** How to address the user in the greeting (UserSettings.userNickname); blank = no name. */
    val userName: String = "",
    val isLoading: Boolean = true,
    val error: Boolean = false,
)

/**
 * One scheduled dose for today's medication card: a flattened
 * (medication × schedule × day) row carrying everything the card needs to draw
 * the row and toggle its taken state. Preserve imported IDs. New rows use
 * [MedicationActionReceiver.doseId] so every entry point writes the same row.
 */
data class TodayMedDose(
    val id: String,
    val dayStart: Long,
    val medicationId: String,
    val scheduleId: String,
    val hour: Int,
    val minute: Int,
    val name: String,
    val dose: String,
    /** [MedicationKind] string discriminator ("medication" / "supplement"). */
    val kind: String,
    val taken: Boolean,
    val revisionId: String? = null,
    val doseLabelRes: Int? = null,
) {
    fun toLog(taken: Boolean, nowMs: Long) = MedicationDoseEntity(
        id = id, dayStart = dayStart, medicationId = medicationId,
        scheduledHour = hour, scheduledMinute = minute, scheduleId = scheduleId,
        taken = taken, updatedAt = nowMs, revisionId = revisionId,
    )
}

/**
 * Flatten the member's medications + schedules + recorded doses into the list of
 * doses planned for [date] (today's day-of-week), each tagged with its taken
 * state. Only enabled schedules whose day-of-week mask includes [date] qualify;
 * the result is sorted by time then medication name. Pure — unit-tested in
 * `TodayMedicationsTest`. [dayStartMs] is the system-tz start-of-day epoch ms,
 * the key recorded doses are stored under.
 */
internal fun deriveTodayDoses(
    meds: List<MedicationEntity>,
    schedules: List<MedicationScheduleEntity>,
    doses: List<MedicationDoseEntity>,
    date: LocalDate,
    dayStartMs: Long,
    revisions: List<MedicationRevisionEntity> = emptyList(),
): List<TodayMedDose> {
    val snapshots = revisions.associateBy { it.id }
    val medsById = meds.filter { it.discontinuedAt == null && it.pausedAt == null }.associateBy { it.id }
    val today = doses.filter { it.dayStart == dayStartMs }
    val logsById = today.associateBy { it.id }
    val logsBySlot = today.associateBy { it.medicationId to it.scheduleId }
    return schedules.asSequence()
        .filter { it.enabled && it.endedAt == null }
        .filter { DayOfWeekMask.contains(it.daysOfWeekMask, date.dayOfWeek) }
        .mapNotNull { sched ->
            val med = medsById[sched.medicationId] ?: return@mapNotNull null
            val doseId = MedicationActionReceiver.doseId(dayStartMs, sched.id)
            val log = logsById[doseId]?.takeIf { it.medicationId == med.id }
                ?: logsBySlot[med.id to sched.id]
                ?: legacyDoseForSlot(sched, schedules, today, date)
            val snapshot = log?.resolveRevision(snapshots)
            val legacy = log != null && snapshot == null
            TodayMedDose(
                id = log?.id ?: doseId,
                dayStart = dayStartMs,
                medicationId = med.id,
                scheduleId = sched.id,
                hour = log?.scheduledHour ?: sched.hour,
                minute = log?.scheduledMinute ?: sched.minute,
                name = snapshot?.name ?: med.name,
                dose = if (log == null) med.dose else snapshot?.dose.orEmpty(),
                kind = snapshot?.kind ?: med.kind,
                taken = log?.taken ?: false,
                revisionId = med.currentRevisionId,
                doseLabelRes = if (legacy) R.string.medication_legacy_dose else null,
            )
        }
        .sortedWith(compareBy({ it.hour }, { it.minute }, { it.name }))
        .toList()
}

internal data class TodayMeasurements(
    val today: MeasurementReadings,
    val week: Map<ReadingType, CoverageSummary>,
)

/** One range subscription per type supplies both the daily cards and Monday-to-today progress. */
internal data class TodayWindow(val memberId: String, val date: LocalDate, val zone: ZoneId) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
    private val week = HealthDateRange.weekToDate(date)

    fun measurements(repository: MeasurementCoverageRepository, clocks: Flow<Clock>): Flow<TodayMeasurements> =
        combine(
            repository.observe(memberId, week, zone),
            clocks.filter { it.zone == zone && LocalDate.now(it) == date },
        ) { readings, clock ->
            // Re-read the clock on a Room emission, even between minute ticks. A fixed SQL
            // upper bound of "now" would hide entries made after opening the screen.
            val now = clock.instant()
            val snapshot = Clock.fixed(now, zone)
            fun today(owner: String, timestamp: Instant) = owner == memberId && timestamp >= start && timestamp <= now
            TodayMeasurements(
                today = MeasurementReadings(
                    bp = readings.bp.filter { today(it.memberId, it.timestamp) },
                    glucose = readings.glucose.filter { today(it.memberId, it.timestamp) },
                    weight = readings.weight.filter { today(it.memberId, it.timestamp) },
                ),
                week = ReadingType.entries.associateWith { type ->
                    val rule = MeasurementCoverageRule(memberId, type, week)
                    val matching = when (type) {
                        ReadingType.Bp -> MeasurementReadings(bp = readings.bp)
                        ReadingType.Glucose -> MeasurementReadings(glucose = readings.glucose)
                        ReadingType.Weight -> MeasurementReadings(weight = readings.weight)
                    }
                    MeasurementCoverageEngine.evaluate(rule, matching, snapshot).summary
                },
            )
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(
    private val coverage: MeasurementCoverageRepository = ServiceLocator.measurementCoverageRepository,
    currentMember: CurrentMemberStore = ServiceLocator.currentMemberStore,
    private val modelStatus: ModelLoadStatus = ServiceLocator.modelLoadStatus,
    private val members: MemberRepository = ServiceLocator.memberRepository,
    private val settings: UserSettingsRepository = ServiceLocator.userSettings,
    private val medications: MedicationRepository = ServiceLocator.medicationRepository,
    private val coach: CoachRepository = ServiceLocator.coachRepository,
    clocks: Flow<Clock> = calendarTicks(),
    sessions: BpSessionRepository = ServiceLocator.bpSessionRepository,
) : ViewModel() {
    private val whileVisible = SharingStarted.WhileSubscribed(replayExpirationMillis = 0)
    private val ticks = clocks.shareIn(viewModelScope, whileVisible, replay = 1)

    // Independent of today's date window so a session can continue after midnight.
    val openBpSession = currentMember.flow.flatMapLatest { id ->
        sessions.observeOpen(id)
    }.catch { emit(null) }.stateIn(viewModelScope, whileVisible, null)

    // Switch the entire collection together. No card for the new member can be
    // combined with a previous member's readings, medication rows or guideline.
    val state: StateFlow<TodayUiState> = combine(currentMember.flow, ticks) { id, clock ->
        TodayWindow(id, LocalDate.now(clock), clock.zone)
    }.distinctUntilChanged().flatMapLatest { window ->
        val memberId = window.memberId
        val dayStartMs = window.start.toEpochMilli()
        val doses = combine(
            medications.observeHistoryForMember(memberId),
            medications.observeSchedulesForMember(memberId),
            coach.observeDosesForDay(dayStartMs),
            medications.observeDoseRevisions(memberId, dayStartMs),
        ) { meds, schedules, recorded, snapshots ->
            deriveTodayDoses(meds, schedules, recorded, window.date, dayStartMs, snapshots) to meds.isNotEmpty()
        }
        val loading = TodayUiState(memberId = memberId, today = window.date)
        combine(
            window.measurements(coverage, ticks).flowOn(Dispatchers.Default),
            modelStatus.phase,
            members.observeActive(),
            settings.flow,
            doses,
        ) { measurements, phase, active, user, (todayMeds, hasMedications) ->
            val member = active.firstOrNull { it.id.toString() == memberId } ?: return@combine loading
            val rows = measurements.today
            val latestWeight = rows.weight.lastOrNull()
            loading.copy(
                week = measurements.week,
                todayBp = rows.bp,
                todayGlucose = rows.glucose,
                todayMeds = todayMeds,
                hasMedications = hasMedications,
                latestWeight = latestWeight,
                weightCount = rows.weight.size,
                weightBmi = latestWeight?.let { WeightGuideline.bmi(it.valueKg, member.heightCm) },
                modelPhase = if (user.recognitionBackend.isCloud) ModelLoadPhase.Ready else phase,
                guideline = member.guideline,
                glucoseUnit = GlucoseUnit.fromRaw(user.glucoseUnit),
                userName = user.userNickname,
                isLoading = false,
            )
        }
            .onStart { emit(loading) }
            .catch { emit(loading.copy(isLoading = false, error = true)) }
    }.buffer(0)
        .catch { emit(TodayUiState(isLoading = false, error = true)) }
        .stateIn(viewModelScope, whileVisible, TodayUiState())

    /**
     * Mark today's [dose] as taken / not-taken from the Today card. Writes the
     * dose under its deterministic id so the daily-log screen and a notification's
     * "Mark as taken" action stay in sync (same row). The observed flow re-emits,
     * so the card updates without any local state.
     */
    fun toggleDose(dose: TodayMedDose, taken: Boolean) {
        viewModelScope.launch {
            coach.upsertDose(dose.toLog(taken, System.currentTimeMillis()))
        }
    }
}
