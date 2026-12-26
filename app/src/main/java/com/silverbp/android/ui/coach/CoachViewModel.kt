package com.silverbp.android.ui.coach

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.chat.chatOptional
import com.silverbp.android.coach.CoachEngine
import com.silverbp.android.coach.CoachNarrator
import com.silverbp.android.coach.CoachPlan
import com.silverbp.android.coach.CoachRepository
import com.silverbp.android.coach.CoachTask
import com.silverbp.android.coach.LifestyleModule
import com.silverbp.android.coach.TodayExerciseTaskGenerator
import com.silverbp.android.coach.TodayTaskOverlay
import com.silverbp.android.coach.WeeklyLifestyleLogs
import com.silverbp.android.coach.cardioCredits
import com.silverbp.android.coach.effectiveDayOffset
import com.silverbp.android.coach.exerciseForDay
import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.SleepLogEntity
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ExerciseRepository
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.health.classifySodium
import com.silverbp.android.settings.UserSettingsRepository
import com.silverbp.android.training.TrainingSafety
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Fallback nightly sleep target (7h) when the plan carries no Sleep task. */
private const val DEFAULT_SLEEP_TARGET_MIN = 7 * 60

/**
 * Pure helper for the Exercise weekly-progress row: counts the distinct
 * local-zone calendar dates on which there is at least one [ExerciseSession].
 * Extracted as a top-level `internal` function so the same-package JUnit test
 * can call it directly (mirrors `CoachRepository.countScheduledInWeek`).
 */
internal fun countDistinctExerciseDays(
    sessions: List<ExerciseSession>,
    zone: ZoneId,
): Int = sessions
    .map { it.startedAt.atZone(zone).toLocalDate() }
    .distinct()
    .size

/**
 * Diet ring numerator: a logged day counts when sodium isn't "high" — the same
 * threshold the weekly report uses for `sodiumDaysOver` (CoachEngine). Pure +
 * `internal` for direct unit testing.
 */
internal fun countDietDoneDays(dietDays: List<DietCheckEntity>): Int =
    dietDays.count { it.sodiumLevelRaw != "high" }

/**
 * Sleep ring numerator: a logged day counts when duration meets [targetMin].
 * Pure + `internal` for direct unit testing.
 */
internal fun countSleepDoneDays(sleepDays: List<SleepLogEntity>, targetMin: Int): Int =
    sleepDays.count { it.durationMin >= targetMin }

