package com.silverbp.android.sync.pairing

import android.content.SharedPreferences
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.SecureRandom

/**
 * Tests the storage logic of [EncryptedPairingKeyStore] without requiring
 * Android Context or Keystore — we drop in a fake SharedPreferences so
 * pure-JVM JUnit can exercise the codec/persistence layer. The actual
 * EncryptedSharedPreferences integration is exercised on real devices.
 */
class EncryptedPairingKeyStoreTest {

    @Test
    fun store_and_retrieve_root_key_roundtrips() {
        val store = EncryptedPairingKeyStore(FakePrefs())
        val key = ByteArray(32) { 0xAA.toByte() }
        store.storeRootKey(key, "device-a")
        assertArrayEquals(key, store.rootKey("device-a"))
    }

    @Test
    fun overwrite_same_device_upserts() {
        val store = EncryptedPairingKeyStore(FakePrefs())
        store.storeRootKey(ByteArray(32) { 0x01 }, "device-a")
        store.storeRootKey(ByteArray(32) { 0x02 }, "device-a")
        assertArrayEquals(ByteArray(32) { 0x02 }, store.rootKey("device-a"))
    }

    @Test
    fun forget_device_removes_key() {
        val store = EncryptedPairingKeyStore(FakePrefs())
        store.storeRootKey(ByteArray(32) { 0xAA.toByte() }, "device-a")
        store.forget("device-a")
        assertNull(store.rootKey("device-a"))
    }

    @Test
    fun rejects_root_key_too_small() {
        val store = EncryptedPairingKeyStore(FakePrefs())
        assertThrows(IllegalArgumentException::class.java) {
            store.storeRootKey(ByteArray(8), "x")
        }
    }

    @Test
    fun nodeId_is_stable_across_calls() {
        val prefs = FakePrefs()
        val first = EncryptedPairingKeyStore(prefs).loadOrCreateNodeId()
        val second = EncryptedPairingKeyStore(prefs).loadOrCreateNodeId()
        assertEquals(
            "nodeId must persist across instances; otherwise HLCs from " +
                "different sessions could clash",
            first,
            second,
        )
        assertNotEquals(0L, first)
    }

    @Test
    fun static_keypair_is_stable_across_calls_and_32_bytes_each() {
        val prefs = FakePrefs()
        val first = EncryptedPairingKeyStore(prefs).loadOrCreateStaticKey()
        val second = EncryptedPairingKeyStore(prefs).loadOrCreateStaticKey()
        assertEquals(32, first.first.size)
        assertEquals(32, first.second.size)
        assertArrayEquals(first.first, second.first)
        assertArrayEquals(first.second, second.second)
    }

    @Test
    fun new_install_picks_a_different_nodeId_with_overwhelming_probability() {
        val a = EncryptedPairingKeyStore(FakePrefs(), random = SecureRandom()).loadOrCreateNodeId()
        val b = EncryptedPairingKeyStore(FakePrefs(), random = SecureRandom()).loadOrCreateNodeId()
        assertNotEquals(a, b)
    }

    @Test fun reserved_accounts_cannot_be_used_as_peer_ids() {
        val store = EncryptedPairingKeyStore(FakePrefs())
        val before = store.loadOrCreateStaticKey()
        for (id in listOf(PairingKeyStore.ACCOUNT_STATIC_PRIV, PairingKeyStore.ACCOUNT_STATIC_PUB,
            PairingKeyStore.ACCOUNT_NODE_ID, "__peer.victim", "a\n", "a".repeat(129))) {
            assertThrows(IllegalArgumentException::class.java) { store.storeRootKey(ByteArray(32), id) }
            assertThrows(IllegalArgumentException::class.java) { store.rootKey(id) }
            assertThrows(IllegalArgumentException::class.java) { store.forget(id) }
        }
        assertArrayEquals(before.first, store.loadOrCreateStaticKey().first)
    }

    @Test fun legacy_peer_keys_are_read_and_migrate_without_touching_identity() {
        val prefs = FakePrefs()
        val key = ByteArray(32) { 7 }
        prefs.edit().putString("peer", java.util.Base64.getEncoder().encodeToString(key)).commit()
        val store = EncryptedPairingKeyStore(prefs)
        assertArrayEquals(key, store.rootKey("peer"))
        store.storeRootKey(key, "peer")
        assertNull(prefs.getString("peer", null))
        assertArrayEquals(key, store.rootKey("peer"))
    }

