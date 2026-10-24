package com.silverbp.android.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.silverbp.android.BuildConfig
import com.silverbp.android.core.db.DatabaseUnavailableException
import com.silverbp.android.di.ServiceLocator

/**
 * Periodic background worker that attempts one incremental sync round with each
 * paired device via [PeerSyncRunner]. No paired devices → immediate success
 * (nothing to do). Each peer is attempted independently so one offline peer
 * never blocks another. A missed rendezvous returns success and is handled by
 * the next periodic run. Database migration requests a worker retry.
 *
 * See [PeerSyncRunner] for why the actual LAN rendezvous needs two physical
 * devices to validate.
 */
class LanSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        syncPeers()
    } catch (_: DatabaseUnavailableException) {
        Result.retry()
    }

    private suspend fun syncPeers(): Result {
        ServiceLocator.init(applicationContext)
        val devices = ServiceLocator.database.syncDao().allDevices()
        if (devices.isEmpty()) return Result.success()

        val runner = PeerSyncRunner(applicationContext, ServiceLocator.syncDeviceId)
        for (device in devices) {
            runCatching { runner.syncWithPeer(device) }
                .onFailure {
                    if (it is DatabaseUnavailableException) throw it
                    if (BuildConfig.DEBUG) Log.w(TAG, "sync attempt failed")
                }
        }
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "silverbp.lan_sync"
        private const val TAG = "LanSyncWorker"
    }
}
