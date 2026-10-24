package com.silverbp.android.core.db

import android.content.ContentResolver
import android.content.ContentValues
import android.database.CharArrayBuffer
import android.database.ContentObserver
import android.database.Cursor
import android.database.DataSetObserver
import android.database.sqlite.SQLiteTransactionListener
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.util.Pair
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The last boundary shared by generated DAOs, Room transactions and cached statements.
 * No native database, statement or cursor escapes without its generation guard.
 */
internal class GuardedOpenHelperFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory,
    private val gate: DatabaseGate,
    private val generation: Long,
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        gate.access(generation) {
            val callback = configuration.callback
            // Room retains the database supplied to onOpen, so callbacks need the same guard.
            val guardedCallback = object : SupportSQLiteOpenHelper.Callback(callback.version) {
                override fun onConfigure(db: SupportSQLiteDatabase) = callback.onConfigure(guard(db))
                override fun onCreate(db: SupportSQLiteDatabase) = callback.onCreate(guard(db))
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                    callback.onUpgrade(guard(db), oldVersion, newVersion)
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                    callback.onDowngrade(guard(db), oldVersion, newVersion)
                override fun onOpen(db: SupportSQLiteDatabase) = callback.onOpen(guard(db))
                override fun onCorruption(db: SupportSQLiteDatabase) = callback.onCorruption(guard(db))
            }
            val guardedConfiguration = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(guardedCallback)
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
                .build()
            val helper = delegate.create(guardedConfiguration)
            object : SupportSQLiteOpenHelper {
                private val closed = AtomicBoolean()
                override val databaseName: String?
                    get() = gate.access(generation) { helper.databaseName }
                override val writableDatabase: SupportSQLiteDatabase
                    get() = gate.access(generation) { guard(helper.writableDatabase) }
                override val readableDatabase: SupportSQLiteDatabase
                    get() = gate.access(generation) { guard(helper.readableDatabase) }
                override fun setWriteAheadLoggingEnabled(enabled: Boolean) =
                    gate.access(generation) { helper.setWriteAheadLoggingEnabled(enabled) }
                override fun close() = synchronized(closed) {
                    if (!closed.get()) {
                        gate.close(generation) { helper.close() }
                        closed.set(true)
                    }
                }
            }
        }

    private fun guard(db: SupportSQLiteDatabase): SupportSQLiteDatabase =
        GuardedDatabase(db, gate, generation)
}

