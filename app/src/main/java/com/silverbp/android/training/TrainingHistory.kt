package com.silverbp.android.training

import com.silverbp.android.coach.CoachPlan
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.strength.StrengthWorkoutSession

/** An owner-only snapshot. The preceding sessions establish gaps without loading the entire history. */
data class TrainingHistory(
    val cardio: List<ExerciseSession> = emptyList(),
    val strength: List<StrengthWorkoutSession> = emptyList(),
    val feedback: List<TrainingFeedbackEntity> = emptyList(),
    val checkins: List<TrainingCheckinEntity> = emptyList(),
    val plans: List<CoachPlan> = emptyList(),
    val taskDetails: List<TrainingTaskDetailEntity> = emptyList(),
    val previousCardioEnd: Long? = null,
    val previousStrengthEnd: Long? = null,
    val recentBpFlag: Boolean = false,
    val officialWeeks: List<TrainingWeekEntity> = emptyList(),
)
