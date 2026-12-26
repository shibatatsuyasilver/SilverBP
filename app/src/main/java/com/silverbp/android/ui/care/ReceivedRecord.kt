package com.silverbp.android.ui.care

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.care.legacyMedicationDose
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.sync.care.CareRecord
import com.silverbp.android.ui.coach.medicationChangeLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.measureContextLabel

@Composable
internal fun ReceivedRecord(record: CareRecord) {
    StandardCard(title = stringResource(typeLabel(record.type))) {
        SecondaryText(dateTime(record.timestamp))
        if (record.legacyMedicationDose) SecondaryText(stringResource(R.string.medication_legacy_dose))
        record.values.forEach { (field, value) ->
            if (field == "dose" && record.legacyMedicationDose) return@forEach
            fieldLabel(field)?.let { label ->
                Text(stringResource(R.string.care_dashboard_field, stringResource(label), careValue(field, value)),
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun careValue(field: String, value: String): String = when (field) {
    "changeType" -> stringResource(medicationChangeLabel(value))
    "irregularHeartbeat", "taken", "current" -> stringResource(when (value) {
        "1", "true" -> R.string.care_yes
        "0", "false" -> R.string.care_no
        else -> R.string.care_dashboard_unknown
    })
    "activeDurationMillis", "durationMillis" -> value.toDoubleOrNull()?.takeIf { it.isFinite() }?.let {
        stringResource(R.string.care_dashboard_minutes, it / 60_000)
    } ?: stringResource(R.string.care_dashboard_unknown)
    "measureContext" -> MeasureContext.entries.firstOrNull { it.raw == value }
        ?.let { measureContextLabel(it) } ?: stringResource(R.string.care_dashboard_unknown)
    "sodiumLevelRaw" -> when (value) {
        "low" -> stringResource(R.string.nutrition_sodium_low)
        "mid" -> stringResource(R.string.nutrition_sodium_mid)
        "high" -> stringResource(R.string.nutrition_sodium_high)
        else -> stringResource(R.string.care_dashboard_unknown)
    }
    "activityKind" -> when (value) {
        "walking" -> stringResource(R.string.exercise_kind_walking)
        "running" -> stringResource(R.string.exercise_kind_running)
        "brisk_walking" -> stringResource(R.string.exercise_kind_brisk_walking)
        "cycling" -> stringResource(R.string.exercise_kind_cycling)
        "treadmill" -> stringResource(R.string.exercise_kind_treadmill)
        "indoor_bike" -> stringResource(R.string.exercise_kind_indoor_bike)
        "elliptical" -> stringResource(R.string.exercise_kind_elliptical)
        "rower" -> stringResource(R.string.exercise_kind_rower)
        "stair_climber" -> stringResource(R.string.exercise_kind_stair_climber)
        "strength" -> stringResource(R.string.care_strength)
        else -> stringResource(R.string.care_dashboard_unknown)
    }
    else -> value
}

@StringRes
private fun fieldLabel(field: String): Int? = when (field) {
    "systolic" -> R.string.care_field_systolic
    "diastolic" -> R.string.care_field_diastolic
    "pulse" -> R.string.care_field_pulse
    "irregularHeartbeat" -> R.string.care_field_irregular
    "valueMgdl" -> R.string.care_field_glucose
    "measureContext" -> R.string.care_field_context
    "valueKg" -> R.string.care_field_weight
    "name" -> R.string.care_field_name
    "dose" -> R.string.care_field_dose
    "taken" -> R.string.care_field_taken
    "scheduledHour" -> R.string.care_field_hour
    "scheduledMinute" -> R.string.care_field_minute
    "current" -> R.string.care_field_current
    "changeType" -> R.string.medication_changes
    "caloriesKcal" -> R.string.care_field_calories
    "proteinG" -> R.string.care_field_protein
    "carbsG" -> R.string.care_field_carbs
    "fatG" -> R.string.care_field_fat
    "sodiumMg" -> R.string.care_field_sodium
    "sodiumLevelRaw" -> R.string.care_field_sodium_level
    "vegServings" -> R.string.care_field_veg
    "activityKind" -> R.string.care_field_activity
    "activeDurationMillis", "durationMillis" -> R.string.care_field_duration
    "distanceMeters" -> R.string.care_field_distance
    "stepCount" -> R.string.care_field_steps
    "durationMin" -> R.string.care_field_sleep
    else -> null
}
