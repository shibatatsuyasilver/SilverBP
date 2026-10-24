package com.silverbp.android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-logic tests for the migration's integrity gate. The DB-touching parts
 * are exercised on-device by [DbCipherMigrationInstrumentedTest]; here we pin
 * the row-count comparison that decides whether the swap is allowed to happen,
 * the swap-recovery state machine behind [DbCipherMigration.reconcileSwapOnStartup],
 * and the SQLite header sniff that re-derives the encryption marker.
 */
class DbCipherMigrationTest {

    @Test fun identical_maps_match() {
        val m = mapOf("bp_reading" to 12L, "chat_message" to 3L)
        assertTrue(DbCipherMigration.rowCountsMatch(m, m.toMap()))
    }

    @Test fun differing_count_fails() {
        assertFalse(
            DbCipherMigration.rowCountsMatch(
                mapOf("bp_reading" to 12L),
                mapOf("bp_reading" to 11L),
            ),
        )
    }

    @Test fun missing_table_fails() {
        assertFalse(
            DbCipherMigration.rowCountsMatch(
                mapOf("bp_reading" to 1L, "medication" to 0L),
                mapOf("bp_reading" to 1L),
            ),
        )
    }

    @Test fun extra_table_fails() {
        assertFalse(
            DbCipherMigration.rowCountsMatch(
                mapOf("bp_reading" to 1L),
                mapOf("bp_reading" to 1L, "tombstone" to 0L),
            ),
        )
    }

    @Test fun empty_db_matches_empty() {
        assertTrue(DbCipherMigration.rowCountsMatch(emptyMap(), emptyMap()))
    }

    // ---- swap-recovery state machine (interrupted step-5 swap) ----------

    @Test fun both_files_surviving_rolls_back() {
        assertEquals(
            DbCipherMigration.SwapRecovery.ROLL_BACK,
            DbCipherMigration.swapRecoveryFor(mainExists = true, sideExists = true),
        )
    }

    @Test fun only_side_surviving_rolls_forward() {
        assertEquals(
            DbCipherMigration.SwapRecovery.ROLL_FORWARD,
            DbCipherMigration.swapRecoveryFor(mainExists = false, sideExists = true),
        )
    }

    @Test fun only_main_surviving_finalizes_marker() {
        assertEquals(
            DbCipherMigration.SwapRecovery.FINALIZE,
            DbCipherMigration.swapRecoveryFor(mainExists = true, sideExists = false),
        )
    }

    @Test fun nothing_surviving_restores_backup() {
        assertEquals(
            DbCipherMigration.SwapRecovery.RESTORE_BACKUP,
            DbCipherMigration.swapRecoveryFor(mainExists = false, sideExists = false),
        )
    }

    // ---- SQLite header sniff ---------------------------------------------

    private val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    @Test fun plaintext_magic_is_recognised() {
        assertTrue(DbCipherMigration.isPlaintextSqliteHeader(magic))
    }

    @Test fun magic_with_trailing_page_bytes_is_recognised() {
        assertTrue(DbCipherMigration.isPlaintextSqliteHeader(magic + byteArrayOf(0x10, 0x00)))
    }

    @Test fun ciphertext_salt_is_not_plaintext() {
        assertFalse(DbCipherMigration.isPlaintextSqliteHeader(ByteArray(16) { (it * 37).toByte() }))
    }

    @Test fun truncated_header_is_not_plaintext() {
        assertFalse(DbCipherMigration.isPlaintextSqliteHeader("SQLite".toByteArray(Charsets.US_ASCII)))
    }

    @Test fun looksEncrypted_false_for_missing_and_plaintext_files() {
        val f = File.createTempFile("silverbp", ".db")
        try {
            f.writeBytes(magic + ByteArray(100))
            assertFalse(DbCipherMigration.looksEncrypted(f))
        } finally {
            f.delete()
        }
        assertFalse("missing file is not ciphertext", DbCipherMigration.looksEncrypted(f))
    }

    @Test fun looksEncrypted_true_for_ciphertext_header_file() {
        val f = File.createTempFile("silverbp", ".db")
        try {
            f.writeBytes(ByteArray(116) { (it * 37).toByte() })
            assertTrue(DbCipherMigration.looksEncrypted(f))
        } finally {
            f.delete()
        }
    }

