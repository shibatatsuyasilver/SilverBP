package com.silverbp.android.ui.nutrition

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.core.time.localDayFlow
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.nutrition.MealCopyDraft
import com.silverbp.android.nutrition.MealTemplate
import com.silverbp.android.nutrition.MealTemplateRepository
import com.silverbp.android.nutrition.NutritionRepository
import com.silverbp.android.nutrition.recentMeals
import com.silverbp.android.nutrition.yesterdayMeals
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MealHistory(
    val yesterday: List<FoodLog>,
    val recent: List<FoodLog>,
    val all: List<FoodLog>,
)

data class MealCopyUiState(
    val open: Boolean = false,
    val draft: MealCopyDraft? = null,
    val busy: Boolean = false,
    @param:StringRes val notice: Int? = null,
)

class MealCopyViewModel(
    private val repo: NutritionRepository = ServiceLocator.nutritionRepository,
    private val templates: MealTemplateRepository = ServiceLocator.mealTemplateRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModel() {
    private val _state = MutableStateFlow(MealCopyUiState())
    val state = _state.asStateFlow()

    val favorites = templates.observeAll().catch {
        _state.update { it.copy(notice = R.string.quick_favorites_error) }
        emit(emptyList())
    }

    // Refresh at local midnight even without writes. The injected clock
    // determines the exact date and zone for both lists.
    val history = combine(repo.observeAll(), localDayFlow()) { logs, _ ->
        val now = Clock.fixed(clock.instant(), clock.zone)
        MealHistory(yesterdayMeals(logs, now), recentMeals(logs, now), logs)
    }.flowOn(Dispatchers.Default).catch {
        _state.update { it.copy(notice = R.string.quick_history_error) }
        emit(MealHistory(emptyList(), emptyList(), emptyList()))
    }

    val today: LocalDate get() = LocalDate.now(clock)

    fun browse() = show(null)

    fun copyMeal(log: FoodLog) = show(MealCopyDraft.from(log, clock))

    fun useFavorite(template: MealTemplate) =
        show(MealCopyDraft.from(template.toFoodLog(), clock, template.id))

    private fun show(draft: MealCopyDraft?) {
        if (!state.value.busy) _state.value = MealCopyUiState(open = true, draft = draft)
    }

    fun dismiss() {
        if (!state.value.busy) _state.value = MealCopyUiState()
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    fun edit(transform: (MealCopyDraft) -> MealCopyDraft) {
        _state.update { if (it.busy) it else it.copy(draft = it.draft?.let(transform)) }
    }

    fun setMultiplier(value: String) = edit { it.withMultiplier(value) }

    fun addFavorite(log: FoodLog) = changeFavorite { templates.save(log) }

    fun renameFavorite(id: String, name: String) {
        if (name.isNotBlank()) changeFavorite { templates.rename(id, name.trim()) }
    }

    fun removeFavorite(id: String) = changeFavorite { templates.delete(id) }

    private fun changeFavorite(change: suspend () -> Unit) {
        if (state.value.busy) return
        _state.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(notice = R.string.quick_favorites_error) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun save() {
        val current = state.value
        val draft = current.draft ?: return
        if (current.busy || !draft.isValid) return
        if (!_state.compareAndSet(current, current.copy(busy = true, notice = null))) return
        viewModelScope.launch {
            val log = try {
                draft.toFoodLog(clock).also { repo.upsert(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(busy = false, notice = R.string.quick_save_error) }
                return@launch
            }

            // The meal is committed. A local favorite-store failure must never
            // invite a retry of the insert and create a duplicate meal.
            val updated = templates.updateAfterLog(log, draft.saveAsFavorite, draft.templateId)
            _state.value = MealCopyUiState(
                notice = if (updated) R.string.quick_saved else R.string.quick_saved_favorites_error,
            )
        }
    }
}

/** A secondary store failure must leave the primary save successful. */
internal suspend fun MealTemplateRepository.updateAfterLog(
    log: FoodLog,
    favorite: Boolean,
    templateId: String? = null,
): Boolean = try {
    if (favorite) save(log)
    if (templateId != null) markUsed(templateId)
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}
