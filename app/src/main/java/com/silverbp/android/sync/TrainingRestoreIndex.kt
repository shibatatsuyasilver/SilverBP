package com.silverbp.android.sync

import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import java.time.LocalDate

/** Short-lived identity and revision index. Preview and apply use exactly the same
 * owner mapping, parent checks and collision resolution. No notes or health values. */
internal class TrainingRestoreIndex {
    private data class Week(val owner: String, val monday: String, val revision: Int, val status: String)
    private data class Task(val parent: String, val type: String, var credited: Boolean)

    private val weeks = mutableMapOf<String, Week>()
    private val slots = mutableMapOf<Pair<String, String>, MutableMap<Int, String>>()
    private val tasks = mutableMapOf<String, Task>()
    private val matches = mutableMapOf<String, String>()

    fun putWeek(id: String, owner: String, monday: String, revision: Int, status: String) {
        weeks[id] = Week(owner, monday, revision, status)
        slots.getOrPut(owner to monday) { mutableMapOf() }[revision] = id
    }

    fun removeWeek(id: String) {
        val week = weeks.remove(id) ?: return
        slots[week.owner to week.monday]?.remove(week.revision)
    }

    fun putTask(id: String, parent: String, type: String, status: String) {
        tasks[id] = Task(parent, type, status == "completed" || status == "partial")
    }

    fun removeTask(id: String) {
        tasks.remove(id)
    }

    fun archivedTask(id: String): Boolean = weeks[tasks[id]?.parent]?.status == "superseded"

    fun putMatch(id: String, taskId: String) {
        matches[id] = taskId
    }

    /** Mirror TrainingWorkoutCleanup.clearTrainingCredit before the link disappears. */
    fun removeMatch(id: String, version: String?, taskVersions: MutableMap<String, String>?) {
        val taskId = matches.remove(id) ?: return
        val task = tasks[taskId] ?: return
        val current = taskVersions?.get(taskId) ?: return
        if (task.credited && version != null && current < version) {
            task.credited = false
            taskVersions[taskId] = version
        }
    }

    fun resolve(record: SyncRecord, source: String, owner: String, withdrawCredit: Boolean = false): SyncRecord? {
        if (record.isTombstone) return when (record.type) {
            TRAINING_PROFILE -> record.takeIf { it.pk == source }?.copy(pk = owner)
            TRAINING_CHECKIN -> record.takeIf { it.pk.startsWith("$source:") }
                ?.copy(pk = owner + record.pk.removePrefix(source))
            else -> record
        }
        return when (record.type) {
            TRAINING_PROFILE -> TrainingProfileSyncMapper.decode(record)?.takeIf { it.ownerId == source }?.let {
                TrainingProfileSyncMapper.encode(it.copy(ownerId = owner, id = owner), record.hlc)
            }
            TRAINING_FEEDBACK -> TrainingFeedbackSyncMapper.decode(record)?.takeIf { it.ownerId == source }?.let {
                TrainingFeedbackSyncMapper.encode(it.copy(ownerId = owner), record.hlc)
            }
            TRAINING_CHECKIN -> TrainingCheckinSyncMapper.decode(record)?.takeIf { it.ownerId == source }?.let {
                TrainingCheckinSyncMapper.encode(it.copy(ownerId = owner, id = "$owner:${it.localDate}"), record.hlc)
            }
            TRAINING_WEEK -> resolveWeek(record, source, owner)
            TRAINING_TASK_DETAIL -> {
                val task = TrainingTaskDetailSyncMapper.decode(record) ?: return null
                val week = weeks[task.trainingWeekId] ?: return null
                if (week.owner != owner || tasks[task.taskId]?.parent?.let { it != task.trainingWeekId } == true) {
                    return null
                }
                val monday = LocalDate.parse(week.monday)
                if (LocalDate.parse(task.effectiveDate) !in monday..monday.plusDays(6)) return null
                if (withdrawCredit && (task.statusRaw == "completed" || task.statusRaw == "partial")) {
                    TrainingTaskDetailSyncMapper.encode(task.copy(statusRaw = "planned"), record.hlc)
                } else record
            }
            TRAINING_TASK_SESSION -> {
                val link = TrainingTaskSessionSyncMapper.decode(record) ?: return null
                val task = tasks[link.taskId] ?: return null
                record.takeIf { task.type == link.sessionType && weeks[task.parent]?.owner == owner }
            }
            else -> error("Expected a training record")
        }
    }

    /** Independent installations can allocate the same revision number. Keep both
     * snapshots and their task IDs. Confirming Merge retains the local official week,
     * while Replace starts with an empty index and adopts the backup's plan. */
    private fun resolveWeek(record: SyncRecord, source: String, owner: String): SyncRecord? {
        val week = TrainingWeekSyncMapper.decode(record)?.takeIf { it.ownerId == source } ?: return null
        val monday = week.weekStartLocalDate
        val previous = weeks[week.id]
        if (previous != null && (previous.owner != owner || previous.monday != monday)) return null
        val revisions = slots[owner to monday].orEmpty()
        val revision = previous?.revision ?: if (week.revision in revisions) {
            val last = revisions.keys.max()
            if (last >= Int.MAX_VALUE - 1) return null
            last + 1
        } else week.revision
        val conflict = revisions.values.any { id ->
            val status = weeks[id]?.status
            id != week.id && when (week.statusRaw) {
                "accepted", "completed" -> status == "accepted" || status == "completed"
                "draft" -> status == "draft"
                else -> false
            }
        }
        val status = if (conflict) "superseded" else week.statusRaw
        return TrainingWeekSyncMapper.encode(
            week.copy(ownerId = owner, revision = revision, statusRaw = status), record.hlc,
        )
    }
}
