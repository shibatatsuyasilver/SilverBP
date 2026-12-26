package com.silverbp.android.strength

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.Executor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A private draft, kept out of the workout history and device backups. Write in the
 * same directory so interruption during a write leaves the previous snapshot intact.
 * Never report exception messages here, as JSON errors can contain user input.
 */
class StrengthCheckpointStore(
    private val file: File,
    /** Use a serial executor so even rapid set and note edits commit in order. */
    private val writer: Executor = Executor { it.run() },
) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val pending = File(file.parentFile, "${file.name}.tmp")

    @Volatile private var generation = 0L

    fun save(live: StrengthWorkoutLive) {
        val current = generation
        writer.execute { write(live, current) }
    }

    @Synchronized
    private fun write(live: StrengthWorkoutLive, current: Long) {
        if (current != generation) return
        try {
            file.parentFile?.mkdirs()
            pending.writeText(json.encodeToString(live))
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: Exception) {
            pending.delete()
        }
    }

    @Synchronized
    fun load(): StrengthWorkoutLive? = runCatching {
        if (!file.isFile) return null
        json.decodeFromString<StrengthWorkoutLive>(file.readText()).takeIf { live ->
            live.id.isNotBlank() && live.currentIndex in live.exercises.indices &&
                live.runState != StrengthRunState.Idle &&
                (live.runState == StrengthRunState.Finished) == (live.endedAtMillis != null) &&
                live.exercises.distinctBy { it.exercise.id }.size == live.exercises.size &&
                live.exercises.all { block ->
                    val plan = block.plan
                    (plan == null || (plan.exerciseId == block.exercise.id && plan.isValid())) &&
                        block.sets.all { it.exerciseId == block.exercise.id }
                }
        }
    }.getOrNull()

    @Synchronized
    fun clear() {
        // Do not return from discard/save with a stale draft, even when edits are queued.
        generation++
        file.delete()
        pending.delete()
    }
}