private class GuardedDatabase(
    private val delegate: SupportSQLiteDatabase,
    private val gate: DatabaseGate,
    private val generation: Long,
) : SupportSQLiteDatabase {
    private fun <T> access(block: () -> T): T = gate.access(generation, block)

    override fun compileStatement(sql: String): SupportSQLiteStatement = access {
        GuardedStatement(delegate.compileStatement(sql), gate, generation)
    }

    override fun beginTransaction() = gate.beginTransaction(generation) { delegate.beginTransaction() }
    override fun beginTransactionNonExclusive() =
        gate.beginTransaction(generation) { delegate.beginTransactionNonExclusive() }
    override fun beginTransactionReadOnly() =
        gate.beginTransaction(generation) { delegate.beginTransactionReadOnly() }
    override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) =
        gate.beginTransaction(generation) { delegate.beginTransactionWithListener(transactionListener) }
    override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) =
        gate.beginTransaction(generation) { delegate.beginTransactionWithListenerNonExclusive(transactionListener) }
    override fun beginTransactionWithListenerReadOnly(transactionListener: SQLiteTransactionListener) =
        gate.beginTransaction(generation) { delegate.beginTransactionWithListenerReadOnly(transactionListener) }
    override fun endTransaction() = gate.endTransaction(generation) { delegate.endTransaction() }
    override fun setTransactionSuccessful() = access { delegate.setTransactionSuccessful() }
    override fun inTransaction(): Boolean = access { delegate.inTransaction() }
    override val isDbLockedByCurrentThread: Boolean get() = access { delegate.isDbLockedByCurrentThread }
    // SQLite may temporarily yield its native transaction, but the gate lease stays pinned.
    override fun yieldIfContendedSafely(): Boolean = access { delegate.yieldIfContendedSafely() }
    override fun yieldIfContendedSafely(sleepAfterYieldDelayMillis: Long): Boolean =
        access { delegate.yieldIfContendedSafely(sleepAfterYieldDelayMillis) }
    override val isExecPerConnectionSQLSupported: Boolean
        get() = access { delegate.isExecPerConnectionSQLSupported }
    override fun execPerConnectionSQL(sql: String, bindArgs: Array<out Any?>?) =
        access { delegate.execPerConnectionSQL(sql, bindArgs) }
    override var version: Int
        get() = access { delegate.version }
        set(value) = access { delegate.version = value }
    override val maximumSize: Long get() = access { delegate.maximumSize }
    override fun setMaximumSize(numBytes: Long): Long = access { delegate.setMaximumSize(numBytes) }
    override var pageSize: Long
        get() = access { delegate.pageSize }
        set(value) = access { delegate.pageSize = value }

    private fun queryCursor(block: () -> Cursor): Cursor = access {
        // Lazy SQLite cursors can touch the file until close, including after query returns.
        val lease = gate.acquire(generation)
        try {
            GuardedCursor(block(), gate, generation, lease)
        } catch (failure: Throwable) {
            lease.close()
            throw failure
        }
    }

    override fun query(query: String): Cursor = queryCursor { delegate.query(query) }
    override fun query(query: String, bindArgs: Array<out Any?>): Cursor =
        queryCursor { delegate.query(query, bindArgs) }
    override fun query(query: SupportSQLiteQuery): Cursor = queryCursor { delegate.query(query) }
    override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor =
        queryCursor { delegate.query(query, cancellationSignal) }
    override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long =
        access { delegate.insert(table, conflictAlgorithm, values) }
    override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int =
        access { delegate.delete(table, whereClause, whereArgs) }
    override fun update(
        table: String,
        conflictAlgorithm: Int,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<out Any?>?,
    ): Int = access { delegate.update(table, conflictAlgorithm, values, whereClause, whereArgs) }
    override fun execSQL(sql: String) = access { delegate.execSQL(sql) }
    override fun execSQL(sql: String, bindArgs: Array<out Any?>) = access { delegate.execSQL(sql, bindArgs) }
    override val isReadOnly: Boolean get() = access { delegate.isReadOnly }
    override val isOpen: Boolean get() = access { delegate.isOpen }
    override fun needUpgrade(newVersion: Int): Boolean = access { delegate.needUpgrade(newVersion) }
    override val path: String? get() = access { delegate.path }
    override fun setLocale(locale: Locale) = access { delegate.setLocale(locale) }
    override fun setMaxSqlCacheSize(cacheSize: Int) = access { delegate.setMaxSqlCacheSize(cacheSize) }
    override fun setForeignKeyConstraintsEnabled(enabled: Boolean) =
        access { delegate.setForeignKeyConstraintsEnabled(enabled) }
    override fun enableWriteAheadLogging(): Boolean = access { delegate.enableWriteAheadLogging() }
    override fun disableWriteAheadLogging() = access { delegate.disableWriteAheadLogging() }
    override val isWriteAheadLoggingEnabled: Boolean get() = access { delegate.isWriteAheadLoggingEnabled }
    override val attachedDbs: List<Pair<String, String>>? get() = access { delegate.attachedDbs }
    override val isDatabaseIntegrityOk: Boolean get() = access { delegate.isDatabaseIntegrityOk }
    override fun close() = gate.close(generation) { delegate.close() }
}

private class GuardedStatement(
    private val delegate: SupportSQLiteStatement,
    private val gate: DatabaseGate,
    private val generation: Long,
) : SupportSQLiteStatement {
    private fun <T> access(block: () -> T): T = gate.access(generation, block)

    override fun bindNull(index: Int) = access { delegate.bindNull(index) }
    override fun bindLong(index: Int, value: Long) = access { delegate.bindLong(index, value) }
    override fun bindDouble(index: Int, value: Double) = access { delegate.bindDouble(index, value) }
    override fun bindString(index: Int, value: String) = access { delegate.bindString(index, value) }
    override fun bindBlob(index: Int, value: ByteArray) = access { delegate.bindBlob(index, value) }
    override fun clearBindings() = access { delegate.clearBindings() }
    override fun execute() = access { delegate.execute() }
    override fun executeUpdateDelete(): Int = access { delegate.executeUpdateDelete() }
    override fun executeInsert(): Long = access { delegate.executeInsert() }
    override fun simpleQueryForLong(): Long = access { delegate.simpleQueryForLong() }
    override fun simpleQueryForString(): String? = access { delegate.simpleQueryForString() }
    // Closing only releases the compiled native statement; stale handles must remain cleanable.
    override fun close() = delegate.close()
}

