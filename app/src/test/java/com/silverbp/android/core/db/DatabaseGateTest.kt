package com.silverbp.android.core.db

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the lifecycle boundary shared by Room and SQLCipher handles. */
class DatabaseGateTest {
    @Test(timeout = 15_000) fun cached_dao_and_repository_reject_reads_and_writes_during_and_after_migration() = withExecutor { executor ->
        val gate = DatabaseGate()
        val rows = AtomicInteger(3)
        val oldDao = FakeDao(gate, rows)
        val oldRepository = FakeRepository(oldDao)
        val swapping = CountDownLatch(1)
        val finishSwap = CountDownLatch(1)
        val migration = executor.submit {
            gate.migrate {
                swapping.countDown()
                finishSwap.awaitOrFail()
            }
        }
        try {
            swapping.awaitOrFail()
            assertUnavailable { oldDao.read() }
            assertUnavailable { oldDao.insert() }
            assertUnavailable { oldRepository.read() }
            assertUnavailable { oldRepository.save() }
            assertUnavailable { FakeDao(gate, rows) }
            assertEquals(3, rows.get())
        } finally {
            finishSwap.countDown()
        }
        migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)

        assertUnavailable { oldDao.insert() }
        assertUnavailable { oldRepository.read() }
        val fresh = FakeRepository(FakeDao(gate, rows))
        fresh.save()
        assertEquals(4, fresh.read())
    }

    @Test(timeout = 15_000) fun migration_waits_for_long_transaction_and_allows_its_remaining_nested_work() = withExecutor { executor ->
        val gate = DatabaseGate()
        val generation = gate.generation()
        val transactionStarted = CountDownLatch(1)
        val continueTransaction = CountDownLatch(1)
        val transactionEnded = AtomicBoolean(false)
        val rows = AtomicInteger()
        val swapStarted = AtomicBoolean(false)
        val transaction = executor.submit {
            gate.beginTransaction(generation) { }
            try {
                transactionStarted.countDown()
                continueTransaction.awaitOrFail()
                gate.access(generation) {
                    gate.access(generation) { rows.incrementAndGet() }
                }
            } finally {
                gate.endTransaction(generation) { transactionEnded.set(true) }
            }
        }
        transactionStarted.awaitOrFail()
        val migration = executor.submit {
            gate.migrate {
                assertTrue("Room must end its transaction before file replacement", transactionEnded.get())
                assertEquals(1, rows.get())
                swapStarted.set(true)
            }
        }
        try {
            gate.awaitMigrationStarted()
            assertFalse(swapStarted.get())
            assertFalse(migration.isDone)
            assertUnavailable { gate.access(generation) { rows.incrementAndGet() } }
        } finally {
            continueTransaction.countDown()
        }
        transaction.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        assertTrue(swapStarted.get())
        assertUnavailable { gate.access(generation) { rows.get() } }
    }

    @Test(timeout = 15_000) fun background_workers_with_cached_repositories_cannot_enter_during_file_swap() = withExecutor { executor ->
        val gate = DatabaseGate()
        val rows = AtomicInteger()
        val workers = List(8) { FakeRepository(FakeDao(gate, rows)) }
        val swapping = CountDownLatch(1)
        val finishSwap = CountDownLatch(1)
        val migration = executor.submit {
            gate.migrate {
                swapping.countDown()
                finishSwap.awaitOrFail()
            }
        }
        try {
            swapping.awaitOrFail()
            val attempts = workers.map { repository ->
                executor.submit {
                    assertUnavailable { repository.save() }
                    assertUnavailable { repository.read() }
                }
            }
            attempts.forEach { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            assertEquals(0, rows.get())
        } finally {
            finishSwap.countDown()
        }
        migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        val retries = workers.map {
            executor.submit { FakeRepository(FakeDao(gate, rows)).save() }
        }
        retries.forEach { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        assertEquals(workers.size, rows.get())
        workers.forEach { old -> assertUnavailable { old.save() } }
    }

    @Test(timeout = 15_000) fun cursor_lease_keeps_database_open_until_cursor_is_closed() = withExecutor { executor ->
        val gate = DatabaseGate()
        val generation = gate.generation()
        val cursor = gate.acquire(generation)
        val swapped = AtomicBoolean(false)
        val migration = executor.submit { gate.migrate { swapped.set(true) } }
        try {
            gate.awaitMigrationStarted()
            assertFalse(swapped.get())
            assertUnavailable { gate.acquire(generation) }
        } finally {
            cursor.close()
            cursor.close() // Cursor.close() can legitimately be called more than once.
        }
        migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        assertTrue(swapped.get())
        gate.acquire(gate.generation()).close()
    }

    @Test(timeout = 15_000) fun interrupted_migration_keeps_gate_closed_until_active_work_drains() = withExecutor { executor ->
        val gate = DatabaseGate()
        val generation = gate.generation()
        val cursor = gate.acquire(generation)
        val migrationThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val swapped = AtomicBoolean(false)
        val retainedInterrupt = AtomicBoolean(false)
        val migration = executor.submit {
            migrationThread.set(Thread.currentThread())
            try {
                gate.migrate { swapped.set(true) }
                retainedInterrupt.set(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted() // Do not leak the flag into another executor task.
            }
        }
        try {
            gate.awaitMigrationStarted()
            migrationThread.get().interrupt()
            assertUnavailable { gate.generation() }
            assertUnavailable { gate.access(generation) { } }
            assertFalse(swapped.get())
        } finally {
            cursor.close()
        }
        migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        assertTrue(swapped.get())
        assertTrue(retainedInterrupt.get())
        gate.access(gate.generation()) { }
    }

    @Test(timeout = 15_000) fun operation_failure_and_cancellation_release_their_lease() {
        val gate = DatabaseGate()
        val generation = gate.generation()
        assertThrows(IllegalArgumentException::class.java) {
            gate.access(generation) { throw IllegalArgumentException("query failed") }
        }
        assertThrows(CancellationException::class.java) {
            gate.access(generation) { throw CancellationException("worker cancelled") }
        }
        gate.migrate { }
        gate.access(gate.generation()) { }
    }

    @Test(timeout = 15_000) fun failed_transaction_begin_and_end_do_not_leak_a_transaction_lease() {
        val gate = DatabaseGate()
        val generation = gate.generation()
        assertThrows(IllegalArgumentException::class.java) {
            gate.beginTransaction(generation) { throw IllegalArgumentException("begin failed") }
        }
        gate.beginTransaction(generation) { }
        assertThrows(IllegalArgumentException::class.java) {
            gate.endTransaction(generation) { throw IllegalArgumentException("commit failed") }
        }
        val swapped = AtomicBoolean(false)
        assertThrows(IllegalStateException::class.java) { gate.migrate { swapped.set(true) } }
        assertFalse(swapped.get())
        assertUnavailable { gate.generation() }
    }

    @Test(timeout = 15_000) fun failed_or_cancelled_migration_reopens_gate_without_reviving_old_handles() {
        val gate = DatabaseGate()
        for (failure in listOf(IllegalArgumentException("export failed"), CancellationException("cancelled"))) {
            val oldGeneration = gate.generation()
            assertSame(failure, assertThrows(failure.javaClass) { gate.migrate { throw failure } })
            assertUnavailable { gate.access(oldGeneration) { } }
            gate.access(gate.generation()) { }
        }
    }

    @Test(timeout = 15_000) fun migration_inside_an_active_operation_fails_instead_of_waiting_for_itself() {
        val gate = DatabaseGate()
        gate.access(gate.generation()) {
            assertThrows(IllegalStateException::class.java) { gate.migrate { } }
        }
        gate.migrate { }
    }

    @Test(timeout = 15_000) fun generation_lazy_rejects_during_migration_and_rebuilds_cached_repository_afterwards() = withExecutor { executor ->
        val gate = DatabaseGate()
        val rows = AtomicInteger()
        val creations = AtomicInteger()
        val cached = gate.generationLazy {
            creations.incrementAndGet()
            FakeRepository(FakeDao(gate, rows))
        }
        val old = cached.value
        assertSame(old, cached.value)
        val swapping = CountDownLatch(1)
        val finishSwap = CountDownLatch(1)
        val migration = executor.submit {
            gate.migrate {
                swapping.countDown()
                finishSwap.awaitOrFail()
            }
        }
        try {
            swapping.awaitOrFail()
            assertUnavailable { cached.value }
            assertUnavailable { old.save() }
        } finally {
            finishSwap.countDown()
        }
        migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        val fresh = cached.value
        assertNotSame(old, fresh)
        assertSame(fresh, cached.value)
        assertEquals(2, creations.get())
        fresh.save()
        assertEquals(1, fresh.read())
        assertUnavailable { old.save() }
    }

    @Test(timeout = 15_000) fun suspended_transaction_keeps_its_lease_across_dispatchers_until_the_entire_call_returns() = withExecutor { executor ->
        runBlocking {
            val gate = DatabaseGate()
            val generation = gate.generation()
            val started = CompletableDeferred<Unit>()
            val resumeTransaction = CompletableDeferred<Unit>()
            val completedTail = AtomicBoolean(false)
            val swapped = AtomicBoolean(false)
            val transaction = async(executor.asCoroutineDispatcher()) {
                gate.suspendAccess(generation) {
                    val originalThread = Thread.currentThread()
                    started.complete(Unit)
                    resumeTransaction.await()
                    withContext(Dispatchers.Default) {
                        assertNotSame(originalThread, Thread.currentThread())
                        gate.access(generation) { assertFalse(swapped.get()) }
                    }
                    // Room still reads inTransaction() after native endTransaction().
                    gate.access(generation) { completedTail.set(true) }
                }
            }
            started.await()
            val migration = executor.submit {
                gate.migrate {
                    assertTrue(completedTail.get())
                    swapped.set(true)
                }
            }
            try {
                gate.awaitMigrationStarted()
                assertFalse(swapped.get())
                assertUnavailable { gate.access(generation) { } }
            } finally {
                resumeTransaction.complete(Unit)
            }
            transaction.await()
            migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertTrue(swapped.get())
            gate.suspendAccess(gate.generation()) { }
        }
    }

    @Test(timeout = 15_000) fun cancelled_suspended_transaction_finishes_cleanup_before_migration_drains() = withExecutor { executor ->
        runBlocking {
            val gate = DatabaseGate()
            val generation = gate.generation()
            val started = CompletableDeferred<Unit>()
            val rolledBack = AtomicBoolean(false)
            val transaction = launch(executor.asCoroutineDispatcher()) {
                gate.suspendAccess(generation) {
                    try {
                        started.complete(Unit)
                        awaitCancellation()
                    } finally {
                        gate.access(generation) { rolledBack.set(true) }
                    }
                }
            }
            started.await()
            val migration = executor.submit {
                gate.migrate { assertTrue("Cancellation cleanup must precede native close", rolledBack.get()) }
            }
            try {
                gate.awaitMigrationStarted()
                assertFalse(migration.isDone)
            } finally {
                transaction.cancelAndJoin()
            }
            migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertUnavailable { gate.access(generation) { } }
            gate.suspendAccess(gate.generation()) { }
        }
    }

    @Test(timeout = 15_000) fun migration_cancels_room_background_probes_without_uncaught_exceptions() = withExecutor { executor ->
        runBlocking {
            val gate = DatabaseGate()
            val generation = gate.generation()
            val uncaught = AtomicInteger()
            val nativeReads = AtomicInteger()
            val supervisor = SupervisorJob()
            val scope = CoroutineScope(supervisor + Dispatchers.Default + CoroutineExceptionHandler { _, _ ->
                uncaught.incrementAndGet()
            })
            val swapping = CountDownLatch(1)
            val finishSwap = CountDownLatch(1)
            val migration = executor.submit {
                gate.migrate {
                    swapping.countDown()
                    finishSwap.awaitOrFail()
                }
            }
            try {
                swapping.awaitOrFail()
                // Room's invalidation launch probes guarded isOpen before its
                // SQL error handling, so no application catch surrounds this.
                val refresh = scope.launch {
                    gate.access(generation) { nativeReads.incrementAndGet() }
                }
                refresh.join()
                assertTrue(refresh.isCancelled)
                assertTrue(supervisor.isActive)
                assertEquals(0, uncaught.get())
                assertEquals(0, nativeReads.get())
                finishSwap.countDown()
                migration.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                val nextRefresh = scope.async {
                    gate.access(gate.generation()) { nativeReads.incrementAndGet() }
                }
                assertEquals(1, nextRefresh.await())
            } finally {
                finishSwap.countDown()
                supervisor.cancel()
            }
        }
    }

    private class FakeDao(private val gate: DatabaseGate, private val rows: AtomicInteger) {
        private val generation = gate.generation()
        fun read(): Int = gate.access(generation) { rows.get() }
        fun insert(): Int = gate.access(generation) { rows.incrementAndGet() }
    }

    private class FakeRepository(private val dao: FakeDao) {
        fun read(): Int = dao.read()
        fun save(): Int = dao.insert()
    }

    private fun assertUnavailable(block: () -> Unit) {
        assertThrows(DatabaseUnavailableException::class.java, block)
    }

    private fun CountDownLatch.awaitOrFail() {
        assertTrue("Timed out waiting for the concurrent test step", await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
    }

    private fun DatabaseGate.awaitMigrationStarted() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (System.nanoTime() < deadline) {
            try {
                generation()
            } catch (_: DatabaseUnavailableException) {
                return
            }
            Thread.yield()
        }
        throw AssertionError("Migration did not close admission before draining active work")
    }

    private fun <T> withExecutor(block: (ExecutorService) -> T): T {
        val executor = Executors.newFixedThreadPool(4)
        return try {
            block(executor)
        } finally {
            executor.shutdownNow()
            assertTrue("Concurrent work did not terminate", executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        }
    }

    private companion object {
        const val TIMEOUT_SECONDS = 5L
    }
}
