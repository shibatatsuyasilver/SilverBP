package com.silverbp.android.ui.sync

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.BuildConfig
import com.silverbp.android.R
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.PeerSyncRunner
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.SyncCoordinator
import com.silverbp.android.sync.pairing.PairingKeyStore
import com.silverbp.android.sync.pairing.PairingService
import com.silverbp.android.sync.pairing.QrPairingPayload
import com.silverbp.android.sync.transport.NsdDiscovery
import com.silverbp.android.sync.transport.StreamFrameChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.net.Socket

/**
 * Drives the pairing flow as a state machine. UI observes [state] and
 * dispatches user intents via [onShowQrTapped] / [onScanned] / [onConfirmSas].
 *
 * Mirrors iOS `SyncPairingSheet` behaviour: pick a role → run Noise XK
 * over LAN → display 6-digit SAS → wait for visual confirmation → persist.
 */
class PairingViewModel(
    private val context: Context,
    private val coordinator: SyncCoordinator,
    private val pairingService: PairingService,
    private val pairingKeyStore: PairingKeyStore,
    private val localDeviceId: String,
) : ViewModel() {

    sealed interface State {
        data object Picker : State
        data class ShowingQr(
            val qrUrl: String,
            val statusText: String,
        ) : State
        data object Scanning : State
        data class ConfirmingSas(
            val outcome: PairingService.HandshakeOutcome,
            val asJoiner: Boolean,
        ) : State
        data class Syncing(val peerDeviceId: String) : State
        data class Done(val peerDeviceId: String) : State
        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Picker)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Already-paired peers — drives the "sync now" / unpair list on the picker. */
    val pairedDevices: StateFlow<List<com.silverbp.android.core.db.SyncDeviceEntity>> =
        ServiceLocator.database.syncDao().devicesFlow()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var activeJob: Job? = null
    private var cleanupJob: Job? = null
    private var discovery: NsdDiscovery? = null
    @Volatile private var activeSocket: Socket? = null

    fun onShowQrTapped() {
        dlog("Show QR requested")
        cancelActive()
        val payload = QrPairingPayload(
            publicKey = coordinator.staticPublicKey,
            bonjourServiceName = localDeviceId,
            deviceId = localDeviceId,
        )
        _state.value = State.ShowingQr(
            qrUrl = payload.toUrl(),
            statusText = context.getString(R.string.pairing_status_starting_lan),
        )
        activeJob = viewModelScope.launch {
            cleanupJob?.join()
            try {
                val nsd = NsdDiscovery(context)
                discovery = nsd
                val fp = sha256Fingerprint(coordinator.staticPublicKey)
                dlog("Show: start advertising")
                withContext(Dispatchers.IO) {
                    nsd.startAdvertising(localDeviceId, fp)
                }
                dlog("Show: NSD registered; awaiting incoming TCP connection")
                _state.update {
                    State.ShowingQr(payload.toUrl(), context.getString(R.string.pairing_status_waiting_scan))
                }
                val socket = withContext(Dispatchers.IO) { nsd.acceptIncoming().also { activeSocket = it } }
                dlog("Show: incoming connection")
                _state.update { State.ShowingQr(payload.toUrl(), context.getString(R.string.pairing_status_handshake)) }
                val channel = StreamFrameChannel(
                    socket.getInputStream(),
                    socket.getOutputStream(),
                )
                val outcome = withContext(Dispatchers.IO) {
                    withTimeout(30_000) { pairingService.runHandshakeAsQrShower(channel) }
                }
                dlog("Show: handshake completed")
                _state.value = State.ConfirmingSas(outcome, asJoiner = false)
            } catch (t: Throwable) {
                if (isActiveCancelled(t)) {
                    throw t
                } else {
                    Log.e(TAG, "Show: pairing failed")
                    _state.value = State.Error(context.getString(R.string.pairing_err_failed, "—"))
                }
            } finally {
                runCatching { discovery?.stop() }
                discovery = null
                if (_state.value !is State.ConfirmingSas) closeActiveSocket()
            }
        }
    }

    fun onScanQrTapped() {
        cancelActive()
        _state.value = State.Scanning
    }

    /** Called by the Compose camera analyzer when it has decoded a URL. */
    fun onScanned(url: String) {
        if (_state.value !is State.Scanning) {
            Log.w(TAG, "QR scan ignored outside scanning state")
            return
        }
        dlog("onScanned: QR scanned")
        cancelActive()
        _state.value = State.Syncing("")
        activeJob = viewModelScope.launch {
            cleanupJob?.join()
            try {
                val qr = QrPairingPayload.parse(url)
                require(qr.deviceId != localDeviceId)
                dlog("Scan: QR parsed")
                val nsd = NsdDiscovery(context)
                discovery = nsd
                nsd.startBrowsing()
                dlog("Scan: browsing started; awaiting peer")
                val peer = withContext(Dispatchers.IO) {
                    var candidate = nsd.waitForPeer()
                    while (candidate.deviceId != qr.deviceId) candidate = nsd.waitForPeer()
                    candidate
                }
                dlog("Scan: matching peer discovered")
                val socket = withContext(Dispatchers.IO) { nsd.connect(peer).also { activeSocket = it } }
                dlog("Scan: TCP connected; running Noise handshake as joiner")
                val channel = StreamFrameChannel(
                    socket.getInputStream(),
                    socket.getOutputStream(),
                )
                val outcome = withContext(Dispatchers.IO) {
                    withTimeout(30_000) { pairingService.runHandshakeAsJoiner(
                        channel = channel,
                        localDeviceId = localDeviceId,
                        scannedQR = qr,
                    ) }
                }
                dlog("Scan: handshake completed")
                _state.value = State.ConfirmingSas(outcome, asJoiner = true)
            } catch (t: Throwable) {
                if (isActiveCancelled(t)) {
                    throw t
                } else {
                    Log.e(TAG, "Scan: pairing failed")
                    _state.value = State.Error(context.getString(R.string.pairing_err_failed, "—"))
                }
            } finally {
                runCatching { discovery?.stop() }
                discovery = null
                if (_state.value !is State.ConfirmingSas) closeActiveSocket()
            }
        }
    }

    fun onConfirmSas(matched: Boolean) {
        val current = _state.value
        if (current !is State.ConfirmingSas) return
        if (!matched) {
            cancelActive()
            _state.value = State.Picker
            return
        }
        try {
            pairingService.confirmAndPersist(current.outcome)
        } catch (t: Throwable) {
            cancelActive()
            _state.value = State.Error(context.getString(R.string.pairing_err_save, "—"))
            return
        }
        // Pairing establishes identity only. Exchange any existing care consent;
        // a new peer receives no clinical data until both users authorize it.
        _state.value = State.Syncing(current.outcome.peerDeviceId)
        activeJob = viewModelScope.launch {
            try {
                dlog("InitialSync: starting round")
                val db = ServiceLocator.database
                val syncDao = db.syncDao()
                val peerId = current.outcome.peerDeviceId
                ServiceLocator.careGrantRepository.rememberPeer(peerId, current.outcome.peerStaticPub)
                // Shared wiring with background re-sync — see [LanSyncAdapters].
                val source = com.silverbp.android.sync.LanSyncAdapters.buildSource(peerId, current.outcome.peerStaticPub)
                val sink = com.silverbp.android.sync.LanSyncAdapters.buildSink(peerId, current.outcome.peerStaticPub)
                withContext(Dispatchers.IO) {
                    withTimeout(30_000) { pairingService.runInitialSyncRound(
                        localDeviceId = localDeviceId,
                        clock = coordinator.clock,
                        source = source,
                        sink = sink,
                        // Seed from + persist this peer's incremental watermark so
                        // repeat syncs ship only new records; orphan-deferral in
                        // SyncSession keeps advancing it safe. (QA #4 / P1-18)
                        getLocalLastHlcSeen = {
                            syncDao.device(peerId)?.lastHlcSeen?.let(::Hlc) ?: Hlc.ZERO
                        },
                        updateLocalLastHlcSeen = { hlc ->
                            syncDao.touchDevice(peerId, System.currentTimeMillis(), hlc.packed)
                        },
                    ) }
                }
                _state.value = State.Done(current.outcome.peerDeviceId)
            } catch (t: Throwable) {
                if (isActiveCancelled(t)) throw t
                Log.e(TAG, "InitialSync: failed")
                _state.value = State.Error(context.getString(R.string.pairing_err_sync_after, "—"))
            } finally {
                closeActiveSocket()
                withContext(NonCancellable) { pairingService.cancelPendingHandshake() }
            }
        }
    }

    /**
     * Re-sync with an already-paired peer — no QR / SAS. Both devices tap this
     * around the same time so they rendezvous (deterministic role in
     * [PeerSyncRunner]). Reuses the trusted stored key; reuses the same tested
     * SyncSession/LWW/orphan path as pairing, so it can only converge data.
     */
    fun syncNow(device: SyncDeviceEntity) {
        cancelActive()
        _state.value = State.Syncing(device.deviceId)
        activeJob = viewModelScope.launch {
            cleanupJob?.join()
            val ok = withContext(Dispatchers.IO) {
                runCatching { PeerSyncRunner(context, localDeviceId).syncWithPeer(device) }
                    .getOrDefault(false)
            }
            _state.value = if (ok) {
                State.Done(device.deviceId)
            } else {
                State.Error(context.getString(R.string.pairing_err_sync_after, "—"))
            }
        }
    }

    /** Remove a paired peer so it no longer syncs or appears in the list. */
    fun forgetPeer(device: SyncDeviceEntity) {
        cancelActive()
        activeJob = viewModelScope.launch {
            cleanupJob?.join()
            withContext(NonCancellable + Dispatchers.IO) {
                ServiceLocator.careGrantRepository.forgetPeer(device.deviceId)
                pairingKeyStore.forget(device.deviceId)
            }
        }
    }

    fun onDismissError() {
        cancelActive()
        _state.value = State.Picker
    }

    override fun onCleared() {
        cancelActive()
        runCatching { discovery?.stop() }
    }

    private fun cancelActive() {
        val previous = activeJob
        previous?.cancel()
        activeJob = null
        runCatching { discovery?.stop() }
        discovery = null
        closeActiveSocket()
        val earlierCleanup = cleanupJob
        // Close socket I/O before joining, and finish cleanup even when this ViewModel is cleared.
        cleanupJob = viewModelScope.launch(NonCancellable, start = CoroutineStart.UNDISPATCHED) {
            earlierCleanup?.join()
            previous?.join()
            pairingService.cancelPendingHandshake()
        }
    }

    private fun closeActiveSocket() {
        runCatching { activeSocket?.close() }
        activeSocket = null
    }

    private fun isActiveCancelled(t: Throwable): Boolean =
        t is CancellationException && t !is TimeoutCancellationException

    /**
     * Debug-only pairing diagnostics. Pairing traces carry sensitive material —
     * SAS codes, the QR URL (which embeds the peer's static pubkey + device id),
     * and LAN host/port — that must never reach a release logcat (QA #7). Release
     * builds drop these entirely; failures still surface via Log.e (no secrets).
     */
    private fun dlog(msg: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, msg)
    }

    companion object {
        private const val TAG = "PairingVM"
    }

    private fun sha256Fingerprint(pub: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(pub)
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private inline fun MutableStateFlow<State>.update(transform: (State) -> State) {
        value = transform(value)
    }

    /**
     * Factory that pulls dependencies from [ServiceLocator]. Compose code
     * uses `viewModel { factory }` to reach an instance scoped to the
     * pairing screen lifecycle.
     */
    class Factory(private val context: Context) :
        androidx.lifecycle.ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val coordinator = ServiceLocator.syncCoordinator
            val pairingService = PairingService(ServiceLocator.pairingKeyStore)
            @Suppress("UNCHECKED_CAST")
            return PairingViewModel(
                context = context.applicationContext,
                coordinator = coordinator,
                pairingService = pairingService,
                pairingKeyStore = ServiceLocator.pairingKeyStore,
                localDeviceId = ServiceLocator.syncDeviceId,
            ) as T
        }
    }
}
