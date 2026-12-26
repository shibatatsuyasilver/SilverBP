package com.silverbp.android.core.measurement

import com.silverbp.android.core.BpReading
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Session reads are live projections. All insertions still use the regular BP save path,
 * which validates the next sequence and atomically closes the group on the last reading.
 */
class BpSessionRepository(
    private val rows: (String, String) -> Flow<List<BpReading>>,
    private val openRows: (String) -> Flow<List<BpReading>>,
    private val endSession: suspend (String, String) -> Unit,
) {
    fun observe(memberId: String, sessionId: String): Flow<BpMeasurementSession?> {
        require(memberId.isNotBlank() && sessionId.isNotBlank())
        return rows(memberId, sessionId).map { readings ->
            readings.takeIf { it.isNotEmpty() }?.let(BpSessionCalculator::calculate)?.also {
                require(it.memberId == memberId && it.sessionId == sessionId)
            }
        }.distinctUntilChanged()
    }

    fun observeOpen(memberId: String): Flow<BpMeasurementSession?> {
        require(memberId.isNotBlank())
        return openRows(memberId).map { readings ->
            BpSessionCalculator.calculateOrNull(readings)?.takeIf { it.memberId == memberId && !it.isEnded }
        }.distinctUntilChanged()
    }

    suspend fun finishEarly(memberId: String, session: BpMeasurementSession) {
        require(memberId == session.memberId)
        if (!session.isEnded) endSession(memberId, session.sessionId)
    }
}
