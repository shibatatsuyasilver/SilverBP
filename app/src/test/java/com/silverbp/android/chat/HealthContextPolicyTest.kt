package com.silverbp.android.chat

import com.silverbp.android.chat.HealthCategory.BloodPressure
import com.silverbp.android.chat.HealthCategory.Exercise
import com.silverbp.android.chat.HealthCategory.Glucose
import com.silverbp.android.chat.HealthContextScope.Chat
import com.silverbp.android.chat.HealthContextScope.Coach
import com.silverbp.android.settings.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthContextPolicyTest {
    @Test fun chatKeepsOnlyPreviouslyIncludedCategoriesAndCoachRequiresItsOwnGrant() {
        val settings = UserSettings()
        assertEquals(setOf(BloodPressure, Glucose, Exercise), settings.healthPolicy(Chat).enabledCategories)
        assertTrue(settings.healthPolicy(Coach).enabledCategories.isEmpty())
        assertEquals(HealthCategory.entries.toSet(), settings.coachHealthPolicy.categories)
        for (scope in HealthContextScope.entries) {
            val policy = settings.healthPolicy(scope)
            assertEquals(HealthContextPolicy.defaults(scope), policy)
            assertTrue(policy.reviewBeforeSend)
            assertFalse(policy.includeNotes)
            assertFalse(policy.includeIdentifiers)
        }
    }

    @Test fun oldSwitchAppliesToChatOnlyAndCanNeverOverrideAnExplicitRevocation() {
        val chat = HealthContextPolicy.defaults(Chat)
        val off = chat.copy(includeHealthContext = false)
        assertEquals(chat, HealthContextPolicy.fromStored(Chat, null))
        assertEquals(chat, HealthContextPolicy.fromStored(Chat, null, true))
        assertEquals(off, HealthContextPolicy.fromStored(Chat, null, false))
        assertEquals(off, HealthContextPolicy.fromStored(Chat, chat.encode(), false))
        assertEquals(off, HealthContextPolicy.fromStored(Chat, off.encode(), true))
        val coach = HealthContextPolicy.defaults(Coach)
        assertEquals(coach, HealthContextPolicy.fromStored(Coach, null, true))
        val enabled = coach.copy(includeHealthContext = true)
        assertEquals(enabled, HealthContextPolicy.fromStored(Coach, enabled.encode(), false))
    }

    @Test fun everySelectionAndFlagCombinationRoundTripsInStableOrder() {
        val all = HealthCategory.entries
        for (mask in 0 until (1 shl all.size)) {
            val categories = all.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            for (flags in 0..15) {
                val policy = HealthContextPolicy(
                    includeHealthContext = flags and 1 != 0,
                    categories = categories.toSet(),
                    includeNotes = flags and 2 != 0,
                    includeIdentifiers = flags and 4 != 0,
                    reviewBeforeSend = flags and 8 != 0,
                )
                val raw = policy.encode()
                assertEquals(raw, policy.copy(categories = categories.reversed().toSet()).encode())
                assertEquals(policy, HealthContextPolicy.decode(raw))
                assertEquals(policy, HealthContextPolicy.fromStored(Chat, raw, policy.enabledCategories.isNotEmpty()))
                assertEquals(policy, HealthContextPolicy.fromStored(Coach, raw))
            }
        }
    }

    @Test fun malformedOrFutureValuesFailClosedInsteadOfFallingBackToTheOldSwitch() {
        for (raw in listOf(
            "", "v2|true|false|false|true|bp", "v1|true|false|false|true",
            "v1|true|false|not-a-flag|true|bp", "v1|true|true|false|false|bp,bp",
            "v1|true|false|false|true|bp,other", "v1|true|false|false|true|bp,",
            "v1|true|false|false|true|bp|unexpected", "x".repeat(1_000),
        )) {
            assertNull(HealthContextPolicy.decode(raw))
            assertFalse(HealthContextPolicy.fromStored(Chat, raw, true).includeHealthContext)
            assertFalse(HealthContextPolicy.fromStored(Coach, raw).includeHealthContext)
        }
    }
}