    @Test fun abandoned_staging_cleanup_preserves_live_database_and_wal() {
        val dir = java.nio.file.Files.createTempDirectory("db-migration").toFile()
        try {
            val main = File(dir, "silverbp.db").apply { writeText("live database") }
            val wal = File(dir, "silverbp.db-wal").apply { writeText("live wal") }
            val staging = listOf(".mig", ".mig-wal", ".mig-shm", ".mig-journal", ".bak", "-wal.bak")
                .map { File(main.path + it).apply { writeText("sensitive staging") } }
            DbCipherMigration.cleanupStagingFiles(main)
            assertTrue(staging.none { it.exists() })
            assertEquals("live database", main.readText())
            assertEquals("live wal", wal.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun interrupted_rollback_restores_backup_instead_of_finalizing_partial_main() = withMigrationFiles { main ->
        main.writeBytes(magic + byteArrayOf(1)) // copy died after writing a valid-looking header
        val original = magic + ByteArray(256) { 42 }
        File(main.path + ".bak").writeBytes(original)
        File(main.path + "-wal.bak").writeText("original wal")
        File(main.path + "-journal").writeText("stale journal")
        File(main.path + ".swap").writeBytes(byteArrayOf(1, 2))
        var encrypted: Boolean? = null

        DbCipherMigration.reconcileSwapFiles(main) { encrypted = it }

        assertTrue(original.contentEquals(main.readBytes()))
        assertEquals("original wal", File(main.path + "-wal").readText())
        assertFalse(File(main.path + "-journal").exists())
        assertEquals(false, encrypted)
        assertFalse(DbCipherMigration.hasPendingMigration(main))
    }

    @Test fun legacy_single_byte_swap_journal_recovers_all_file_states() {
        for ((hasMain, hasSide) in listOf(true to true, false to true, true to false, false to false)) {
            withMigrationFiles { main ->
                val original = magic + ByteArray(64) { 1 }
                val exported = magic + ByteArray(64) { 2 }
                if (hasMain) main.writeBytes(original)
                if (hasSide) File(main.path + ".mig").writeBytes(exported)
                File(main.path + ".bak").writeBytes(original)
                File(main.path + ".swap").writeBytes(byteArrayOf(1))

                DbCipherMigration.reconcileSwapFiles(main) { assertFalse(it) }

                val expected = if (!hasMain && hasSide) exported else original
                assertTrue(expected.contentEquals(main.readBytes()))
                assertFalse(DbCipherMigration.hasPendingMigration(main))
            }
        }
    }

    @Test fun interrupted_rollback_missing_backup_keeps_journal_and_refuses_partial_main() = withMigrationFiles { main ->
        main.writeBytes(magic)
        val journal = File(main.path + ".swap").apply { writeBytes(byteArrayOf(1, 2)) }
        assertThrows(IllegalStateException::class.java) {
            DbCipherMigration.reconcileSwapFiles(main) { error("Must not commit a partial database") }
        }
        assertTrue(journal.exists())
    }

    @Test fun failed_marker_commit_preserves_backup_and_retries_restore() = withMigrationFiles { main ->
        val original = ByteArray(256) { 42 }
        val backup = File(main.path + ".bak").apply { writeBytes(original) }
        File(main.path + ".swap").writeBytes(byteArrayOf(1, 2))
        assertThrows(IllegalStateException::class.java) {
            DbCipherMigration.reconcileSwapFiles(main) { error("Persistence failed") }
        }
        assertTrue(backup.exists())
        assertEquals(2, File(main.path + ".swap").readBytes().last().toInt())
        main.writeText("another partial copy")

        DbCipherMigration.reconcileSwapFiles(main) { assertTrue(it) }
        assertTrue(original.contentEquals(main.readBytes()))
        assertFalse(DbCipherMigration.hasPendingMigration(main))
    }

    @Test fun rollback_marker_failure_preserves_export_until_retry_commits() = withMigrationFiles { main ->
        main.writeBytes(magic + ByteArray(64))
        val export = File(main.path + ".mig").apply { writeBytes(ByteArray(128) { 42 }) }
        File(main.path + ".swap").writeBytes(byteArrayOf(1))
        assertThrows(IllegalStateException::class.java) {
            DbCipherMigration.reconcileSwapFiles(main) { error("Persistence failed") }
        }
        assertTrue(export.exists())
        assertTrue(File(main.path + ".swap").exists())

        DbCipherMigration.reconcileSwapFiles(main) { assertFalse(it) }
        assertFalse(DbCipherMigration.hasPendingMigration(main))
        assertFalse(DbCipherMigration.looksEncrypted(main))
    }

    @Test fun committed_restore_with_partly_removed_backups_finishes_cleanup() = withMigrationFiles { main ->
        val original = magic + ByteArray(64)
        main.writeBytes(original)
        File(main.path + ".swap").writeBytes(byteArrayOf(1, 2, 3))
        File(main.path + "-wal.bak").writeText("remaining backup")

        DbCipherMigration.reconcileSwapFiles(main) { assertFalse(it) }

        assertTrue(original.contentEquals(main.readBytes()))
        assertFalse(DbCipherMigration.hasPendingMigration(main))
    }

    @Test fun missing_main_with_orphan_backup_is_not_treated_as_fresh_install() = withMigrationFiles { main ->
        val backup = File(main.path + ".bak").apply { writeBytes(magic + ByteArray(64)) }
        assertTrue(DbCipherMigration.hasPendingMigration(main))
        assertThrows(IllegalStateException::class.java) {
            DbCipherMigration.reconcileSwapFiles(main) { error("Must not open a fresh database") }
        }
        assertTrue(backup.exists())
        assertFalse(main.exists())
    }

    @Test fun empty_or_unknown_journal_does_not_discard_recovery_files() = withMigrationFiles { main ->
        main.writeBytes(magic + ByteArray(64))
        val backup = File(main.path + ".bak").apply { writeBytes(main.readBytes()) }
        val journal = File(main.path + ".swap")
        for (bytes in listOf(byteArrayOf(), byteArrayOf(1, 4))) {
            journal.writeBytes(bytes)
            assertThrows(IllegalStateException::class.java) {
                DbCipherMigration.reconcileSwapFiles(main) { error("Must not accept invalid journal") }
            }
            assertTrue(backup.exists())
            assertTrue(journal.exists())
        }
    }

    private fun withMigrationFiles(block: (File) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("db-migration-recovery").toFile()
        try {
            block(File(dir, "silverbp.db"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
