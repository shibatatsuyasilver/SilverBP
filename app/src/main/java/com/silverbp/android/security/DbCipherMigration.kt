package com.silverbp.android.security

import android.content.Context
import android.util.Log
import com.silverbp.android.core.db.SilverBpDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream

private const val TAG = "DbCipherMigration"

/** Swap journal next to the db — exists only while step 5 is in flight. */
private const val SWAP_JOURNAL_SUFFIX = ".swap"
private const val PHASE_SWAP = 1
private const val PHASE_RESTORE = 2
private const val PHASE_FINALIZE = 3

/**
 * One-shot, reversible migration of the Room database between plaintext and
 * SQLCipher-encrypted, for the opt-in app-lock + at-rest encryption feature.
 *
 * This is the highest-risk code in the feature (health data, irreversible if
 * botched), so every path is defensive — see notes/biometric-app-lock-plan.md
 * §3. Discipline, identical for [encrypt] and [decrypt]:
 *
 *   1. Reject new DB work, drain transactions/cursors, then close Room via
 *      [SilverBpDatabase.resetForMigration]; hold the gate through recovery/swap.
 *   2. Snapshot the live db + `-wal`/`-shm` to `*.bak`.
 *   3. `sqlcipher_export` source → a fresh side file, copying `user_version`
 *      so Room does not think a schema migration / destructive recreate is due.
 *   4. Verify the side file: opens, `PRAGMA quick_check` = ok, `user_version`
 *      preserved, and per-table row counts equal the source.
 *   5. Only then journal + swap: land a `*.swap` journal (fsynced), delete
 *      sidecars + the original, rename the side file in, flip the keystore
 *      marker with a synchronous commit, then delete the journal and `*.bak`.
 *   6. Any failure → restore from `*.bak`, leave the marker false, no data loss.
 *
 * Process death at ANY point inside step 5 is repaired before Room's next
 * open by [reconcileSwapOnStartup] — see its KDoc for the recovery state
 * machine.
 *
 * SQLCipher KDF input is the Base64 passphrase string from [DbKeyStore]
 * (SQL-safe, identical bytes to what `SupportOpenHelperFactory` receives).
 *
 * Runs blocking I/O — callers must invoke off the main thread.
 */
object DbCipherMigration {

    sealed interface Outcome {
        /** DB is now in the requested state; keystore marker updated. */
        data object Success : Outcome
        /**
         * Migration aborted. [restored] is true when the original DB was put
         * back intact (the normal failure case — no data loss, still
         * plaintext/encrypted as before). [restored] = false is the rare
         * worst case where even rollback failed; the `*.bak` files are kept.
         */
        data class Failed(val reason: String, val restored: Boolean) : Outcome
    }

    /** Plaintext `silverbp.db` → SQLCipher-encrypted. */
    fun encrypt(context: Context, keyStore: DbKeyStore): Outcome =
        transform(context, keyStore, toEncrypted = true)

    /** SQLCipher-encrypted `silverbp.db` → plaintext; retain its wrapped key for crash recovery. */
    fun decrypt(context: Context, keyStore: DbKeyStore): Outcome =
        transform(context, keyStore, toEncrypted = false)

    /**
     * Startup repair for a swap interrupted by process death. Called from
     * [SilverBpDatabase] before Room first opens the file; the normal path is
     * a single `File.exists()` on the journal and out.
     *
     * The journal (`silverbp.db.swap`) lands (fsynced) before step 5 touches
     * anything and is deleted only after the marker commit, so its presence
     * means "swap in flight". Its last byte records swap, restore, or cleanup;
     * during swap the surviving files decide the repair ([swapRecoveryFor]).
     * The target marker is re-derived from the file's header ([looksEncrypted]):
     *
     *   main ✓ side ✓ → killed before the original was deleted; original is
     *                   intact → [SwapRecovery.ROLL_BACK] (drop the side file).
     *   main ✗ side ✓ → killed between delete and rename; the side file was
     *                   already verified in step 4 → [SwapRecovery.ROLL_FORWARD]
     *                   (rename it into place).
     *   main ✓ side ✗ → killed before the marker landed →
     *                   [SwapRecovery.FINALIZE] (re-commit the marker only).
     *   main ✗ side ✗ → unreachable in step 5; defensive →
     *                   [SwapRecovery.RESTORE_BACKUP] from `*.bak`.
     *
     * Every branch ends by committing the marker to match the file itself and
     * only THEN deleting the journal + `*.bak` files; if the repair fails they
     * are all kept for the next launch. The wrapped passphrase remains available
     * for recovery after decrypt; it is ignored while the marker is false.
     */
    fun reconcileSwapOnStartup(context: Context, keyStore: DbKeyStore) {
        val main = context.getDatabasePath(SilverBpDatabase.DB_NAME)
        reconcileSwapFiles(main) { encrypted ->
            if (encrypted) keyStore.requirePassphrase()
            keyStore.setDbEncrypted(encrypted)
        }
    }