/**
 * Coach ViewModel.
 *
 * Source of truth: [CoachRepository.observeCurrentPlan] (Room-backed Flow).
 * On first observation, if there is no plan for the current week, we trigger
 * [CoachEngine.generateWeeklyPlan] once and persist it.
 *
 * Today task contract:
 *  - Quantitative parts (minutes, intensity, safetyHold) come from
 *    [CoachEngine] inside [CoachTask] — never from the LLM.
 *  - The headline title/subtitle is regenerated each day by
 *    [TodayExerciseTaskGenerator] referencing the user's last-7-day
 *    exercise records, then cached in `_overlay`.
 *  - Completion is *derived* from today's exercise sessions
 *    (≥ targetMin × 0.8 of qualifying minutes). The derived flag is
 *    written back to [CoachRepository.setTaskCompleted] so weekly
 *    adherence aggregates stay correct; the user cannot mark complete
 *    by hand any more.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CoachViewModel(
    private val coachRepo: CoachRepository = ServiceLocator.coachRepository,
    private val engine: CoachEngine = ServiceLocator.coachEngine,
    internal val narrator: CoachNarrator = ServiceLocator.coachNarrator,
    private val taskGenerator: TodayExerciseTaskGenerator = ServiceLocator.todayExerciseTaskGenerator,
    private val exerciseRepo: ExerciseRepository = ServiceLocator.exerciseRepository,
    private val userSettings: UserSettingsRepository = ServiceLocator.userSettings,
    private val currentMemberStore: CurrentMemberStore = ServiceLocator.currentMemberStore,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {

    private val nowMillis: Long get() = clock.millis()

    internal val feedback = CoachFeedbackController(viewModelScope, userSettings)

    private data class KeyedOverlay(val key: String, val overlay: TodayTaskOverlay)

    private val _overlay = MutableStateFlow<KeyedOverlay?>(null)
    private var overlayJob: Job? = null
    private var lastOverlayKey: String? = null

    // Re-evaluate pending exercise tasks on BP edits, including while the
    // current plan was initially deferred for a missing measurement.
    val safety = ServiceLocator.workoutStartCoordinator.observe()
        .onEach { engine.ensureCurrentPlan() }
        .catch { emit(TrainingSafety.MeasureFirst) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0, 0), TrainingSafety.MeasureFirst)

    /**
     * Re-pull Health Connect sleep/nutrition whenever the Coach screen resumes —
     * not only on app cold start. Without this, sleep logged overnight wouldn't
     * appear until the process was fully restarted.
     *
     * Reads in the FOREGROUND (the Coach screen is visible) instead of enqueuing
     * a background worker: Android 15+ (API 35/36) blocks Health Connect reads
     * from background WorkManager jobs unless the app holds
     * READ_HEALTH_DATA_IN_BACKGROUND. The background backfill workers were
     * silently returning zero rows on Android 16 for exactly this reason, so the
     * resume path now reads directly — data appears even for a user who only
     * granted the foreground read. No-ops when the toggle/permission is missing.
     */
    fun refreshHealthConnectBackfills() {
        viewModelScope.launch {
            val s = runCatching { userSettings.flow.first() }.getOrNull() ?: return@launch
            if (!s.enableCoach) return@launch
            val bridge = ServiceLocator.healthConnectBridge
            val today = LocalDate.now(zone)
            val from = today.minusDays(13) // last 14 days, matches the backfill workers
            val now = nowMillis
            if (s.sleepTrackingEnabled) {
                runCatching {
                    val perm = bridge.hasSleepReadPermission()
                    val rows = bridge.querySleep(from, today, zone)
                    rows?.forEach { e ->
                        coachRepo.upsertSleep(
                            SleepLogEntity(
                                dayStart = e.dayStartMillis,
                                durationMin = e.durationMin,
                                sourceRaw = "hc",
                                updatedAt = now,
                            )
                        )
                    }
                }.onFailure { Log.w(TAG_SYNC, "sleep sync failed") }
            }
            if (s.dietTrackingEnabled) {
                runCatching {
                    bridge.queryNutrition(from, today, zone)?.forEach { e ->
                        val existing = coachRepo.dietForDay(e.dayStartMillis)
                        // Never trample a manually-logged sodium value.
                        if (existing != null && existing.sourceRaw == "manual") return@forEach
                        coachRepo.upsertDiet(
                            DietCheckEntity(
                                dayStart = e.dayStartMillis,
                                sodiumLevelRaw = classifySodium(e.sodiumMg),
                                vegServings = existing?.vegServings ?: 0,
                                sourceRaw = "hc",
                                updatedAt = now,
                            )
                        )
                    }
                }
            }
        }
    }

    // Coach summary follows the currently-selected member (like Today/History),
    // so its medication tiles match the member-scoped manage/log screens. Without
    // this, an imported foreign-member medication would surface here as an extra
    // tile that the member-scoped manage screen can neither list nor delete.
    private val lifestyleLogsFlow: Flow<WeeklyLifestyleLogs> =
        currentMemberStore.flow.flatMapLatest { memberId ->
            coachRepo.observeWeeklyLifestyleLogs(
                weekStartDate = currentWeekStart(),
                zone = zone,
                memberId = memberId,
            )
        }

    val state: StateFlow<CoachUiState> = combine(
        coachRepo.observeCurrentPlan(nowMillis),
        exerciseRepo.observeRange(weekStart(), weekEnd().minusMillis(1)),
        lifestyleLogsFlow,
        _overlay,
        safety,
    ) { plan, weekSessions, lifestyleLogs, overlay, gate ->
        if (plan == null) {
            CoachUiState.Loading
        } else {
            val unrestricted = gate == TrainingSafety.Allow
            val ready = buildReadyState(plan, weekSessions, lifestyleLogs, overlay.takeIf { unrestricted })
            val key = ready.task?.takeIf { unrestricted && !it.safetyHold }?.let { overlayKey(plan.id, it.id) }
            if (key != lastOverlayKey) {
                lastOverlayKey = key
                feedback.reset()
                overlayJob?.cancel()
                _overlay.value = null
                if (key != null) refreshOverlay(key, ready.task)
            }
            ready
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CoachUiState.Loading)

    /**
     * Weekly calendar projection of the current plan. Honors per-task
     * [CoachTask.movedDayOffset] (a moved task shows on its new day) and keeps
     * skipped tasks visible (flagged via [WeekTaskUi.skipped]). Null while no
     * plan exists; drives the weekly-plan screen.
     */
    val weeklyPlan: StateFlow<WeeklyPlanUi?> =
        combine(
            coachRepo.observeCurrentPlan(nowMillis),
            exerciseRepo.observeRange(weekStart(), weekEnd().minusMillis(1)),
        ) { plan, sessions -> plan?.let { buildWeeklyPlan(it, sessions) } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun buildWeeklyPlan(plan: CoachPlan, sessions: List<ExerciseSession>): WeeklyPlanUi {
        val today = LocalDate.now(clock.withZone(zone))
        val credits = plan.cardioCredits(sessions, today, zone).associate { it.task.id to it.completed }
        val byDay = plan.tasks.distinctBy { it.id }.groupBy { it.effectiveDayOffset }
        val days = (0..6).map { offset ->
            WeekDayUi(
                dayOffset = offset,
                tasks = byDay[offset].orEmpty().map { it.toWeekTaskUi(credits[it.id]) },
            )
        }
        val weekStart = Instant.ofEpochMilli(plan.weekStartMillis).atZone(zone).toLocalDate()
        val rawOffset = (today.toEpochDay() - weekStart.toEpochDay()).toInt()
        val todayIndex = rawOffset.takeIf { it in 0..6 }
        return WeeklyPlanUi(days = days, todayIndex = todayIndex)
    }

    private fun CoachTask.toWeekTaskUi(credit: Boolean?): WeekTaskUi = WeekTaskUi(
        id = id,
        title = title,
        moduleKey = when (module) {
            LifestyleModule.Exercise -> ModuleKey.Exercise
            LifestyleModule.Diet -> ModuleKey.Diet
            LifestyleModule.Sleep -> ModuleKey.Sleep
            LifestyleModule.Medication -> ModuleKey.Medication
        },
        completed = !skipped && !safetyHold && (credit ?: (completedAtMillis != null)),
        skipped = skipped,
    )

    /** Move a task to a different weekday. Pass null to clear the override. */
    fun moveTask(taskId: String, newDayOffset: Int?) {
        viewModelScope.launch { coachRepo.moveTask(taskId, newDayOffset) }
    }

    /** Toggle the skipped flag. Skipped tasks are excluded from the adherence denominator. */
    fun setSkipped(taskId: String, skipped: Boolean) {
        viewModelScope.launch { coachRepo.markSkipped(taskId, skipped) }
    }

    private fun refreshOverlay(key: String, today: CoachTask) {
        overlayJob = viewModelScope.launch {
            val produced = chatOptional { taskGenerator.generate(today) }
            if (produced != null) _overlay.value = KeyedOverlay(key, produced)
        }
    }

    private suspend fun buildReadyState(
        plan: CoachPlan,
        weekSessions: List<ExerciseSession>,
        lifestyleLogs: WeeklyLifestyleLogs,
        overlay: KeyedOverlay?,
    ): CoachUiState.Ready {
        val today = LocalDate.now(clock.withZone(zone))
        val credits = plan.cardioCredits(weekSessions, today, zone)
        for (credit in credits) {
            if (credit.completed != (credit.task.completedAtMillis != null)) {
                coachRepo.setTaskCompleted(credit.task.id, if (credit.completed) clock.millis() else null)
            }
        }
        val priorityToday = plan.exerciseForDay(today, zone, credits)
        val credit = credits.firstOrNull { it.task == priorityToday }
        val isRestDay = priorityToday == null
        val targetMin = priorityToday?.targetValue?.toInt() ?: 0
        val achievedMin = credit?.achievedMinutes ?: 0
        val derivedCompleted = credit?.completed == true

        // Diet: a day counts when sodium is not "high" — the same threshold the
        // weekly report uses for `sodiumDaysOver` (CoachEngine). Sleep: a day
        // counts when logged duration meets the plan's sleep target (hours →
        // minutes), defaulting to 7h if the plan has no Sleep task.
        val sleepTargetMin = plan.tasks
            .firstOrNull { it.module == LifestyleModule.Sleep }
            ?.targetValue
            ?.let { (it * 60).toInt() }
            ?: DEFAULT_SLEEP_TARGET_MIN
        val dietDoneDays = countDietDoneDays(lifestyleLogs.dietDays)
        val sleepDoneDays = countSleepDoneDays(lifestyleLogs.sleepDays, sleepTargetMin)

        val baseModules = listOf(
            ModuleRowUi(
                moduleKey = ModuleKey.Exercise,
                displayName = "Exercise",
                completed = countDistinctExerciseDays(weekSessions.filter { it.trainingMillis > 0 }, zone),
                target = 7,
            ),
            ModuleRowUi(
                moduleKey = ModuleKey.Diet,
                displayName = "Diet",
                completed = dietDoneDays,
                target = 7,
            ),
            ModuleRowUi(
                moduleKey = ModuleKey.Sleep,
                displayName = "Sleep",
                completed = sleepDoneDays,
                target = 7,
            ),
        )
        val medRows = lifestyleLogs.perMed.map { p ->
            ModuleRowUi(
                moduleKey = ModuleKey.Medication,
                displayName = p.medicationName,
                completed = p.taken,
                target = p.scheduled,
            )
        }
        val modules = baseModules + medRows

        val activeOverlay = if (priorityToday != null && overlay != null &&
            overlay.key == overlayKey(plan.id, priorityToday.id)
        ) overlay.overlay else null
        val title = if (isRestDay) "" else (activeOverlay?.title ?: priorityToday!!.title)
        val subtitle = when {
            isRestDay -> null
            activeOverlay?.subtitle != null -> activeOverlay.subtitle
            priorityToday?.targetUnit != null && priorityToday.targetValue != null ->
                "${formatTarget(priorityToday.targetValue)} ${priorityToday.targetUnit}"
            else -> null
        }

        return CoachUiState.Ready(
            todayTask = TodayTaskUi(
                title = title,
                subtitle = subtitle,
                completed = derivedCompleted,
                safetyHold = priorityToday?.safetyHold == true,
                achievedMinutes = achievedMin,
                targetMinutes = targetMin,
                isRestDay = isRestDay,
            ),
            modules = modules,
            weeklyProgress = WeeklyProgressUi(
                placeholderText = "Charts will appear once 7 days of data are available.",
                hasData = false,
            ),
            task = priorityToday,
        )
    }

    private fun formatTarget(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString() else "%.1f".format(value)

    private fun overlayKey(planId: String, taskId: String): String =
        "$planId:$taskId:${LocalDate.now(clock.withZone(zone))}"

    private fun currentWeekStart(): LocalDate {
        val today = LocalDate.now(clock)
        return today.minusDays((today.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())
    }

    private fun weekStart(): Instant =
        currentWeekStart().atStartOfDay(zone).toInstant()

    private fun weekEnd(): Instant =
        currentWeekStart().plusDays(7).atStartOfDay(zone).toInstant()

    private companion object {
        const val TAG_SYNC = "CoachHCSync"
    }
}
