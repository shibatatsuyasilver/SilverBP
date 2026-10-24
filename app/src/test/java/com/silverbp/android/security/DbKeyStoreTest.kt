package com.silverbp.android.security

import android.content.SharedPreferences
import android.content.ContextWrapper
import java.io.File
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class DbKeyStoreTest {
    @Test fun `failed persistence prevents encryption from receiving an unpersisted key`() {
        val failedPrefs = FakePrefs(false)
        assertThrows(IllegalStateException::class.java) { DbKeyStore(failedPrefs).getOrCreatePassphrase() }
        // Android updates its in-memory map even on a disk write failure.
        assertThrows(IllegalStateException::class.java) { DbKeyStore(failedPrefs).getOrCreatePassphrase() }
        assertThrows(IllegalStateException::class.java) { DbKeyStore(FakePrefs(false)).setDbEncrypted(true) }
    }

    @Test fun `existing ciphertext never receives a new key if its key is missing`() {
        val prefs = FakePrefs()
        assertThrows(IllegalStateException::class.java) { DbKeyStore(prefs).requirePassphrase() }
        assertFalse(prefs.contains(DbKeyStore.KEY_PASSPHRASE))
    }

    @Test fun `encrypted swap with missing key preserves its recovery backup`() {
        val directory = java.nio.file.Files.createTempDirectory("missing-db-key").toFile()
        try {
            val main = File(directory, "silverbp.db").apply { writeBytes(ByteArray(128) { 42 }) }
            val backup = File(main.path + ".bak").apply {
                writeBytes("SQLite format 3\u0000".toByteArray() + ByteArray(128))
            }
            val journal = File(main.path + ".swap").apply { writeBytes(byteArrayOf(1)) }
            val context = object : ContextWrapper(null) {
                override fun getDatabasePath(name: String): File = main
            }
            val prefs = FakePrefs()
            assertThrows(IllegalStateException::class.java) {
                DbCipherMigration.reconcileSwapOnStartup(context, DbKeyStore(prefs))
            }
            assertTrue(backup.exists())
            assertTrue(journal.exists())
            assertFalse(prefs.contains(DbKeyStore.KEY_PASSPHRASE))
            assertFalse(DbKeyStore(prefs).isDbEncrypted())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun `interrupted decrypt with missing key preserves the plaintext export`() {
        val directory = java.nio.file.Files.createTempDirectory("missing-decrypt-key").toFile()
        try {
            val main = File(directory, "silverbp.db").apply { writeBytes(ByteArray(128) { 42 }) }
            File(main.path + ".bak").writeBytes(main.readBytes())
            val export = File(main.path + ".mig").apply {
                writeBytes("SQLite format 3\u0000".toByteArray() + ByteArray(128))
            }
            val journal = File(main.path + ".swap").apply { writeBytes(byteArrayOf(1)) }
            val context = object : ContextWrapper(null) {
                override fun getDatabasePath(name: String): File = main
            }
            assertThrows(IllegalStateException::class.java) {
                DbCipherMigration.reconcileSwapOnStartup(context, DbKeyStore(FakePrefs()))
            }
            assertTrue(export.exists())
            assertTrue(journal.exists())
            assertFalse(DbCipherMigration.looksEncrypted(export))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun `corrupt keys are rejected without replacement`() {
        val prefs = FakePrefs()
        prefs.edit().putString(DbKeyStore.KEY_PASSPHRASE, "c2hvcnQ=").commit()
        assertThrows(IllegalArgumentException::class.java) { DbKeyStore(prefs).getOrCreatePassphrase() }
        assertEquals("c2hvcnQ=", prefs.getString(DbKeyStore.KEY_PASSPHRASE, null))
    }

    @Test fun `concurrent store instances use one stable key`() {
        val prefs = FakePrefs()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (1..32).map { pool.submit<String> { DbKeyStore(prefs).getOrCreatePassphrase() } }
            assertEquals(1, futures.map { it.get() }.toSet().size)
            assertEquals(32, java.util.Base64.getDecoder().decode(DbKeyStore(prefs).requirePassphrase()).size)
        } finally { pool.shutdownNow() }
    }

    private class FakePrefs(private val commitOk: Boolean = true) : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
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
        override fun edit(): SharedPreferences.Editor = FakeEditor(data, commitOk)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class FakeEditor(private val data: MutableMap<String, Any?>, private val commitOk: Boolean) : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = apply { data[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { data[key] = values }
            override fun putInt(key: String, value: Int) = apply { data[key] = value }
            override fun putLong(key: String, value: Long) = apply { data[key] = value }
            override fun putFloat(key: String, value: Float) = apply { data[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { data[key] = value }
            override fun remove(key: String) = apply { data.remove(key) }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean = commitOk
            override fun apply() {}
        }
    }
}
