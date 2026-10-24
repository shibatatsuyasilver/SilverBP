package com.silverbp.android.core.db

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A cached database/DAO belongs to a generation that can no longer accept work.
 * Room also probes isOpen from its own invalidation coroutine; lifecycle rejection
 * must cancel that work rather than become an uncaught background exception.
 */
class DatabaseUnavailableException : CancellationException("Database migration invalidated this handle")

/**
 * Admission and drain barrier shared by both SQLite helpers. Leases count actual
 * SQLite work, not a coroutine or an indefinitely collected Room Flow. Room pins
 * SQLite transactions to one thread; their lease survives every suspension until
 * endTransaction. Cursors own independent leases until close.
 */
internal class DatabaseGate {
    private val state = ReentrantLock()
    private val drained = state.newCondition()
    private val migrations = ReentrantLock()
    private var epoch = 0L
    private var migrating = false
    private var migrationThread: Thread? = null
    private var active = 0
    private var drainFailed = false
    private val completedGeneration = MutableStateFlow(0L)
    val generations = completedGeneration.asStateFlow()
    private val current = ThreadLocal<Lease?>()
    private val transactions = ThreadLocal.withInitial { ArrayDeque<Lease>() }

    private fun transactionStack(): ArrayDeque<Lease> = checkNotNull(transactions.get())

    private fun inheritedLease(): Lease? = current.get() ?: transactionStack().lastOrNull()

    fun generation(): Long = state.withLock {
        inheritedLease()?.takeUnless { it.closed }?.generation ?: run {
            if (migrating || drainFailed) throw DatabaseUnavailableException()
            epoch
        }
    }

    inner class Lease internal constructor(val generation: Long) : AutoCloseable {
        @Volatile internal var closed = false
            private set

        override fun close() = state.withLock {
            if (!closed) {
                closed = true
                active--
                if (active == 0) drained.signalAll()
            }
        }
    }

    fun acquire(generation: Long): Lease = state.withLock {
        val inherited = inheritedLease()
        val admitted = inherited != null && !inherited.closed && inherited.generation == generation
        if (!admitted && (migrating || drainFailed || generation != epoch)) throw DatabaseUnavailableException()
        active++
        Lease(generation)
    }

    fun <T> access(generation: Long, block: () -> T): T {
        val lease = acquire(generation)
        val previous = current.get()
        current.set(lease)
        try {
            return block()
        } finally {
            current.set(previous)
            lease.close()
        }
    }

    /** Pins a complete Room withTransaction call, including its coroutine cleanup. */
    suspend fun <T> suspendAccess(generation: Long, block: suspend () -> T): T {
        val lease = acquire(generation)
        try {
            return withContext(current.asContextElement(lease)) { block() }
        } finally {
            lease.close()
        }
    }

    fun beginTransaction(generation: Long, block: () -> Unit) {
        val lease = acquire(generation)
        val previous = current.get()
        current.set(lease)
        try {
            block()
            transactionStack().addLast(lease)
        } catch (failure: Throwable) {
            lease.close()
            throw failure
        } finally {
            current.set(previous)
        }
    }

    fun endTransaction(generation: Long, block: () -> Unit) {
        val stack = transactionStack()
        val lease = stack.lastOrNull()
        check(lease != null && lease.generation == generation) { "No admitted transaction on this thread" }
        try {
            access(generation, block)
        } catch (failure: Throwable) {
            // Native endTransaction may have failed before releasing its connection.
            markDrainFailed()
            throw failure
        } finally {
            stack.removeLast().close()
            if (stack.isEmpty()) transactions.remove()
        }
    }

    /** A failed native release cannot be treated as an idle pool; require restart. */
    fun markDrainFailed() = state.withLock { drainFailed = true }

    /** Only the exclusive migration owner may close an invalidated helper. */
    fun <T> close(generation: Long, block: () -> T): T {
        val exclusive = state.withLock { migrating && migrationThread === Thread.currentThread() }
        return if (exclusive) block() else access(generation, block)
    }

    /** Off-main-thread only. Admission closes BEFORE waiting for existing work. */
    fun <T> migrate(block: () -> T): T {
        check(current.get() == null && transactionStack().isEmpty()) { "Migration inside database work" }
        return migrations.withLock {
            state.withLock {
                check(!migrating) { "Nested migration" }
                migrating = true
                epoch++
                // An interrupt must not let file replacement race a live cursor/transaction.
                while (active != 0) drained.awaitUninterruptibly()
                migrationThread = Thread.currentThread()
            }
            try {
                check(!state.withLock { drainFailed }) { "Database did not drain safely; restart required" }
                block()
            } finally {
                val completed = state.withLock {
                    migrationThread = null
                    migrating = false
                    epoch
                }
                // Resuming collectors can initialize DI; do not hold the state lock.
                completedGeneration.value = completed
            }
        }
    }

    /** Rebuild only DB-dependent DI values; existing references stay invalid. */
    fun <T> generationLazy(initializer: () -> T): Lazy<T> = object : Lazy<T> {
        private var cached: Lazy<T>? = null
        private var cachedGeneration = -1L

        override val value: T
            get() {
                val generation = generation()
                return access(generation) {
                    synchronized(this) {
                        if (cachedGeneration != generation) {
                            cached = lazy(initializer)
                            cachedGeneration = generation
                        }
                        cached!!.value
                    }
                }
            }

        override fun isInitialized(): Boolean = synchronized(this) {
            cachedGeneration == generation() && cached?.isInitialized() == true
        }
    }
}
