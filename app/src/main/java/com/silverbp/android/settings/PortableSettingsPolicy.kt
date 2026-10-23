package com.silverbp.android.settings

/** Imported snapshots may edit only portable settings, including tombstones. */
internal object PortableSettingsPolicy {
    private val keys = setOf(
        "accepted_policy_version",
        "allow_cellular_download",
        "app_theme_mode",
        "auto_backup_frequency",
        "chat_include_records",
        "chat_persona",
        "coach_reminder_days_mask",
        "coach_reminder_enabled",
        "coach_reminder_hour",
        "coach_reminder_minute",
        "daily_sodium_mg",
        "daily_step_goal",
        "did_offer_notif_prompt",
        "did_onboard",
        "diet_tracking_enabled",
        "enable_coach",
        "enable_health_connect",
        "enable_speculative_decoding",
        "experience_level",
        "gemini_api_key",
        "gemini_model",
        "glucose_unit",
        "guideline",
        "max_num_tokens",
        "model_downloaded",
        "notify_medal_unlock",
        "primary_goal",
        "recognition_backend",
        "selected_model_id",
        "skipped_google_link",
        "sleep_tracking_enabled",
        "system_prompt",
        "target_sleep_hours",
        "training_style",
        "user_nickname",
        "vision_backend_override",
        "weekly_aerobic_min",
        "weekly_availability_days",
        "weight_unit",
    )

    fun allows(key: String): Boolean = key in keys
}