    internal fun reconcileSwapFiles(main: File, persistEncrypted: (Boolean) -> Unit) {
        val swapJournal = File(main.path + SWAP_JOURNAL_SUFFIX)
        if (!swapJournal.exists()) {
            // Death before journalling leaves the original intact but can leave
            // a decrypted export or plaintext snapshot behind indefinitely.
            check(main.exists() || !hasPendingMigration(main)) { "Database recovery journal is missing" }
            if (main.exists()) cleanupStagingFiles(main)
            return
        }

        val side = File(main.path + ".mig")
        val recovery = when (readSwapPhase(swapJournal)) {
            PHASE_RESTORE -> SwapRecovery.RESTORE_BACKUP
            PHASE_FINALIZE -> {
                check(main.exists()) { "Committed database is missing" }
                SwapRecovery.FINALIZE
            }
            else -> swapRecoveryFor(mainExists = main.exists(), sideExists = side.exists())
        }
        Log.w(TAG, "interrupted swap detected — repairing via $recovery")
        when (recovery) {
            // Keep the verified export until the original's key and marker
            // are usable; it may be the only readable copy if a key is lost.
            SwapRecovery.ROLL_BACK -> Unit
            SwapRecovery.ROLL_FORWARD ->
                if (!side.renameTo(main)) {
                    error("Database recovery rename failed")
                }
            SwapRecovery.FINALIZE -> Unit
            SwapRecovery.RESTORE_BACKUP -> {
                // A partial copy must never be mistaken for a completed swap
                // on the next launch, even if the destination file now exists.
                writeSwapJournal(swapJournal, PHASE_RESTORE, append = true)
                restoreBackup(main)
            }
        }
        persistEncrypted(looksEncrypted(main))
        // Cleanup may delete only some backups before failing. Record that the
        // live database is complete before any backup can be removed.
        writeSwapJournal(swapJournal, PHASE_FINALIZE, append = true)
        cleanupStagingFiles(main)
        check(swapJournal.delete()) { "Cannot remove database recovery journal" }
    }

    /** Repair action for an interrupted swap. See [reconcileSwapOnStartup]. */
    enum class SwapRecovery { ROLL_BACK, ROLL_FORWARD, FINALIZE, RESTORE_BACKUP }

    /**
     * Pure, unit-testable core of [reconcileSwapOnStartup]: which repair
     * applies given which step-5 files survived the crash.
     */
    fun swapRecoveryFor(mainExists: Boolean, sideExists: Boolean): SwapRecovery = when {
        mainExists && sideExists -> SwapRecovery.ROLL_BACK
        sideExists -> SwapRecovery.ROLL_FORWARD
        mainExists -> SwapRecovery.FINALIZE
        else -> SwapRecovery.RESTORE_BACKUP
    }

    /**
     * True when [file] holds SQLCipher ciphertext: it exists with content but
     * its header is not the plaintext SQLite magic. Missing/short files are
     * "not encrypted" — plain SQLite may create or reject them safely; an
     * unreadable file is treated as encrypted (fail safe — never plain-open
     * what might be ciphertext). The file itself is the most robust signal of
     * the at-rest state (survives a broken Keystore or a lost marker), so both
     * reconciliation and the [SilverBpDatabase] keystore-failure fallback
     * decide from it.
     */
    fun looksEncrypted(file: File): Boolean {
        if (!file.exists() || file.length() < SQLITE_MAGIC.size) return false
        val header = ByteArray(SQLITE_MAGIC.size)
        runCatching {
            file.inputStream().use { DataInputStream(it).readFully(header) }
        }.getOrElse { return true }
        return !isPlaintextSqliteHeader(header)
    }

    /** Pure, unit-testable: header starts with the 16-byte `SQLite format 3\0` plaintext magic. */
    fun isPlaintextSqliteHeader(header: ByteArray): Boolean =
        header.size >= SQLITE_MAGIC.size &&
            header.copyOf(SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)

    /**
     * Pure, unit-testable core of step 4: the migration succeeds only if the
     * exported copy has exactly the same tables with exactly the same row
     * counts as the source.
     */
    fun rowCountsMatch(before: Map<String, Long>, after: Map<String, Long>): Boolean =
        before.keys == after.keys && before.all { (t, n) -> after[t] == n }

