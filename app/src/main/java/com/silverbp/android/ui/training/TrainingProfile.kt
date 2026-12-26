package com.silverbp.android.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.PrimaryGoal
import com.silverbp.android.settings.TrainingStyle
import com.silverbp.android.training.TrainingProfileResolver
import com.silverbp.android.training.TrainingReport
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Composable
internal fun TrainingProfile(
    value: TrainingProfileEntity,
    report: TrainingReport,
    saving: Boolean,
    change: (TrainingProfileEntity) -> Unit,
    confirm: () -> Unit,
) {
    val experience = listOf(
        0 to R.string.training_no_experience, 1 to R.string.training_under_three,
        3 to R.string.training_three_months, 12 to R.string.training_one_year, 24 to R.string.training_two_years,
    )
    StandardCard(title = stringResource(R.string.training_experience)) {
        Text(stringResource(R.string.training_privacy), style = MaterialTheme.typography.bodyMedium)
        Choices(R.string.training_cardio, experience, value.cardioExperienceMonths) {
            change(value.answerExperience(true, it))
        }
        Choices(R.string.training_strength, experience, value.strengthExperienceMonths) {
            change(value.answerExperience(false, it))
        }
        NumberChoices(R.string.training_recent_days, (0..7).toList(), value.recentDaysPerWeek) {
            change(value.copy(recentDaysPerWeek = it))
        }
        Choices(
            R.string.training_break,
            listOf(
                0 to R.string.training_none, 14 to R.string.training_break_short,
                28 to R.string.training_break_month, 56 to R.string.training_break_two,
                90 to R.string.training_break_long,
            ), value.breakDays,
        ) { change(value.copy(breakDays = it)) }
    }
    StandardCard(title = stringResource(R.string.training_availability)) {
        Text(stringResource(R.string.training_days_hint), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
            for (day in DayOfWeek.values()) {
                val bit = 1 shl day.ordinal
                ExpressiveFilterChip(
                    day.getDisplayName(TextStyle.SHORT, Locale.getDefault()), value.availableDaysMask and bit != 0,
                    { change(value.copy(availableDaysMask = value.availableDaysMask xor bit)) },
                )
            }
        }
        if (value.availableDaysMask == 0) {
            Text(stringResource(R.string.training_days_required), color = MaterialTheme.colorScheme.error)
        }
        NumberChoices(R.string.training_minutes, listOf(10, 15, 20, 30, 45, 60, 90), value.availableMinutes) {
            change(value.copy(availableMinutes = it))
        }
        Choices(
            R.string.training_goal,
            listOf("health" to R.string.training_health) + PrimaryGoal.entries.map { it.raw to it.labelRes },
            value.goalRaw,
        ) { change(value.copy(goalRaw = it)) }
        Choices(
            R.string.training_style, TrainingStyle.entries.map { it.raw to it.labelRes }, value.trainingStyleRaw,
        ) { change(value.copy(trainingStyleRaw = it)) }
        MultipleChoices(
            R.string.training_activities, value.preferredActivitiesJson,
            listOf(
                "walking" to R.string.exercise_kind_walking, "brisk_walking" to R.string.exercise_kind_brisk_walking,
                "running" to R.string.exercise_kind_running, "cycling" to R.string.exercise_kind_cycling,
                "machine" to R.string.training_machine, "strength" to R.string.training_strength,
            ),
        ) { change(value.copy(preferredActivitiesJson = it)) }
        MultipleChoices(
            R.string.training_equipment, value.equipmentJson,
            listOf(
                "bodyweight" to R.string.goal_style_body_weight, "dumbbell" to R.string.training_dumbbell,
                "band" to R.string.training_band, "gym" to R.string.training_gym,
            ),
        ) { change(value.copy(equipmentJson = it)) }
    }

    StandardCard(title = stringResource(R.string.training_safety)) {
        Choices(
            R.string.training_restrictions,
            listOf(
                "" to R.string.training_none, "medical" to R.string.training_medical,
                "pain" to R.string.training_pain, "unsure" to R.string.training_unsure,
            ), value.restrictionsRaw.orEmpty(),
        ) { change(value.copy(restrictionsRaw = it.ifBlank { null })) }
        if (value.restrictionsRaw != null) {
            Text(stringResource(R.string.training_restricted), color = MaterialTheme.colorScheme.error)
            EmergencyWarning()
        }
        Toggle(R.string.training_gentle, value.gentleMode) { change(value.copy(gentleMode = it)) }
        Text(stringResource(R.string.training_gentle_hint), style = MaterialTheme.typography.bodyMedium)
        Toggle(R.string.training_auto, value.autoProgressionEnabled) { change(value.copy(autoProgressionEnabled = it)) }
    }

    StandardCard(title = stringResource(R.string.training_confirm_levels)) {
        Text(stringResource(R.string.training_level_hint))
        val levels = ExperienceLevel.entries.map { it.raw to it.labelRes }
        for (cardio in listOf(true, false)) {
            val current = if (cardio) value.cardioLevel else value.strengthLevel
            Choices(if (cardio) R.string.training_cardio else R.string.training_strength, levels, current) {
                change(TrainingProfileResolver.adjust(value, cardio, checkNotNull(ExperienceLevel.fromRaw(it)), System.currentTimeMillis()))
            }
            Estimate(if (cardio) report.cardio else report.strength)
        }
        if (value.availableDaysMask == 0) Text(stringResource(R.string.training_days_required))
        ExpressivePrimaryButton(
            stringResource(R.string.training_confirm), confirm,
            enabled = !saving && value.availableDaysMask != 0, fillWidth = true,
        )
    }
    Text(stringResource(R.string.training_disclaimer), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun NumberChoices(label: Int, options: List<Int>, value: Int, select: (Int) -> Unit) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
        options.forEach { number ->
            ExpressiveFilterChip(number.toString(), number == value, { select(number) })
        }
    }
}

@Composable
private fun MultipleChoices(label: Int, json: String, options: List<Pair<String, Int>>, update: (String) -> Unit) {
    val selected = remember(json) {
        runCatching { Json.decodeFromString<Set<String>>(json) }.getOrDefault(emptySet())
    }
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        options.forEach { (key, name) ->
            ExpressiveFilterChip(stringResource(name), key in selected, {
                update(Json.encodeToString(if (key in selected) selected - key else selected + key))
            })
        }
    }
}