/** Do not use CursorWrapper: getWrappedCursor() would expose an unguarded native cursor. */
private class GuardedCursor(
    private val delegate: Cursor,
    private val gate: DatabaseGate,
    private val generation: Long,
    private val lease: AutoCloseable,
) : Cursor {
    private val closed = AtomicBoolean()
    private fun <T> access(block: () -> T): T = gate.access(generation, block)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try {
                delegate.close()
            } catch (failure: Throwable) {
                // A failed native close cannot prove the connection is safe to replace.
                gate.markDrainFailed()
                throw failure
            } finally {
                lease.close()
            }
        }
    }

    override fun getCount(): Int = access { delegate.count }
    override fun getPosition(): Int = access { delegate.position }
    override fun move(offset: Int): Boolean = access { delegate.move(offset) }
    override fun moveToPosition(position: Int): Boolean = access { delegate.moveToPosition(position) }
    override fun moveToFirst(): Boolean = access { delegate.moveToFirst() }
    override fun moveToLast(): Boolean = access { delegate.moveToLast() }
    override fun moveToNext(): Boolean = access { delegate.moveToNext() }
    override fun moveToPrevious(): Boolean = access { delegate.moveToPrevious() }
    override fun isFirst(): Boolean = access { delegate.isFirst }
    override fun isLast(): Boolean = access { delegate.isLast }
    override fun isBeforeFirst(): Boolean = access { delegate.isBeforeFirst }
    override fun isAfterLast(): Boolean = access { delegate.isAfterLast }
    override fun getColumnIndex(columnName: String): Int = access { delegate.getColumnIndex(columnName) }
    override fun getColumnIndexOrThrow(columnName: String): Int = access { delegate.getColumnIndexOrThrow(columnName) }
    override fun getColumnName(columnIndex: Int): String = access { delegate.getColumnName(columnIndex) }
    override fun getColumnNames(): Array<String> = access { delegate.columnNames }
    override fun getColumnCount(): Int = access { delegate.columnCount }
    override fun getBlob(columnIndex: Int): ByteArray? = access { delegate.getBlob(columnIndex) }
    override fun getString(columnIndex: Int): String? = access { delegate.getString(columnIndex) }
    override fun copyStringToBuffer(columnIndex: Int, buffer: CharArrayBuffer) =
        access { delegate.copyStringToBuffer(columnIndex, buffer) }
    override fun getShort(columnIndex: Int): Short = access { delegate.getShort(columnIndex) }
    override fun getInt(columnIndex: Int): Int = access { delegate.getInt(columnIndex) }
    override fun getLong(columnIndex: Int): Long = access { delegate.getLong(columnIndex) }
    override fun getFloat(columnIndex: Int): Float = access { delegate.getFloat(columnIndex) }
    override fun getDouble(columnIndex: Int): Double = access { delegate.getDouble(columnIndex) }
    override fun getType(columnIndex: Int): Int = access { delegate.getType(columnIndex) }
    override fun isNull(columnIndex: Int): Boolean = access { delegate.isNull(columnIndex) }
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun deactivate() = access { delegate.deactivate() }
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun requery(): Boolean = access { delegate.requery() }
    override fun isClosed(): Boolean = closed.get()
    override fun registerContentObserver(observer: ContentObserver) = access { delegate.registerContentObserver(observer) }
    override fun unregisterContentObserver(observer: ContentObserver) = access { delegate.unregisterContentObserver(observer) }
    override fun registerDataSetObserver(observer: DataSetObserver) = access { delegate.registerDataSetObserver(observer) }
    override fun unregisterDataSetObserver(observer: DataSetObserver) = access { delegate.unregisterDataSetObserver(observer) }
    override fun setNotificationUri(cr: ContentResolver, uri: Uri) = access { delegate.setNotificationUri(cr, uri) }
    override fun getNotificationUri(): Uri? = access { delegate.notificationUri }
    override fun setNotificationUris(cr: ContentResolver, uris: List<Uri>) = access { delegate.setNotificationUris(cr, uris) }
    override fun getNotificationUris(): List<Uri>? = access { delegate.notificationUris }
    override fun getWantsAllOnMoveCalls(): Boolean = access { delegate.wantsAllOnMoveCalls }
    override fun setExtras(extras: Bundle) = access { delegate.extras = extras }
    override fun getExtras(): Bundle = access { delegate.extras }
    override fun respond(extras: Bundle): Bundle = access { delegate.respond(extras) }
}
