package com.silverbp.android.legal

import com.silverbp.android.recognition.XaiConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyPolicyTest {
    @Test fun grokVoiceDisclosureRequiresPolicyVersionSix() {
        assertEquals(6, CURRENT_PRIVACY_POLICY_VERSION)
    }

    @Test fun bothPublishedLanguagesMatchTheConsentVersionAndVoiceEndpoint() {
        val policy = File("../docs/privacy.html").readText()
        for ((locale, versionLabel) in mapOf("en" to "Version", "zh-tw" to "版本")) {
            val section = policy.substringAfter("<section id=\"$locale\"", "").substringBefore("</section>")
            assertTrue(locale, "2026-12-30 · $versionLabel $CURRENT_PRIVACY_POLICY_VERSION" in section)
            assertTrue(locale, XaiConfig.REALTIME_ENDPOINT in section)
            assertTrue(locale, "Grok Voice" in section.substringAfter("RECORD_AUDIO").substringBefore("</li>"))
        }
    }
}
