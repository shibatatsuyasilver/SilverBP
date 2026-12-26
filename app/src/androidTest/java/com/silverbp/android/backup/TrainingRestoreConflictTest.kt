package com.silverbp.android.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.core.db.StrengthWorkoutSessionEntity
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingTaskSessionEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.sync.engine.SyncEntityType.TRAINING_CHECKIN
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrainingRestoreConflictTest {
    private val date = "2026-06-01"
    private fun week(owner: String, id: String) = TrainingWeekEntity(
        id, owner, "coach", date, "Asia/Taipei", 1, statusRaw = "accepted",
        strengthTargetSets = 3, createdAt = 1, acceptedAt = 2, hlcUpdatedAt = stamp(12),
    )

    private suspend fun RestoreFixture.seedTraining(): String {
        val owner = members.ownerId()
        val dao = db.trainingDao()
        db.strengthWorkoutDao().insertSession(StrengthWorkoutSessionEntity("s", 10, 20, "", null, 1, 2, stamp(10)))
        dao.saveProfile(TrainingProfileEntity(owner, assessmentVersion = 1, gentleMode = true, hlcUpdatedAt = stamp(11)))
        dao.saveCheckin(TrainingCheckinEntity(owner, date, "Asia/Taipei", "tired", fatigueLevel = 6, hlcUpdatedAt = stamp(12)))
        dao.saveFeedback(TrainingFeedbackEntity("strength", "s", sessionRpe = 4, ownerId = owner, hlcUpdatedAt = stamp(13)))
        dao.saveWeek(week(owner, "incoming"))
        dao.saveTasks(listOf(TrainingTaskDetailEntity(
            "task", "incoming", "strength", date, targetSets = 3, statusRaw = "completed", updatedAt = 14,
            hlcUpdatedAt = stamp(14),
        )))
        dao.link(TrainingTaskSessionEntity(
            "task", "strength", "s", matchedSets = 3, matchSourceRaw = "manual", createdAt = 15, hlcUpdatedAt = stamp(15),
        ))
        return owner
    }

    @Test fun authenticatedRestorePreservesEachTableAndNeverCarriesCloudPermission() = runBlocking {
        val (sourceOwner, bytes) = RestoreFixture().use { source ->
            source.seedTraining() to source.exportData()
        }
        for (mode in ImportMode.entries) {
            RestoreFixture().use { target ->
                val local = target.members.ownerId()
                val dao = target.db.trainingDao()
                dao.saveWeek(week(local, "local"))
                val preview = target.preview(bytes).forMode(mode)
                assertTrue(target.trainingCloudConsent)
                for (type in trainingTypes) assertEquals(1, preview.recordCounts[type])
                val result = target.restore(bytes, preview)
                assertEquals(preview.counts, result.counts)
                assertFalse(target.trainingCloudConsent)
                val merge = mode == ImportMode.Merge
                val owner = if (merge) local else sourceOwner
                assertEquals(owner, target.members.ownerId())
                assertTrue(requireNotNull(dao.profile(owner)).gentleMode)
                assertEquals(6, dao.checkin(owner, date)?.fatigueLevel)
                assertEquals(4, dao.feedback(owner, "strength", "s")?.sessionRpe)
                assertEquals(if (merge) 1 else 0, preview.trainingConflicts)
                assertEquals(if (merge) 2 else 1, dao.revisions(owner, date).size)
                assertEquals(if (merge) "local" else "incoming", dao.officialWeeks(owner, date, date).single().id)
                assertEquals("task", dao.tasks(owner, "incoming").single().taskId)
                assertEquals("s", dao.matches("task").single().sessionId)
                val again = target.preview(bytes).merge
                for (type in trainingTypes) assertEquals(mapOf(RestoreDecision.Duplicate to 1), again.counts[type])
                assertEquals(again.counts, target.restore(bytes, again).counts)
            }
        }
    }

    @Test fun omittedCheckinsAndLegacyReplaceAreDisclosedBeforeDeletion() = runBlocking {
        RestoreFixture().use { target ->
            val owner = target.seedTraining()
            val withoutCheckins = target.preview(target.exportData(includeCheckins = false)).replace
            assertNull(withoutCheckins.recordCounts[TRAINING_CHECKIN])
            assertEquals(1, withoutCheckins.trainingRemovals)
            val old = target.legacyBackup()
            val previews = target.preview(old)
            assertEquals(0, previews.merge.trainingRemovals)
            assertEquals(6, previews.replace.trainingRemovals)
            assertNotNull(target.db.trainingDao().profile(owner))
            target.restore(old, previews.replace)
            assertFalse(target.trainingCloudConsent)
            assertNull(target.db.trainingDao().profile(owner))
            assertTrue(target.preview(old).replace.localCounts.keys.none { it in trainingTypes })
        }
    }
}
