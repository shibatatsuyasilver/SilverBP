package com.silverbp.android.sync

import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.settings.KvValue
import com.silverbp.android.settings.PortableSettingsPolicy.CHAT_HEALTH_POLICY
import com.silverbp.android.settings.PortableSettingsPolicy.CHAT_INCLUDE_RECORDS
import com.silverbp.android.settings.PortableSettingsPolicy.COACH_HEALTH_POLICY
import com.silverbp.android.settings.PortableSettingsPolicy.fingerprint
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthContextSettingsSyncTest {
    private val clock = HlcClock(nodeId = 3L, now = { 100L })
    private val chat = HealthContextPolicy(true, setOf(HealthCategory.Weight), includeNotes = true)
    private val coach = HealthContextPolicy(
        true, setOf(HealthCategory.Medication, HealthCategory.Sleep),
        includeIdentifiers = true, reviewBeforeSend = false,
    )

    private class Store(vararg initial: Pair<String, KvValue>) {
        val values = mutableMapOf(*initial)
        val mapper = SettingsKvSyncMapper({ values.toMap() }) { changes, expected ->
            if (expected != null) assertEquals(expected, fingerprint(values.filterKeys { it in changes }))
            for ((key, value) in changes) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }

        fun read(scope: HealthContextScope): HealthContextPolicy {
            val key = if (scope == HealthContextScope.Chat) CHAT_HEALTH_POLICY else COACH_HEALTH_POLICY
            return HealthContextPolicy.fromStored(
                scope, (values[key] as? KvValue.T)?.value, (values[CHAT_INCLUDE_RECORDS] as? KvValue.B)?.value,
            )
        }
    }

    @Test fun policiesRoundTripThroughPreviewAndSyncButAutomaticSendingStaysLocal() = runBlocking {
        val source = Store(
            CHAT_HEALTH_POLICY to KvValue.T(chat.encode()),
            COACH_HEALTH_POLICY to KvValue.T(coach.encode()),
        )
        val records = source.mapper.snapshotRecords(clock)
        val coaching = records.single { it.pk == COACH_HEALTH_POLICY }
        assertEquals(SyncValue.Text(coach.copy(reviewBeforeSend = true).encode()), coaching.payload[2])
        // An older exporter can still send the automatic-send flag.
        val legacy = records.map {
            if (it.pk == COACH_HEALTH_POLICY) it.copy(payload = it.payload + (2 to SyncValue.Text(coach.encode())))
            else it
        }
        val restored = Store()
        val plan = restored.mapper.planRestore(legacy.asSequence())
        assertTrue(restored.values.isEmpty())
        assertEquals(setOf(CHAT_HEALTH_POLICY, COACH_HEALTH_POLICY, CHAT_INCLUDE_RECORDS), plan.changes.keys)
        assertEquals(mapOf(RestoreDecision.Insert to 3), plan.counts)
        restored.mapper.applyRestore(plan)
        assertEquals(chat, restored.read(HealthContextScope.Chat))
        assertEquals(coach.copy(reviewBeforeSend = true), restored.read(HealthContextScope.Coach))
        assertEquals(KvValue.B(true), restored.values[CHAT_INCLUDE_RECORDS])
        assertEquals(0, restored.mapper.planRestore(records.asSequence()).changeCount)
        val synced = Store()
        legacy.reversed().forEach { synced.mapper.apply(it) }
        assertEquals(restored.values, synced.values)
    }

    @Test fun legacySnapshotRevokesChatAndLeavesIndependentCoachChoiceAlone() = runBlocking {
        val legacy = Store(CHAT_INCLUDE_RECORDS to KvValue.B(false)).mapper.snapshotRecords(clock)
        assertEquals(listOf(CHAT_INCLUDE_RECORDS), legacy.map { it.pk })
        val restored = Store()
        restored.mapper.applyRestore(restored.mapper.planRestore(legacy.asSequence()))
        assertFalse(restored.read(HealthContextScope.Chat).includeHealthContext)
        assertFalse(restored.read(HealthContextScope.Coach).includeHealthContext)
        val existing = Store(
            CHAT_HEALTH_POLICY to KvValue.T(chat.encode()),
            COACH_HEALTH_POLICY to KvValue.T(coach.encode()),
        )
        existing.mapper.apply(legacy.single())
        assertEquals(chat.copy(includeHealthContext = false), existing.read(HealthContextScope.Chat))
        assertEquals(coach, existing.read(HealthContextScope.Coach))
        assertEquals(0, existing.mapper.planRestore(emptySequence()).changeCount)
    }

    @Test fun emptySelectionNeverEnablesLegacyChatAndRetainsTheSavedPolicy() = runBlocking {
        val empty = chat.copy(categories = emptySet())
        val records = Store(CHAT_HEALTH_POLICY to KvValue.T(empty.encode())).mapper.snapshotRecords(clock)
        val restored = Store()
        records.forEach { restored.mapper.apply(it) }
        assertEquals(KvValue.B(false), restored.values[CHAT_INCLUDE_RECORDS])
        assertEquals(empty, restored.read(HealthContextScope.Chat))
        assertTrue(restored.read(HealthContextScope.Chat).enabledCategories.isEmpty())
    }

    @Test fun damagedStoredPoliciesExportAsDisabledEvenIfTheOldSwitchIsOn() = runBlocking {
        val damaged = Store(
            CHAT_HEALTH_POLICY to KvValue.T("invalid"),
            COACH_HEALTH_POLICY to KvValue.T("invalid"),
            CHAT_INCLUDE_RECORDS to KvValue.B(true),
        )
        val restored = Store()
        val records = damaged.mapper.snapshotRecords(clock)
        restored.mapper.applyRestore(restored.mapper.planRestore(records.asSequence()))
        assertEquals(KvValue.B(false), restored.values[CHAT_INCLUDE_RECORDS])
        for (scope in HealthContextScope.entries) {
            val policy = restored.read(scope)
            assertFalse(policy.includeHealthContext)
            assertFalse(policy.includeIdentifiers)
            assertFalse(policy.includeNotes)
            assertTrue(policy.reviewBeforeSend)
        }
    }

    @Test fun invalidWireValuesAreSkippedAndTombstonesResetOnlyTheirScope() = runBlocking {
        val restored = Store(
            CHAT_HEALTH_POLICY to KvValue.T(chat.encode()),
            COACH_HEALTH_POLICY to KvValue.T(coach.encode()),
        )
        val original = restored.mapper.snapshotRecords(clock).single { it.pk == COACH_HEALTH_POLICY }
        val malformed = original.copy(payload = original.payload + (2 to SyncValue.Text("v9")))
        val invalid = restored.mapper.planRestore(sequenceOf(malformed))
        assertEquals(mapOf(RestoreDecision.SkipInvalid to 1), invalid.counts)
        restored.mapper.apply(malformed)
        assertEquals(coach, restored.read(HealthContextScope.Coach))
        restored.mapper.apply(original.copy(deletedAt = 1L, payload = emptyMap()))
        assertEquals(HealthContextPolicy.defaults(HealthContextScope.Coach), restored.read(HealthContextScope.Coach))
        assertEquals(chat, restored.read(HealthContextScope.Chat))
    }
}