    private fun transform(
        context: Context,
        keyStore: DbKeyStore,
        toEncrypted: Boolean,
    ): Outcome = try {
        SilverBpDatabase.resetForMigration {
            transformLocked(context, keyStore, toEncrypted)
        }
    } catch (_: Exception) {
        // An unsafe drain/close must never reach file replacement or be reported
        // as a successful rollback. Keep recovery files and fail closed.
        Outcome.Failed("Database migration could not complete safely", restored = false)
    }

    private fun transformLocked(
        context: Context,
        keyStore: DbKeyStore,
        toEncrypted: Boolean,
    ): Outcome {
        try {
            reconcileSwapOnStartup(context, keyStore)
        } catch (_: Exception) {
            return Outcome.Failed("Database recovery is incomplete", restored = false)
        }
        // Guard against a no-op / wrong-direction call corrupting state.
        if (keyStore.isDbEncrypted() == toEncrypted) {
            return Outcome.Success
        }

        val main = context.getDatabasePath(SilverBpDatabase.DB_NAME)
        val sidecars = sidecarFiles(main)
        val side = File(main.path + ".mig")          // export target
        val swapJournal = File(main.path + SWAP_JOURNAL_SUFFIX)
        val backups = (listOf(main) + sidecars).map { it to File(it.path + ".bak") }

        // Fresh-install opt-in: no data yet. Just flip the marker; Room will
        // create the file already encrypted (or plaintext) on next open.
        if (!main.exists()) {
            if (toEncrypted) keyStore.getOrCreatePassphrase()
            keyStore.setDbEncrypted(toEncrypted)
            return Outcome.Success
        }

        System.loadLibrary("sqlcipher")
        side.delete()
        swapJournal.delete()    // defensive — startup reconciliation consumes it

        // ---- 2. snapshot ------------------------------------------------
        try {
            backups.forEach { (src, bak) -> if (src.exists()) copyDatabaseFile(src, bak) }
        } catch (e: Exception) {
            Log.e(TAG, "snapshot failed")
            backups.forEach { (_, bak) -> bak.delete() }
            return Outcome.Failed("Database snapshot failed", restored = true)
        }

        var committed = false
        try {
            // ---- 3. export source → side file ---------------------------
            val srcPass = if (toEncrypted) "" else keyStore.requirePassphrase()
            val dstPass = if (toEncrypted) keyStore.getOrCreatePassphrase() else ""

            val (before, userVersion) = openDb(main.path, srcPass) { db ->
                db.rawExecSQL("PRAGMA wal_checkpoint(TRUNCATE);")
                val v = db.version
                val counts = tableRowCounts(db)
                db.rawExecSQL("ATTACH DATABASE '${sqlLit(side.path)}' AS mig KEY '${sqlLit(dstPass)}';")
                db.query("SELECT sqlcipher_export('mig');").use { it.moveToFirst() }
                db.rawExecSQL("PRAGMA mig.user_version = $v;")
                db.rawExecSQL("DETACH DATABASE mig;")
                counts to v
            }

            // ---- 4. verify the side file --------------------------------
            openDb(side.path, dstPass) { db ->
                val check = db.query("PRAGMA quick_check;").use { c ->
                    if (c.moveToFirst()) c.getString(0) else "no-result"
                }
                require(check == "ok") { "quick_check=$check" }
                require(db.version == userVersion) { "user_version drift ${db.version}!=$userVersion" }
                val after = tableRowCounts(db)
                require(rowCountsMatch(before, after)) {
                    "row-count mismatch before=$before after=$after"
                }
            }

            // ---- 5. journal + swap --------------------------------------
            // The journal lands (fsynced) before anything destructive, so a
            // process death at ANY later point is repaired on the next launch
            // by [reconcileSwapOnStartup] — see its KDoc for the state machine.
            writeSwapJournal(swapJournal, PHASE_SWAP)
            sidecars.forEach { check(!it.exists() || it.delete()) { "Cannot remove database sidecar" } }
            if (!main.delete()) error("could not delete original db")
            if (!side.renameTo(main)) error("could not move encrypted db into place")

            keyStore.setDbEncrypted(toEncrypted)        // synchronous commit inside
            committed = true
            writeSwapJournal(swapJournal, PHASE_FINALIZE, append = true)
            // Retain the unused wrapped key after decrypt: rollback/recovery must
            // never lose the only key for the original encrypted snapshot.
            cleanupStagingFiles(main)
            check(swapJournal.delete()) { "Cannot remove database recovery journal" }
            Log.i(TAG, "migration ok toEncrypted=$toEncrypted tables=${before.size}")
            return Outcome.Success
        } catch (e: Exception) {
            if (committed) {
                // Some backups may already have been deleted. Keep the journal
                // so startup retries cleanup, never assemble a partial rollback.
                Log.e(TAG, "Database migration cleanup pending")
                return Outcome.Failed("Database migration cleanup pending", restored = false)
            }
            Log.e(TAG, "migration failed — rolling back")
            if (!swapJournal.exists()) {
                // The original has not been swapped; no destructive restore is needed.
                val cleaned = runCatching { cleanupStagingFiles(main) }.isSuccess
                return Outcome.Failed("Database migration failed", restored = cleaned)
            }
            val restored = runCatching {
                writeSwapJournal(swapJournal, PHASE_RESTORE, append = true)
                restoreBackup(main)
                keyStore.setDbEncrypted(looksEncrypted(main))
                writeSwapJournal(swapJournal, PHASE_FINALIZE, append = true)
            }.isSuccess
            if (restored) {
                // Healthy original back in place → the journal has nothing
                // left to repair. On a failed rollback both are kept so the
                // startup reconciliation can retry from the `*.bak` files.
                runCatching {
                    cleanupStagingFiles(main)
                    check(swapJournal.delete())
                }
            }
            return Outcome.Failed("Database migration failed", restored)
        }
    }

