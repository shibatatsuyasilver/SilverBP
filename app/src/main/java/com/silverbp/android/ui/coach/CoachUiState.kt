package com.silverbp.android.ui.coach

import com.silverbp.android.coach.CoachAuthorization
import com.silverbp.android.coach.CoachTask

/** Local plan and progress, independent of optional AI feedback. */
sealed interface CoachUiState {
    data object Loading : CoachUiState

    data class Ready(
        val todayTask: TodayTaskUi,
        val modules: List<ModuleRowUi>,
        val weeklyProgress: WeeklyProgressUi,
        /** The engine task, never a free-text title produced by the model. */
        val task: CoachTask?,
    ) : CoachUiState
}

/** Single primary action shown at the top of the Coach tab. */
data class TodayTaskUi(
    val title: String,
    val subtitle: String? = null,
    val completed: Boolean = false,
    /** When true the run-engine flagged today as a recovery day; UI shows a red banner instead of the action button. */
    val safetyHold: Boolean = false,
    /** Minutes of qualifying exercise logged today (Walking + Running). */
    val achievedMinutes: Int = 0,
    /** Target minutes for today's exercise task; 0 means no quantitative target. */
    val targetMinutes: Int = 0,
    /** True when today has no scheduled Exercise task (Wed/Sat). UI renders a rest-day headline instead. */
    val isRestDay: Boolean = false,
)

/**
 * Row showing one of the four lifestyle modules (Exercise/Diet/Sleep/Medication)
 * with a simple ratio-based progress ring.
 */
data class ModuleRowUi(
    val moduleKey: ModuleKey,
    val displayName: String,
    val completed: Int,
    val target: Int,
    val tapRoute: String? = null,
) {
    val ratio: Float get() = if (target == 0) 0f else (completed.toFloat() / target).coerceIn(0f, 1f)
}

enum class ModuleKey { Exercise, Diet, Sleep, Medication }

/**
 * Compact card summarising last 7 days. PR1 only shows a placeholder caption —
 * the Vico chart wires up in PR3 once CoachRepository exposes weekly history.
 */
data class WeeklyProgressUi(
    val placeholderText: String,
    val hasData: Boolean = false,
)

/** Transient model output and a safe, localized error resource. */
internal data class NarrationUi(
    val text: String = "",
    val sending: CoachAuthorization? = null,
    val error: Int? = null,
) {
    val isStreaming: Boolean get() = sending != null
}

/**
 * Weekly calendar view of the current [com.silverbp.android.coach.CoachPlan].
 * Seven [WeekDayUi] columns (Mon..Sun), each carrying the tasks that land on
 * that day after honoring per-task [WeekTaskUi.movedDayOffset].
 */
data class WeeklyPlanUi(
    val days: List<WeekDayUi>,
    /** Index 0..6 of today within the week, or null when today is outside this plan's week. */
    val todayIndex: Int?,
)

/** One Mon..Sun column. [dayOffset] is 0..6 from the week start. */
data class WeekDayUi(
    val dayOffset: Int,
    val tasks: List<WeekTaskUi>,
)

/** One task chip inside a [WeekDayUi]. */
data class WeekTaskUi(
    val id: String,
    val title: String,
    val moduleKey: ModuleKey,
    val completed: Boolean,
    val skipped: Boolean,
)
