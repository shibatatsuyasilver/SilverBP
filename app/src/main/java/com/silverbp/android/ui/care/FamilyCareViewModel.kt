package com.silverbp.android.ui.care

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.care.CareGrantState
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareRecipientKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import com.silverbp.android.reporting.ReportFiles

data class FamilyCareState(
    val members: List<MemberEntity> = emptyList(),
    val devices: List<SyncDeviceEntity> = emptyList(),
    val grants: List<CareGrantState> = emptyList(),
    val now: Long = System.currentTimeMillis(),
    val loading: Boolean = true,
)

class FamilyCareViewModel : ViewModel() {
    private val repository = ServiceLocator.careGrantRepository
    val failed = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    private val ticks = flow {
        var tick = 0
        while (true) {
            if (tick++ % 30 == 0) repository.prune()
            emit(System.currentTimeMillis())
            delay(1_000)
        }
    }
    val state = combine(
        ServiceLocator.database.memberDao().observeActive(),
        ServiceLocator.database.syncDao().devicesFlow(),
        repository.metadataChanges.map { rows -> rows.map(repository::metadata) },
        ticks,
    ) { members, devices, grants, now ->
        FamilyCareState(members, devices, grants, now, loading = false)
    }.catch { error ->
        if (error is CancellationException) throw error
        failed.value = true
        emit(FamilyCareState(loading = false))
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), FamilyCareState())

    fun create(memberId: String, kind: CareRecipientKind, recipientId: String, peerId: String?, types: Set<CareDataType>,
        from: String, through: String, validityDays: Int, onDone: () -> Unit,
    ) = action {
        val zone = ZoneId.systemDefault()
        val start = LocalDate.parse(from).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.parse(through).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        require(validityDays in listOf(1, 7, 30, 90))
        repository.create(memberId, kind, recipientId, peerId, types, start, end,
            System.currentTimeMillis() + validityDays * 86_400_000L)
        withContext(Dispatchers.Main) { onDone() }
    }

    fun revoke(id: String) = action { repository.revoke(id) }
    fun accept(id: String) = action { repository.accept(id) }

    fun export(id: String, onReady: (File) -> Unit) = action {
        val file = ReportFiles.create(ServiceLocator.context.cacheDir, "json")
        try {
            file.outputStream().use { ServiceLocator.backupManager.exportCare(it, id) }
            withContext(Dispatchers.Main) { onReady(file) }
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    private fun action(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        failed.value = false
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { block() } }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed.value = true }
            finally { busy.value = false }
        }
    }
}
