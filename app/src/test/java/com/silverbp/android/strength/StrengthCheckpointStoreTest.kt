package com.silverbp.android.strength

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StrengthCheckpointStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "drafts/workout.json")
    private val catalog = StrengthSeed.items.take(2)
    private val template = WorkoutTemplate(
        name = "Routine",
        exercises = catalog.mapIndexed { i, item ->
            WorkoutTemplateExercise(exerciseId = item.id, orderIndex = i, restSeconds = 45, notes = "cue")
        },
    )

    @Test fun everyMutationIsRecoverableIncludingAPausedTimerAndFinishedDraft() {
        var time = 10_000L
        val checkpoint = StrengthCheckpointStore(file)
        val store = StrengthWorkoutLiveStore(checkpoint) { time }
        assertTrue(store.start(template, catalog, preBpReadingId = "pre"))
        assertEquals(store.flow.value, checkpoint.load())
        val id = catalog.first().id
        val set = SetLog("set", id, 1, 7, 12.5, isCompleted = true)
        store.logSet(id, set)
        time += 5_000L
        store.setCurrentIndex(1)
        store.addNote("draft")
        val recovered = StrengthWorkoutLiveStore(StrengthCheckpointStore(file)) { time }
        assertEquals(store.flow.value, recovered.flow.value)
        assertTrue(recovered.needsResume)
        val pending = requireNotNull(recovered.flow.value)
        assertEquals(40_000L, pending.rest?.remainingMillis(time))
        assertEquals(1, pending.currentIndex)
        assertEquals("pre", pending.preBpReadingId)
        assertFalse(recovered.start(catalog.first()))
        recovered.resume(null)
        assertFalse(recovered.needsResume)
        recovered.pauseRest()
        time += 90_000L
        val paused = StrengthWorkoutLiveStore(checkpoint) { time }
        assertEquals(40_000L, paused.flow.value?.rest?.remainingMillis(time))
        paused.resume("anotherPre")
        paused.logSet(id, set.copy(reps = 8))
        assertEquals(8, checkpoint.load()?.exercises?.first()?.sets?.single()?.reps)
        paused.deleteSet(id, 1)
        assertEquals(0, checkpoint.load()?.totalSets)
        assertNull(checkpoint.load()?.rest)
        paused.logSet(id, set)
        paused.snapshotAndFinish()
        paused.setDifficulty(DifficultyFeedback.JustRight)
        val summary = StrengthWorkoutLiveStore(checkpoint) { time + 999 }
        assertFalse(summary.needsResume)
        assertEquals("anotherPre", summary.flow.value?.preBpReadingId)
        assertEquals(paused.flow.value, summary.flow.value)
        assertEquals(time, summary.flow.value?.endedAtMillis)
        assertNull(summary.flow.value?.rest)
        summary.clear()
        assertNull(checkpoint.load())
        assertFalse(file.exists())
    }

    @Test fun incompleteWriteNeverReplacesTheLastReadableSnapshot() {
        val checkpoint = StrengthCheckpointStore(file)
        val store = StrengthWorkoutLiveStore(checkpoint)
        store.start(catalog.first())
        val before = requireNotNull(store.flow.value)
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText("{")
        assertEquals(before, StrengthCheckpointStore(file).load())
        store.addNote("next")
        assertFalse(temporary.exists())
        assertEquals(before.copy(note = "next"), checkpoint.load())
        store.clear()
        assertNull(StrengthWorkoutLiveStore(checkpoint).flow.value)
    }

    @Test fun clearIsImmediateAndDelayedWritesCannotReviveADiscardedWorkout() {
        val queue = ArrayDeque<Runnable>()
        val checkpoint = StrengthCheckpointStore(file) { queue.addLast(it) }
        val store = StrengthWorkoutLiveStore(checkpoint)
        store.start(catalog.first())
        queue.removeFirst().run()
        assertTrue(file.isFile)
        store.addNote("pending")
        store.clear()
        assertFalse(file.exists())
        store.start(catalog.last())
        queue.removeFirst().run()
        assertNull(checkpoint.load())
        queue.removeFirst().run()
        assertEquals(store.flow.value, checkpoint.load())
    }

    @Test fun missingMalformedAndOutOfBoundsCheckpointsAreIgnored() {
        val checkpoint = StrengthCheckpointStore(file)
        assertNull(checkpoint.load())
        file.parentFile?.mkdirs()
        file.writeText("{")
        assertNull(checkpoint.load())
        val store = StrengthWorkoutLiveStore(checkpoint)
        store.start(catalog.first())
        checkpoint.save(requireNotNull(store.flow.value).copy(currentIndex = -1))
        assertNull(checkpoint.load())
        checkpoint.clear()
        checkpoint.clear()
        assertFalse(file.exists())
    }

    @Test fun anExpiredCountdownIsClearedWhenRestoring() {
        val checkpoint = StrengthCheckpointStore(file)
        val store = StrengthWorkoutLiveStore(checkpoint) { 0L }
        val id = catalog.first().id
        store.start(template, catalog)
        store.logSet(id, SetLog("s", id, 1, 10, isCompleted = true))
        val restored = StrengthWorkoutLiveStore(checkpoint) { 46_000L }
        assertNull(restored.flow.value?.rest)
        assertNull(checkpoint.load()?.rest)
        assertEquals(1, restored.flow.value?.completedSets)
    }
}
