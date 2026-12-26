package com.silverbp.android.settings

import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableSettingsPolicyTest {
    @Test fun `health data policy keys accept only validated and normalized selections`() {
        for (key in listOf("chat_health_policy", "coach_health_policy")) {
            assertTrue(PortableSettingsPolicy.allows(key))
            val canonical = HealthContextPolicy.defaults(HealthContextScope.Chat).encode()
            assertEquals(
                KvValue.T(canonical),
                PortableSettingsPolicy.normalize(key, KvValue.T("v1|true|false|false|true|exercise,bp,glucose")),
            )
            assertNull(PortableSettingsPolicy.normalize(key, KvValue.B(true)))
            assertNull(PortableSettingsPolicy.normalize(key, KvValue.T("v1|true|false|false|true|unknown")))
        }
        assertEquals(KvValue.B(false), PortableSettingsPolicy.normalize("chat_include_records", KvValue.B(false)))
        assertNull(PortableSettingsPolicy.normalize("chat_include_records", KvValue.T("true")))
    }

    @Test fun `restore and tombstones cannot alter device security or account state`() {
        for (key in listOf("app_lock_enabled", "app_lock_timeout_seconds", "google_account_email",
            "google_account_id", "last_known_entitlement", "debug_premium_override", "unknown_future_key",
            "gemini_api_key", "openai_api_key", "anthropic_api_key", "recognition_backend",
            "training_cloud_consent", "training_cloud_backend")) {
            assertFalse(key, PortableSettingsPolicy.allows(key))
        }
    }

    @Test fun `portable preferences remain restorable`() {
        for (key in listOf("guideline", "app_theme_mode", "user_nickname", "max_num_tokens",
            "gemini_model", "openai_model", "anthropic_model")) {
            assertTrue(key, PortableSettingsPolicy.allows(key))
        }
    }
}