    @Test fun corrupt_static_identity_is_not_silently_rotated() {
        val prefs = FakePrefs()
        prefs.edit().putString(PairingKeyStore.ACCOUNT_STATIC_PRIV, "AA==").commit()
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(prefs).loadOrCreateStaticKey() }
    }

    @Test fun failed_static_identity_commit_cannot_be_bypassed_through_cached_preferences() {
        val prefs = FakePrefs().apply { commitSucceeds = false }
        val store = EncryptedPairingKeyStore(prefs)
        assertThrows(IllegalStateException::class.java) { store.loadOrCreateStaticKey() }
        val cachedPrivate = prefs.getString(PairingKeyStore.ACCOUNT_STATIC_PRIV, null)
        assertNull(prefs.durableString(PairingKeyStore.ACCOUNT_STATIC_PRIV))
        val otherWrapper = object : SharedPreferences by prefs {}
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(otherWrapper).loadOrCreateStaticKey() }
        prefs.commitSucceeds = true
        val persisted = EncryptedPairingKeyStore(prefs).loadOrCreateStaticKey()
        assertEquals(cachedPrivate, java.util.Base64.getEncoder().encodeToString(persisted.first))
        assertEquals(cachedPrivate, prefs.durableString(PairingKeyStore.ACCOUNT_STATIC_PRIV))
    }

    @Test fun failed_node_identity_commit_cannot_be_bypassed_through_cached_preferences() {
        val prefs = FakePrefs().apply { commitSucceeds = false }
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(prefs).loadOrCreateNodeId() }
        val cached = prefs.getString(PairingKeyStore.ACCOUNT_NODE_ID, null)
        assertNull(prefs.durableString(PairingKeyStore.ACCOUNT_NODE_ID))
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(prefs).loadOrCreateNodeId() }
        prefs.commitSucceeds = true
        val first = EncryptedPairingKeyStore(prefs).loadOrCreateNodeId()
        assertEquals(first, EncryptedPairingKeyStore(prefs).loadOrCreateNodeId())
        assertEquals(cached, prefs.getString(PairingKeyStore.ACCOUNT_NODE_ID, null))
        assertEquals(cached, prefs.durableString(PairingKeyStore.ACCOUNT_NODE_ID))
    }

    @Test fun failed_peer_commit_is_not_trusted_until_durable_retry() {
        val prefs = FakePrefs().apply { commitSucceeds = false }
        val key = ByteArray(32) { 7 }
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(prefs).storeRootKey(key, "peer") }
        assertNull(prefs.durableString("__peer.peer"))
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(prefs).rootKey("peer") }
        prefs.commitSucceeds = true
        assertArrayEquals(key, EncryptedPairingKeyStore(prefs).rootKey("peer"))
        assertEquals(java.util.Base64.getEncoder().encodeToString(key), prefs.durableString("__peer.peer"))
    }

    @Test fun failed_forget_is_retried_before_cached_identity_can_be_used() {
        val prefs = FakePrefs()
        val store = EncryptedPairingKeyStore(prefs)
        store.storeRootKey(ByteArray(32) { 7 }, "peer")
        prefs.commitSucceeds = false
        assertThrows(IllegalStateException::class.java) { store.forget("peer") }
        assertNotEquals(null, prefs.durableString("__peer.peer"))
        assertThrows(IllegalStateException::class.java) { EncryptedPairingKeyStore(prefs).rootKey("peer") }
        prefs.commitSucceeds = true
        assertNull(EncryptedPairingKeyStore(prefs).rootKey("peer"))
        assertNull(prefs.durableString("__peer.peer"))
    }

    @Test fun normal_identity_reads_do_not_commit_again() {
        val prefs = FakePrefs()
        val store = EncryptedPairingKeyStore(prefs)
        store.loadOrCreateNodeId()
        store.loadOrCreateStaticKey()
        store.storeRootKey(ByteArray(32) { 7 }, "peer")
        val writes = prefs.commitCount
        repeat(3) {
            val other = EncryptedPairingKeyStore(prefs)
            other.loadOrCreateNodeId()
            other.loadOrCreateStaticKey()
            other.rootKey("peer")
        }
        assertEquals(writes, prefs.commitCount)
    }

    // ---- in-memory SharedPreferences fake ----

    private class FakePrefs : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        private val durableData = mutableMapOf<String, Any?>()
        var commitSucceeds = true
        var commitCount = 0
        fun durableString(key: String): String? = durableData[key] as? String
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String, defValue: String?): String? =
            data[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST")
            (data[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(data) {
            commitCount++
            if (commitSucceeds) { durableData.clear(); durableData.putAll(data) }
            commitSucceeds
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class FakeEditor(private val data: MutableMap<String, Any?>, private val commitResult: () -> Boolean) : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = apply { data[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { data[key] = values }
            override fun putInt(key: String, value: Int) = apply { data[key] = value }
            override fun putLong(key: String, value: Long) = apply { data[key] = value }
            override fun putFloat(key: String, value: Float) = apply { data[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { data[key] = value }
            override fun remove(key: String) = apply { data.remove(key) }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean = commitResult()
            override fun apply() {}
        }
    }
}
