package com.silverbp.android.ui.exercise

import android.content.ContextWrapper
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.analytics.WorkoutBpStatus
import com.silverbp.android.analytics.toBpSession
import com.silverbp.android.coach.BpWorkoutAssociationRepository
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.BpRepositoryTest.FakeBpDao
import com.silverbp.android.core.BpRepositoryTest.FakeMemberDao
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.core.db.FakeBpWorkoutAssociationDao
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseRepository
import com.silverbp.android.exercise.ExerciseRepositoryTest.FakeExerciseDao
import com.silverbp.android.exercise.ExerciseSessionLiveStore
import com.silverbp.android.exercise.HealthConnectExerciseBridge
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.StrengthCheckpointStore
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.strength.WorkoutTemplateExercise
import com.silverbp.android.ui.strength.WorkoutSessionViewModel
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutRepository
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeLibraryDao
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeStrengthDao
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.ui.strength.WorkoutSummaryViewModel
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WorkoutBpSummaryViewModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val start = Instant.parse("2025-06-01T12:00:00Z")
    private val stop = start.plusSeconds(1200)
    private val owner = UUID.randomUUID().toString()
    private val rows = FakeBpDao()
    private val bp = BpRepository(rows, MemberRepository(FakeMemberDao().apply { seedOwner(owner) }))
    private val links = FakeBpWorkoutAssociationDao()
    private val cardio = FakeExerciseDao()
    private val strength = FakeStrengthDao()
    private val clock = object : LocalSyncWriter {
        private var next = 1L
        override fun nextHlc() = Hlc.of(next++, 0, 1L).packed
        override suspend fun delete(type: SyncEntityType, pk: String) = error("unused")
        override suspend fun stamp(type: SyncEntityType, pk: String) = error("unused")
    }
    private val associations = BpWorkoutAssociationRepository(
        dao = links,
        localSync = clock,
        ownerId = bp::ownerId,
        findWorkout = { id, type ->
            if (type == "cardio") cardio.findById(id)?.toDomain()?.toBpSession()
            else strength.sessionById(id)?.toDomain(emptyList(), emptyMap())?.toBpSession()
        },
        inTransaction = { it() },
    )

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun add(time: Instant, memberId: String = owner): String {
        val row = BpReading(systolic = 115, diastolic = 80, memberId = memberId, timestamp = time).toEntity()
        rows.seed(row)
        links.readings.add(row)
        return row.id
    }

    private fun cardioSummary(store: ExerciseSessionLiveStore) = ExerciseSummaryViewModel(
        ExerciseRepository(cardio, HealthConnectExerciseBridge(ContextWrapper(null))),
        store, bp, associations,
    )

    @Test fun cardioPreservesGateChoiceAndStopTimeThroughCaptureAndSave() = runTest {
        val chosen = add(start.minusSeconds(900))
        add(start.minusSeconds(60))
        val live = ExerciseSessionLiveStore()
        live.start(ActivityKind.Running, start, null, preBpReadingId = chosen)
        val workout = live.snapshotAndFinish(stop)!!.first
        add(stop.minusMillis(1))
        add(stop, UUID.randomUUID().toString())
        val vm = cardioSummary(live)
        val draft = requireNotNull(vm.pairing)
        val initial = draft.state.first()
        assertEquals(stop, vm.session?.endedAt)
        assertEquals(chosen, initial.comparison.pre?.bpReadingId)
        assertTrue(initial.postCandidates.isEmpty())
        assertEquals(WorkoutBpStatus.PreOnly, initial.comparison.status)

        val captured = add(stop.plusSeconds(12 * 60))
        val paired = draft.state.first().comparison
        assertEquals(WorkoutBpStatus.Complete, paired.status)
        assertEquals(12L, paired.postOffsetMinutes)
        assertTrue(links.listAll().isEmpty())
        val done = CompletableDeferred<Unit>()
        vm.save("note") { done.complete(Unit) }
        done.await()
        assertNull(live.flow.value)
        assertFalse(draft.pairingSkipped)
        assertEquals(stop.toEpochMilli(), cardio.findById(workout.id.toString())?.endedAt)
        val saved = links.forSession(workout.id.toString())
        assertEquals(mapOf(PRE to chosen, POST to captured), saved.associate { it.contextType to it.bpReadingId })
    }

    @Test fun strengthResavingDifficultyDoesNotShiftStopTimeOrReviveAnUnlinkedPre() = runTest {
        val live = StrengthWorkoutLiveStore()
        val pre = add(start)
        live.start(emptyList(), start.toEpochMilli(), pre)
        val workout = live.snapshotAndFinish(stop.toEpochMilli())!!
        add(stop.minusSeconds(30))
        val vm = WorkoutSummaryViewModel(
            StrengthWorkoutRepository(strength, FakeLibraryDao(), clock), live, bp, associations,
        )
        val draft = requireNotNull(vm.pairing)
        assertTrue(draft.state.first().postCandidates.isEmpty())
        val first = add(stop)
        assertEquals(first, draft.state.first().comparison.post?.bpReadingId)
        draft.select(PRE, null)
        draft.select(POST, null)
        val replacement = add(stop.plusSeconds(300))
        assertEquals(WorkoutBpStatus.Unpaired, draft.state.first().comparison.status)
        draft.select(POST, replacement)
        val picked = draft.state.first()
        assertEquals(WorkoutBpStatus.PostOnly, picked.comparison.status)
        assertEquals(listOf(first, replacement), picked.postCandidates.map { it.bpReadingId })

        val done = CompletableDeferred<Unit>()
        vm.save(DifficultyFeedback.JustRight) { done.complete(Unit) }
        done.await()
        assertEquals(stop.toEpochMilli(), strength.sessionById(workout.id)?.endedAt)
        val link = links.forSession(workout.id).single()
        assertEquals(POST, link.contextType)
        assertEquals(replacement, link.bpReadingId)
    }

    @Test fun recoveredTemplatePairsAtOriginalBoundariesAndClearsOnlyAfterSummarySave() = runTest {
        val checkpoint = StrengthCheckpointStore(folder.newFile())
        val pre = add(start.minusSeconds(60))
        val catalog = StrengthSeed.items.take(2)
        val template = WorkoutTemplate(
            name = "First",
            exercises = catalog.map { WorkoutTemplateExercise(exerciseId = it.id, plannedSets = 1) },
        )
        val store = StrengthWorkoutLiveStore(checkpoint) { start.toEpochMilli() }
        assertTrue(store.start(template, catalog, preBpReadingId = pre))
        WorkoutSessionViewModel(store).addSet(catalog.first().id, 8, null)
        add(start.plusSeconds(10))
        val recovered = StrengthWorkoutLiveStore(checkpoint) { stop.toEpochMilli() }
        recovered.resume(null)
        WorkoutSessionViewModel(recovered).finish()
        val post = add(stop.plusSeconds(60))
        val summary = StrengthWorkoutLiveStore(checkpoint) { stop.plusSeconds(120).toEpochMilli() }
        val vm = WorkoutSummaryViewModel(
            StrengthWorkoutRepository(strength, FakeLibraryDao(), clock), summary, bp, associations,
        )
        val id = requireNotNull(vm.live).id
        assertEquals(50, vm.adherence?.completionPercent)
        assertEquals(template.id, checkpoint.load()?.templateId)
        val done = CompletableDeferred<Unit>()
        vm.save(DifficultyFeedback.JustRight) { done.complete(Unit) }
        done.await()
        val row = requireNotNull(strength.sessionById(id))
        assertEquals(template.name, row.templateNameSnapshot)
        assertEquals(2, row.plannedSetsTotal)
        assertEquals(stop.toEpochMilli(), row.endedAt)
        assertEquals(mapOf(PRE to pre, POST to post), links.forSession(id).associate { it.contextType to it.bpReadingId })
        assertNull(checkpoint.load())
        assertNull(summary.flow.value)
    }

    @Test fun summarySelectionsIncludingExplicitUnlinkSurviveInterruptionUntilDiscard() = runTest {
        val checkpoint = StrengthCheckpointStore(folder.newFile())
        val live = StrengthWorkoutLiveStore(checkpoint)
        live.start(StrengthSeed.items.first(), start.toEpochMilli(), add(start))
        live.snapshotAndFinish(stop.toEpochMilli())
        add(stop)
        val selectedPost = add(stop.plusSeconds(60))
        val repo = StrengthWorkoutRepository(strength, FakeLibraryDao(), clock)
        val initial = WorkoutSummaryViewModel(repo, live, bp, associations)
        val pairing = requireNotNull(initial.pairing)
        pairing.select(PRE, null)
        pairing.select(POST, selectedPost)
        initial.selectDifficulty(DifficultyFeedback.TooHard)
        val restored = WorkoutSummaryViewModel(repo, StrengthWorkoutLiveStore(checkpoint), bp, associations)
        val comparison = requireNotNull(restored.pairing).state.first().comparison
        assertNull(comparison.pre)
        assertEquals(selectedPost, comparison.post?.bpReadingId)
        assertEquals(DifficultyFeedback.TooHard, restored.live?.difficulty)
        restored.discard {}
        assertNull(checkpoint.load())
        assertTrue(links.listAll().isEmpty())
        assertEquals(0, strength.count())
    }

    @Test fun staleGateChoiceDoesNotBlockPostAndIsReportedAfterSaving() = runTest {
        val live = ExerciseSessionLiveStore()
        val relative = add(start, UUID.randomUUID().toString())
        val post = add(stop)
        live.start(ActivityKind.Cycling, start, null, preBpReadingId = relative)
        live.snapshotAndFinish(stop)
        val vm = cardioSummary(live)
        val draft = requireNotNull(vm.pairing)
        val current = draft.state.first()
        assertTrue(current.invalidPre)
        assertEquals(WorkoutBpStatus.PostOnly, current.comparison.status)
        val done = CompletableDeferred<Unit>()
        vm.save("") { done.complete(Unit) }
        done.await()
        assertTrue(draft.pairingSkipped)
        assertEquals(post, links.listAll().single().bpReadingId)
    }

    @Test fun discardingNeverWritesDraftAssociations() = runTest {
        val live = ExerciseSessionLiveStore()
        add(start)
        add(stop)
        live.start(ActivityKind.Walking, start, null)
        live.snapshotAndFinish(stop)
        val vm = cardioSummary(live)
        assertEquals(WorkoutBpStatus.Complete, vm.pairing?.state?.first()?.comparison?.status)
        vm.discard {}
        assertNull(live.flow.value)
        assertEquals(0, cardio.count())
        assertTrue(links.listAll().isEmpty())
    }

    @Test fun savedSheetNeverAutoLinksAndCanRepairAnOldMidWorkoutPost() {
        val workout = WorkoutBpSession("workout", "strength", null, start, stop)
        val before = BpReading(systolic = 125, diastolic = 80, memberId = owner, timestamp = start)
        val during = before.copy(id = UUID.randomUUID(), timestamp = stop.minusMillis(1))
        val after = before.copy(id = UUID.randomUUID(), timestamp = stop)
        val future = before.copy(id = UUID.randomUUID(), timestamp = stop.plusMillis(1))
        val invalid = BpWorkoutAssociationEntity("a", during.id.toString(), workout.id, "strength", POST, 1)
        fun sheet(vararg links: BpWorkoutAssociationEntity) = WorkoutBpPairingState.build(
            WorkoutBpComparisonEngine(owner, listOf(before, during, after, future), links.toList()),
            workout, now = stop,
        )
        val state = sheet(invalid)
        assertTrue(state.invalidPost)
        assertNull(state.comparison.post)
        assertTrue(state.preCandidates.isEmpty())
        assertEquals(after.id.toString(), state.postCandidates.single().bpReadingId)
        val repaired = sheet(invalid.copy(bpReadingId = after.id.toString()))
        assertFalse(repaired.invalidPost)
        assertEquals(WorkoutBpStatus.PostOnly, repaired.comparison.status)
        val unlinked = sheet()
        assertEquals(WorkoutBpStatus.Unpaired, unlinked.comparison.status)
        assertEquals(before.id.toString(), unlinked.preCandidates.single().bpReadingId)
    }
}
