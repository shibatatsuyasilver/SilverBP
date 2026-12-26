package com.silverbp.android.nutrition

import com.silverbp.android.core.db.FoodLogDao
import com.silverbp.android.core.db.FoodLogEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Mirrors FoodLogDao's inclusive bounds and sort orders. */
internal class FakeFoodLogDao : FoodLogDao {
    private val rows = MutableStateFlow<Map<String, FoodLogEntity>>(emptyMap())

    override fun observeAll() = rows.map { values -> values.values.sortedByDescending { it.timestamp } }
    override fun observeRange(from: Long, to: Long) =
        observeAll().map { values -> values.filter { it.timestamp in from..to } }

    override suspend fun findById(id: String) = rows.value[id]
    override suspend fun all() = rows.value.values.sortedBy { it.timestamp }
    override suspend fun rangeOnce(from: Long, to: Long) = all().filter { it.timestamp in from..to }
    override suspend fun count() = rows.value.size
    override suspend fun findUnmirrored() = all().filter { it.hcRecordId == null }

    override suspend fun insert(r: FoodLogEntity) {
        rows.value = rows.value + (r.id to r)
    }

    override suspend fun update(r: FoodLogEntity) {
        if (r.id in rows.value) insert(r)
    }

    override suspend fun delete(id: String) {
        rows.value = rows.value - id
    }
}