    /** The `-wal` / `-shm` / `-journal` sidecars SQLite may keep next to [main]. */
    private fun sidecarFiles(main: File): List<File> =
        listOf("-wal", "-shm", "-journal").map { File(main.path + it) }

    private fun stagingFiles(main: File): List<File> {
        val side = File(main.path + ".mig")
        return listOf(side) + sidecarFiles(side) +
            (listOf(main) + sidecarFiles(main)).map { File(it.path + ".bak") }
    }

    internal fun hasPendingMigration(main: File): Boolean =
        File(main.path + SWAP_JOURNAL_SUFFIX).exists() || stagingFiles(main).any { it.exists() }

    private fun restoreBackup(main: File) {
        check(File(main.path + ".bak").isFile) { "Database recovery backup is missing" }
        (listOf(main) + sidecarFiles(main)).forEach { original ->
            val backup = File(original.path + ".bak")
            if (backup.exists()) copyDatabaseFile(backup, original)
            else check(!original.exists() || original.delete()) { "Cannot remove database sidecar" }
        }
    }

    private fun copyDatabaseFile(source: File, destination: File) {
        source.inputStream().use { input ->
            FileOutputStream(destination).use { output ->
                input.copyTo(output)
                // A finalized journal must never precede its restored bytes
                // on disk; snapshots must also land before the swap begins.
                output.fd.sync()
            }
        }
    }

    /** Remove only migration-owned files; never remove the live DB or its WAL. */
    internal fun cleanupStagingFiles(main: File) {
        stagingFiles(main).forEach { check(!it.exists() || it.delete()) { "Cannot remove database staging file" } }
    }

    /** Land the swap journal durably (write + fsync) before any destructive step. */
    private fun writeSwapJournal(file: File, phase: Int, append: Boolean = false) {
        // Append transitions so death before the write preserves the last
        // durable phase; never truncate an in-progress recovery journal.
        FileOutputStream(file, append).use { out ->
            out.write(phase)
            out.fd.sync()
        }
    }

    private fun readSwapPhase(file: File): Int = file.inputStream().use { input ->
        var phase = 0
        while (true) {
            val next = input.read()
            if (next == -1) break
            check(next in PHASE_SWAP..PHASE_FINALIZE) { "Database recovery journal is invalid" }
            phase = next
        }
        check(phase != 0) { "Database recovery journal is empty" }
        phase
    }

    /** 16-byte plaintext SQLite header magic; SQLCipher overwrites it with the KDF salt. */
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /** Row count of every user table (skips sqlite internal, android_metadata, Room bookkeeping). */
    private fun tableRowCounts(db: SQLiteDatabase): Map<String, Long> {
        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='table' " +
                "AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT IN ('android_metadata','room_master_table');",
        ).use { c -> while (c.moveToNext()) names += c.getString(0) }
        return names.associateWith { t ->
            db.query("SELECT count(*) FROM \"$t\";").use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
        }
    }

    /** net.zetetic [SQLiteDatabase] is not [java.io.Closeable]; open/try-finally instead. */
    private inline fun <R> openDb(path: String, pass: String, block: (SQLiteDatabase) -> R): R {
        val db = SQLiteDatabase.openOrCreateDatabase(path, pass, null, null)
        try {
            return block(db)
        } finally {
            db.close()
        }
    }

    /** rawQuery overload disambiguation: bind no args, return a Cursor (Closeable). */
    private fun SQLiteDatabase.query(sql: String) = rawQuery(sql, null as Array<String>?)

    /** Escape single quotes for embedding in an `ATTACH ... KEY '...'` literal. */
    private fun sqlLit(s: String): String = s.replace("'", "''")
}
