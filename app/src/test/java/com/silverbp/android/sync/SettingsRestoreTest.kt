package com.silverbp.android.sync

import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.settings.KvValue
import com.silverbp.android.settings.PortableSettingsPolicy
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRestoreTest {
    private fun record(key: String, tag: Long, value: SyncValue, time: Long = 1) =
        SyncRecord(
            SyncEntityType.SETTINGS_KV, key, Hlc.of(time, 0, 1), null,
            mapOf(1 to SyncValue.Int64(tag), 2 to value),
        )

    private fun delete(key: String) =
        SyncRecord(SyncEntityType.SETTINGS_KV, key, Hlc.of(2, 0, 1), 2, emptyMap())

    @Test fun previewReadsOnlyAndOneBatchAppliesOnlyChangedPortableValues() = runBlocking {
        val local = mutableMapOf<String, KvValue>(
            "app_theme_mode" to KvValue.T("dark"),
            "enable_coach" to KvValue.B(false),
            "max_num_tokens" to KvValue.I(8192),
        )
        var edits = 0
        val mapper = SettingsKvSyncMapper({ local.toMap() }) { changes, expected ->
            edits++
            assertEquals(PortableSettingsPolicy.fingerprint(local.filterKeys { it in changes }), expected)
            for ((key, value) in changes) {
                if (value != null) local[key] = value else local.remove(key)
            }
        }
        val records = sequenceOf(
            record("app_theme_mode", 4, SyncValue.Text("light")),
            record("user_nickname", 4, SyncValue.Text("  hello  ")),
            record("max_num_tokens", 1, SyncValue.Int64(9000)),
            delete("enable_coach"),
            delete("google_account_id"),
            record("app_lock_enabled", 0, SyncValue.Bool(true)),
        )
        val plan = mapper.planRestore(records)
        assertEquals(0, edits)
        assertEquals(3, plan.changeCount)
        assertEquals(
            mapOf(
                RestoreDecision.Insert to 1,
                RestoreDecision.Update to 1,
                RestoreDecision.Delete to 1,
                RestoreDecision.Duplicate to 1,
                RestoreDecision.SkipUnsupported to 2,
            ),
            plan.counts,
        )
        mapper.applyRestore(plan)
        assertEquals(1, edits)
        assertEquals(
            mapOf(
                "app_theme_mode" to KvValue.T("light"),
                "max_num_tokens" to KvValue.I(8192),
                "user_nickname" to KvValue.T("hello"),
            ),
            local,
        )
        val repeated = mapper.planRestore(records)
        assertNotEquals(plan.localFingerprint, repeated.localFingerprint)
        assertEquals(0, repeated.changeCount)
        assertEquals(4, repeated.counts[RestoreDecision.Duplicate])
        mapper.applyRestore(repeated)
        assertEquals(1, edits)
    }

    @Test fun rejectsWrongTypesInvalidOptionsAndNumericOverflowBeforeAnyEdit() = runBlocking {
        val mapper = SettingsKvSyncMapper({ emptyMap() }) { _, _ -> error("No writes expected") }
        val plan = mapper.planRestore(sequenceOf(
            record("target_sleep_hours", 3, SyncValue.Double(Double.NaN)),
            record("target_sleep_hours", 3, SyncValue.Double(Double.MAX_VALUE)),
            record("weight_unit", 4, SyncValue.Text("invalid")),
            record("max_num_tokens", 1, SyncValue.Int64(Long.MAX_VALUE)),
            record("app_theme_mode", 0, SyncValue.Bool(true)),
            record("enable_coach", 1L shl 32, SyncValue.Bool(false)),
            record("daily_step_goal", 2, SyncValue.Int64(4000)),
        ))
        assertTrue(plan.changes.isEmpty())
        assertEquals(mapOf(RestoreDecision.SkipInvalid to 7), plan.counts)
        mapper.applyRestore(plan)
    }

    @Test fun preserveConsentAndOnboardingEvenWithLegacyDeletes() = runBlocking {
        val local = mapOf(
            "did_onboard" to KvValue.B(true),
            "skipped_google_link" to KvValue.B(true),
        )
        val mapper = SettingsKvSyncMapper({ local }) { _, _ -> error("No writes expected") }
        val plan = mapper.planRestore(sequenceOf(
            record("accepted_policy_version", 1, SyncValue.Int64(100)),
            record("did_onboard", 0, SyncValue.Bool(true)),
            delete("skipped_google_link"),
        ))
        assertEquals(mapOf(RestoreDecision.SkipUnsupported to 2, RestoreDecision.Duplicate to 1), plan.counts)
        assertTrue(plan.changes.isEmpty())
        mapper.applyRestore(plan)
    }

    @Test fun localFingerprintIsOrderIndependentAndRetryProtectsOnlyAffectedKeys() = runBlocking {
        val local = linkedMapOf<String, KvValue>(
            "app_theme_mode" to KvValue.T("dark"), "enable_coach" to KvValue.B(false),
        )
        val mapper = SettingsKvSyncMapper({ local }) { _, _ -> error("No writes expected") }
        val records = sequenceOf(record("app_theme_mode", 4, SyncValue.Text("light")))
        val initial = mapper.planRestore(records)
        assertEquals(initial.localFingerprint, PortableSettingsPolicy.fingerprint(local.toSortedMap(reverseOrder())))
        local["enable_coach"] = KvValue.B(true)
        val unrelatedEdit = mapper.planRestore(records)
        assertNotEquals(initial.localFingerprint, unrelatedEdit.localFingerprint)
        assertEquals(initial.expectedFingerprint, unrelatedEdit.expectedFingerprint)
        local["app_theme_mode"] = KvValue.T("system")
        assertNotEquals(initial.expectedFingerprint, mapper.planRestore(records).expectedFingerprint)
    }

    @Test fun repeatedKeysKeepOneValueAndCountEveryBlockOnce() = runBlocking {
        val mapper = SettingsKvSyncMapper({ emptyMap() }) { _, _ -> error("No writes expected") }
        val records = (100_000L downTo 1L).asSequence().map {
            record("enable_coach", 0, SyncValue.Bool(it == 100_000L), time = it)
        }
        val plan = mapper.planRestore(records)
        assertEquals(mapOf("enable_coach" to KvValue.B(true)), plan.changes)
        assertEquals(mapOf(RestoreDecision.Insert to 1, RestoreDecision.Duplicate to 99_999), plan.counts)
    }
}
