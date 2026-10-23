package com.silverbp.android.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableSettingsPolicyTest {
    @Test fun `restore and tombstones cannot alter device security or account state`() {
        for (key in listOf("app_lock_enabled", "app_lock_timeout_seconds", "google_account_email",
            "google_account_id", "last_known_entitlement", "debug_premium_override", "unknown_future_key")) {
            assertFalse(key, PortableSettingsPolicy.allows(key))
        }
    }

    @Test fun `portable preferences remain restorable`() {
        for (key in listOf("guideline", "app_theme_mode", "user_nickname", "gemini_api_key", "max_num_tokens")) {
            assertTrue(key, PortableSettingsPolicy.allows(key))
        }
    }
}
