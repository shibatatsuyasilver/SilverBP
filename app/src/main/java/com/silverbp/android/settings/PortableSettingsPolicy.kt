package com.silverbp.android.settings

import com.silverbp.android.backup.auto.AutoBackupFrequency
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.coach.DayOfWeekMask
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.VisionBackendOverride
import java.nio.ByteBuffer
import java.security.MessageDigest

/** The same typed allowlist guards restore planning, writes and tombstones. */
internal object PortableSettingsPolicy {
    const val CHAT_INCLUDE_RECORDS = "chat_include_records"
    const val CHAT_HEALTH_POLICY = "chat_health_policy"
    const val COACH_HEALTH_POLICY = "coach_health_policy"

    private val booleans = setOf(
        "allow_cellular_download", CHAT_INCLUDE_RECORDS, "coach_reminder_enabled",
        "did_offer_notif_prompt", "did_onboard", "diet_tracking_enabled", "enable_coach",
        "enable_health_connect", "enable_speculative_decoding", "model_downloaded",
        "notify_medal_unlock", "skipped_google_link", "sleep_tracking_enabled",
    )
    private val integers = mapOf(
        "accepted_policy_version" to 0..Int.MAX_VALUE,
        "coach_reminder_days_mask" to 0..DayOfWeekMask.ALL,
        "coach_reminder_hour" to 0..23,
        "coach_reminder_minute" to 0..59,
        "daily_sodium_mg" to 1000..4000,
        "daily_step_goal" to 2000..30000,
        "max_num_tokens" to 512..8192,
        "weekly_aerobic_min" to 60..600,
        "weekly_availability_days" to 0..7,
    )
    private val options = mapOf(
        "app_theme_mode" to AppThemeMode.entries.map { it.raw },
        "auto_backup_frequency" to AutoBackupFrequency.entries.map { it.raw },
        "experience_level" to ExperienceLevel.entries.map { it.raw } + "",
        "glucose_unit" to GlucoseUnit.entries.map { it.raw },
        "guideline" to HypertensionGuideline.entries.map { it.raw },
        "primary_goal" to PrimaryGoal.entries.map { it.raw } + "",
        "training_style" to TrainingStyle.entries.map { it.raw } + "",
        "vision_backend_override" to VisionBackendOverride.entries.map { it.raw },
        "weight_unit" to WeightUnit.entries.map { it.raw },
    )
    // Credentials (including legacy Gemini exports), provider selection and training
    // grants are device-local. An import must never redirect requests to another cloud.
    private val sensitive = setOf("chat_persona", "system_prompt", "user_nickname")
    private val cloudModels = setOf("gemini_model", "openai_model", "anthropic_model")
    private val strings = sensitive + cloudModels + setOf(
        "selected_model_id", CHAT_HEALTH_POLICY, COACH_HEALTH_POLICY,
    ) + options.keys

    fun allows(key: String): Boolean =
        key in booleans || key in integers || key in strings || key == "target_sleep_hours"

    fun isSensitive(key: String): Boolean = key in sensitive

    // Older snapshots carry these keys. Applying them can dismiss the restore
    // result via an onboarding redirect or silently record consent on a new device.
    fun keepLocalOnRestore(key: String): Boolean = when (key) {
        "accepted_policy_version", "did_onboard", "skipped_google_link" -> true
        else -> false
    }

    /** Match local setter normalization before comparing, including on repeated merges. */
    fun normalize(key: String, value: KvValue): KvValue? = when (value) {
        is KvValue.B -> value.takeIf { key in booleans }
        is KvValue.I -> integers[key]?.let { range ->
            val v = if (key == "coach_reminder_days_mask") value.value and DayOfWeekMask.ALL
            else value.value.coerceIn(range)
            KvValue.I(v)
        }
        is KvValue.F -> if (key == "target_sleep_hours" && value.value.isFinite()) {
            KvValue.F(value.value.coerceIn(4f, 12f))
        } else null
        is KvValue.T -> when {
            key !in strings -> null
            key in cloudModels -> value.takeIf { NativeCloudClient.isValidModelId(it.value) }?.let {
                if (key == "gemini_model") KvValue.T(GeminiCloudRecognizer.migrateRetiredModel(it.value)) else it
            }
            // Restore the chosen categories, never permission to skip the destination review.
            key == CHAT_HEALTH_POLICY || key == COACH_HEALTH_POLICY ->
                HealthContextPolicy.decode(value.value)?.let { KvValue.T(it.copy(reviewBeforeSend = true).encode()) }
            key == "user_nickname" -> KvValue.T(
                value.value.trim().take(UserSettingsRepository.MAX_NICKNAME_LEN).trimEnd(),
            )
            options[key]?.contains(value.value) == false -> null
            else -> value
        }
        is KvValue.L -> null
    }

    /** Order-independent snapshot ID. Length prefixes keep arbitrary free text unambiguous. */
    fun fingerprint(snapshot: Map<String, KvValue>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun field(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }
        for ((key, value) in snapshot.toSortedMap()) {
            field(key)
            field(when (value) {
                is KvValue.B -> value.value.toString()
                is KvValue.I -> value.value.toString()
                is KvValue.L -> value.value.toString()
                is KvValue.F -> value.value.toString()
                is KvValue.T -> value.value
            })
        }
        return digest.digest().toHexString()
    }
}
