package com.silverbp.android.nutrition

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock

/** Application-scoped, device-local favorites. Only a logged copy enters Room and sync. */
class MealTemplateRepository(
    private val file: File,
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val state = MutableStateFlow<List<MealTemplate>?>(null)
    private val order = compareByDescending<MealTemplate> { it.lastUsedAt }
        .thenByDescending { it.useCount }
        .thenByDescending { it.updatedAt }
        .thenBy { it.name }

    fun observeAll(): Flow<List<MealTemplate>> = state
        .onStart { withContext(ioDispatcher) { lock.withLock { load() } } }
        .filterNotNull()

    /** Re-favoriting the same row refreshes its snapshot and preserves usage and custom names. */
    suspend fun save(log: FoodLog, name: String = ""): MealTemplate = edit { favorites ->
        val previous = favorites.find { it.sourceMealId == log.id.toString() }
        val customName = previous?.takeIf { it.name != it.description.trim() }?.name
        val snapshot = log.toMealTemplate(name.ifBlank { customName ?: log.description }, clock.instant())
        val saved = if (previous == null) snapshot else snapshot.copy(
            id = previous.id,
            createdAt = previous.createdAt,
            lastUsedAt = previous.lastUsedAt,
            useCount = previous.useCount,
        )
        if (previous != null) favorites.remove(previous)
        favorites.add(saved)
        saved
    }

    suspend fun rename(id: String, name: String) {
        require(name.isNotBlank())
        update(id) { it.copy(name = name.trim(), updatedAt = clock.instant()) }
    }

    suspend fun markUsed(id: String) = update(id) {
        val now = clock.instant()
        it.copy(useCount = it.useCount + 1, lastUsedAt = now, updatedAt = now)
    }

    suspend fun delete(id: String) {
        edit { it.removeAll { favorite -> favorite.id == id } }
    }

    private suspend fun update(id: String, transform: (MealTemplate) -> MealTemplate) = edit { favorites ->
        val index = favorites.indexOfFirst { it.id == id }
        if (index >= 0) favorites[index] = transform(favorites[index])
    }

    // Called under the mutex. Surface read failures so a corrupt file is never silently overwritten.
    private fun load(): List<MealTemplate> = state.value ?: run {
        val rows = if (file.exists()) json.decodeFromString<List<MealTemplate>>(file.readText()) else emptyList()
        rows.sortedWith(order).also { state.value = it }
    }

    private suspend fun <T> edit(change: (MutableList<MealTemplate>) -> T): T = withContext(ioDispatcher) {
        lock.withLock {
            val current = load()
            val next = current.toMutableList()
            val result = change(next)
            if (next != current) {
                persist(next)
                state.value = next.sortedWith(order)
            }
            result
        }
    }

    // Write beside the destination for an atomic rename before publishing the new list.
    private fun persist(next: List<MealTemplate>) {
        file.parentFile?.mkdirs()
        val temp = file.resolveSibling("${file.name}.tmp")
        try {
            temp.writeText(json.encodeToString(next))
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temp.delete()
        }
    }
}
