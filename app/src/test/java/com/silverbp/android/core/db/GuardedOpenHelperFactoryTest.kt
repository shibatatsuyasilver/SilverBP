package com.silverbp.android.core.db

import android.content.ContextWrapper
import android.database.Cursor
import android.database.CursorWrapper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class GuardedOpenHelperFactoryTest {
    @Test
    fun cachedHelperDatabaseStatementAndRoomCallbackCannotBypassMigration() {
        val gate = DatabaseGate()
        val native = NativeDatabase()
        val fixture = Fixture(gate, native)
        val db = fixture.helper.writableDatabase
        val statement = db.compileStatement("INSERT INTO readings VALUES (?)")
        val callbackDb = requireNotNull(fixture.callbackDatabase)
        assertNotSame(native.db, db)
        assertNotSame(native.db, callbackDb)

        gate.migrate {
            val before = native.calls.size
            assertThrows(DatabaseUnavailableException::class.java) { fixture.helper.writableDatabase }
            assertThrows(DatabaseUnavailableException::class.java) { fixture.helper.readableDatabase }
            assertThrows(DatabaseUnavailableException::class.java) { db.execSQL("DELETE FROM readings") }
            assertThrows(DatabaseUnavailableException::class.java) { db.query("SELECT * FROM readings") }
            assertThrows(DatabaseUnavailableException::class.java) { statement.bindLong(1, 42) }
            assertThrows(DatabaseUnavailableException::class.java) { statement.executeInsert() }
            assertThrows(DatabaseUnavailableException::class.java) { callbackDb.execSQL("DELETE FROM readings") }
            assertEquals(before, native.calls.size)
            fixture.helper.close()
        }

        assertThrows(DatabaseUnavailableException::class.java) { db.execSQL("DELETE FROM readings") }
        assertThrows(DatabaseUnavailableException::class.java) { statement.executeInsert() }
        // Room cleanup may close the already drained helper again; repeated close is safe.
        fixture.helper.close()
        statement.close()
        assertEquals(1, fixture.closes.get())
        val fresh = Fixture(gate, native).helper.writableDatabase
        fresh.execSQL("INSERT INTO readings VALUES (42)")
        fresh.query("SELECT * FROM readings").use { assertTrue(it.moveToNext()) }
    }

    @Test
    fun cursorRetainsLeaseUntilCloseAndDoesNotExposeNativeCursor() {
        val gate = DatabaseGate()
        val native = NativeDatabase()
        val db = Fixture(gate, native).helper.writableDatabase
        val cursor = db.query("SELECT * FROM readings")
        assertNotSame(native.cursor, cursor)
        assertFalse(cursor is CursorWrapper)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val swapped = CountDownLatch(1)
            val migration = executor.submit { gate.migrate { swapped.countDown() } }
            awaitAdmissionClosed(gate)
            assertEquals(1L, swapped.count)
            assertThrows(DatabaseUnavailableException::class.java) { cursor.moveToNext() }
            cursor.close()
            migration.get(5, TimeUnit.SECONDS)
            cursor.close()
            assertEquals(1, native.cursorCloses.get())
            assertEquals(0L, swapped.count)
        } finally {
            cursor.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun cursorCloseFailureRefusesSwapAndFutureDatabaseWork() {
        val gate = DatabaseGate()
        val native = NativeDatabase().apply { failCursorClose.set(true) }
        val cursor = Fixture(gate, native).helper.writableDatabase.query("SELECT 1")
        val swapped = AtomicBoolean()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val migration = executor.submit { gate.migrate { swapped.set(true) } }
            awaitAdmissionClosed(gate)
            assertThrows(IllegalStateException::class.java) { cursor.close() }
            val failure = assertThrows(ExecutionException::class.java) { migration.get(5, TimeUnit.SECONDS) }
            assertTrue(failure.cause is IllegalStateException)
            assertFalse(swapped.get())
            assertThrows(DatabaseUnavailableException::class.java) { gate.generation() }
            cursor.close()
            assertEquals(1, native.cursorCloses.get())
        } finally {
            cursor.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun backgroundTransactionDrainsBeforeSwapAndMayFinishNestedWork() {
        val gate = DatabaseGate()
        val native = NativeDatabase()
        val db = Fixture(gate, native).helper.writableDatabase
        val began = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val swapped = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val worker = executor.submit {
                db.beginTransaction()
                try {
                    began.countDown()
                    check(finish.await(5, TimeUnit.SECONDS))
                    db.beginTransactionNonExclusive()
                    try {
                        db.execSQL("INSERT INTO readings VALUES (42)")
                        db.query("SELECT 1").use { assertTrue(it.moveToNext()) }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            assertTrue(began.await(5, TimeUnit.SECONDS))
            val migration = executor.submit { gate.migrate { swapped.countDown() } }
            awaitAdmissionClosed(gate)
            assertEquals(1L, swapped.count)
            assertThrows(DatabaseUnavailableException::class.java) { db.execSQL("INSERT INTO readings VALUES (99)") }
            finish.countDown()
            worker.get(5, TimeUnit.SECONDS)
            migration.get(5, TimeUnit.SECONDS)
            assertEquals(2, native.calls.count { it == "endTransaction" })
            assertEquals(1, native.calls.count { it == "execSQL" })
        } finally {
            finish.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun failedNativeBeginOrQueryDoesNotLeaveMigrationBlocked() {
        val gate = DatabaseGate()
        val native = NativeDatabase().apply {
            failBegin.set(true)
            failQuery.set(true)
        }
        val db = Fixture(gate, native).helper.writableDatabase
        assertThrows(IllegalStateException::class.java) { db.beginTransaction() }
        assertThrows(IllegalStateException::class.java) { db.query("SELECT 1") }
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { gate.migrate {} }.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun helperFailedCloseCanBeRetriedAndStaleStatementCanBeReleased() {
        val gate = DatabaseGate()
        val native = NativeDatabase()
        val fixture = Fixture(gate, native)
        val statement = fixture.helper.writableDatabase.compileStatement("SELECT 1")
        fixture.failClose.set(true)
        assertThrows(IllegalStateException::class.java) { fixture.helper.close() }
        fixture.failClose.set(false)
        gate.migrate { fixture.helper.close() }
        fixture.helper.close()
        statement.close()
        assertEquals(2, fixture.closes.get())
        assertEquals(1, native.calls.count { it == "statement.close" })
    }

    private class Fixture(gate: DatabaseGate, native: NativeDatabase) {
        var callbackDatabase: SupportSQLiteDatabase? = null
        val closes = AtomicInteger()
        val failClose = AtomicBoolean()
        val helper: SupportSQLiteOpenHelper

        init {
            val callback = object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                override fun onOpen(db: SupportSQLiteDatabase) { callbackDatabase = db }
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(ContextWrapper(null))
                .name("guard-test.db")
                .callback(callback)
                .build()
            val delegate = SupportSQLiteOpenHelper.Factory { config ->
                object : SupportSQLiteOpenHelper {
                    override val databaseName: String = "guard-test.db"
                    override val writableDatabase: SupportSQLiteDatabase
                        get() {
                            config.callback.onOpen(native.db)
                            return native.db
                        }
                    override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
                    override fun setWriteAheadLoggingEnabled(enabled: Boolean) = Unit
                    override fun close() {
                        closes.incrementAndGet()
                        check(!failClose.get()) { "native close failed" }
                    }
                }
            }
            helper = GuardedOpenHelperFactory(delegate, gate, gate.generation()).create(configuration)
        }
    }

    private class NativeDatabase {
        val calls = ConcurrentLinkedQueue<String>()
        val cursorCloses = AtomicInteger()
        val failCursorClose = AtomicBoolean()
        val failBegin = AtomicBoolean()
        val failQuery = AtomicBoolean()
        val cursor = proxy<Cursor> { name ->
            calls.add("cursor.$name")
            when (name) {
                "moveToNext" -> true
                "close" -> {
                    cursorCloses.incrementAndGet()
                    check(!failCursorClose.get()) { "native cursor close failed" }
                    null
                }
                else -> error("Unexpected native cursor call: $name")
            }
        }
        private val statement = proxy<SupportSQLiteStatement> { name ->
            calls.add("statement.$name")
            when (name) {
                "executeInsert", "simpleQueryForLong" -> 1L
                "executeUpdateDelete" -> 1
                "execute", "bindLong", "close" -> null
                else -> error("Unexpected native statement call: $name")
            }
        }
        val db = proxy<SupportSQLiteDatabase> { name ->
            calls.add(name)
            when (name) {
                "compileStatement" -> statement
                "query" -> {
                    check(!failQuery.get()) { "native query failed" }
                    cursor
                }
                "beginTransaction", "beginTransactionNonExclusive" -> {
                    check(!failBegin.get()) { "native begin failed" }
                    null
                }
                "execSQL", "endTransaction", "setTransactionSuccessful", "close" -> null
                else -> error("Unexpected native database call: $name")
            }
        }
    }

    companion object {
        private inline fun <reified T> proxy(crossinline invocation: (String) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                invocation(method.name)
            } as T

        private fun awaitAdmissionClosed(gate: DatabaseGate) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                try {
                    gate.generation()
                } catch (_: DatabaseUnavailableException) {
                    return
                }
                Thread.yield()
            }
            error("Migration did not close admission")
        }
    }
}
