package com.silverbp.android.exercise

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.silverbp.android.training.WorkoutStartCoordinator
import java.time.Instant

/**
 * Thin facade over [LocationTrackingService] + [ExerciseSessionLiveStore] that
 * the UI uses to drive a session. Doesn't hold state itself — the LiveStore is
 * the single source of truth.
 */
class ExerciseController(
    private val context: Context,
    private val liveStore: ExerciseSessionLiveStore,
) {
    /** Only the foreground confirmation UI can authorize a transition to Running. */
    fun start(clearance: WorkoutStartCoordinator.Clearance, preBpReadingId: String?) {
        val kind = requireNotNull(clearance.activity)
        if (liveStore.flow.value != null) return
        liveStore.start(kind, Instant.now(), stepBaseline = null, preBpReadingId = preBpReadingId)
        sendAction(LocationTrackingService.ACTION_ATTACH)
    }

    fun pause() {
        liveStore.pause()
        liveStore.persist()
    }

    fun resume(clearance: WorkoutStartCoordinator.Clearance, sessionId: java.util.UUID) {
        val live = liveStore.flow.value ?: return
        if (live.id != sessionId || live.kind != clearance.activity) return
        liveStore.resume()
        liveStore.persist()
        sendAction(LocationTrackingService.ACTION_ATTACH)
    }

    /**
     * Stops the underlying service and returns a snapshot of the session at
     * the moment of stop. The snapshot lives in the LiveStore until the
     * Summary screen calls [discard] or persists via the repository (which
     * also clears the LiveStore).
     */
    fun stop(): Pair<ExerciseSession, List<RoutePoint>>? {
        val snapshot = liveStore.snapshotAndFinish(Instant.now())
        sendAction(LocationTrackingService.ACTION_STOP)
        return snapshot
    }

    fun discard() {
        sendAction(LocationTrackingService.ACTION_STOP)
        liveStore.clear()
    }

    /** A persisted session orphaned by a process kill, or null. */
    fun recoverableCheckpoint(): SessionLive? = liveStore.recoverableCheckpoint()

    /**
     * Resume an orphaned [live] session (already loaded off the main thread):
     * re-seat it into the LiveStore (Paused) and re-attach the foreground
     * service. The session screen then shows it; the user taps Resume to keep
     * going.
     *
     * Finished 檢查點(摘要頁儲存前被殺)只是等待儲存的成品:不重啟
     * GPS/前景服務(也就不需要位置權限),呼叫端直接導向摘要頁儲存即可。
     */
    fun restore(live: SessionLive) {
        liveStore.restore(live)
        if (live.runState == RunState.Finished) return
        sendAction(LocationTrackingService.ACTION_ATTACH)
    }

    /** Drop an orphaned checkpoint the user chose not to resume. */
    fun discardCheckpoint() = liveStore.clear()

    private fun sendAction(actionName: String) {
        val intent = Intent(context, LocationTrackingService::class.java).apply {
            action = actionName
        }
        ContextCompat.startForegroundService(context, intent)
    }
}
