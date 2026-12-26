package com.silverbp.android.analytics

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.time.HealthDateRange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Instant
import java.time.ZoneId

/** Each stream uses the same member and date range, including the day sheet's detail rows. */
class MeasurementCoverageRepository(
    private val observeBp: (String, Instant, Instant) -> Flow<List<BpReading>>,
    private val observeGlucose: (String, Instant, Instant) -> Flow<List<GlucoseReading>>,
    private val observeWeight: (String, Instant, Instant) -> Flow<List<WeightReading>>,
) {
    fun observe(
        memberId: String,
        range: HealthDateRange.Custom,
        zone: ZoneId,
    ): Flow<MeasurementReadings> {
        require(memberId.isNotBlank())
        val window = range.window(range.start, zone)
        val from = Instant.ofEpochMilli(window.startInclusive)
        // All three existing observeRange DAOs use inclusive BETWEEN in epoch milliseconds.
        val through = Instant.ofEpochMilli(window.endExclusive - 1)
        return combine(
            observeBp(memberId, from, through),
            observeGlucose(memberId, from, through),
            observeWeight(memberId, from, through),
            ::MeasurementReadings,
        )
    }
}
