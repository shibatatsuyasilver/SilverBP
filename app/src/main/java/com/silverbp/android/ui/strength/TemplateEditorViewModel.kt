package com.silverbp.android.ui.strength

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.strength.WorkoutTemplateExercise
import com.silverbp.android.strength.WorkoutTemplateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TemplateEditorUiState(
    val draft: WorkoutTemplate? = null,
    val catalog: Map<String, ExerciseCatalogItem> = emptyMap(),
    val rest: String = "",
    val busy: Boolean = false,
    val loadFailed: Boolean = false,
    val saved: Boolean = false,
    @param:StringRes val notice: Int? = null,
) {
    val validRest get() = (rest.toIntOrNull() ?: 0) in 30..300
    val canSave get() = !busy && !saved && validRest && draft?.isValid() == true &&
        draft.exercises.all { it.exerciseId in catalog }
}

class TemplateEditorViewModel(
    private val repo: WorkoutTemplateRepository = ServiceLocator.workoutTemplateRepository,
    private val loadCatalog: suspend () -> List<ExerciseCatalogItem> = ::loadStrengthCatalog,
) : ViewModel() {
    private val _state = MutableStateFlow(TemplateEditorUiState())
    val state = _state.asStateFlow()

    /** One editor destination owns one draft. Keep edits on configuration changes. */
    fun load(templateId: String?) {
        if (state.value.draft != null) return
        runAction {
            val template = if (templateId == null) WorkoutTemplate(name = "") else requireNotNull(repo.get(templateId))
            val catalog = loadCatalog().associateBy { it.id }
            _state.update {
                it.copy(
                    draft = template.copy(exercises = template.orderedExercises),
                    catalog = catalog,
                    rest = template.defaultRestSeconds.toString(),
                )
            }
        }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    private fun edit(transform: (WorkoutTemplate) -> WorkoutTemplate) {
        _state.update { if (it.busy || it.saved) it else it.copy(draft = it.draft?.let(transform)) }
    }

    fun setName(name: String) = edit { it.copy(name = name) }
    fun setNotes(notes: String) = edit { it.copy(notes = notes) }

    // An empty or incomplete entry must stay editable without becoming a default duration.
    fun setRest(rest: String) = _state.update { if (it.busy || it.saved) it else it.copy(rest = rest) }

    fun addExercises(ids: List<String>) = edit { draft ->
        val chosen = draft.exercises.mapTo(mutableSetOf()) { it.exerciseId }
        val additions = ids.filter { it in state.value.catalog && chosen.add(it) }
            .mapIndexed { index, id ->
                WorkoutTemplateExercise(
                    templateId = draft.id, exerciseId = id, orderIndex = draft.exercises.size + index,
                )
            }
        draft.copy(exercises = draft.exercises + additions)
    }

    fun updateTargets(item: WorkoutTemplateExercise) = edit { draft ->
        draft.copy(exercises = draft.exercises.map {
            if (it.id == item.id) item.copy(orderIndex = it.orderIndex) else it
        })
    }

    fun remove(id: String) = edit { draft -> draft.withOrder(draft.exercises.filterNot { it.id == id }) }

    fun move(id: String, to: Int) = edit { draft ->
        val from = draft.exercises.indexOfFirst { it.id == id }
        if (from < 0 || to !in draft.exercises.indices || from == to) return@edit draft
        draft.withOrder(draft.exercises.toMutableList().apply { add(to, removeAt(from)) })
    }

    private fun WorkoutTemplate.withOrder(items: List<WorkoutTemplateExercise>) =
        copy(exercises = items.mapIndexed { index, item -> item.copy(orderIndex = index) })

    fun applyLastWorkout() {
        val draft = state.value.draft ?: return
        if (draft.exercises.isEmpty()) return
        runAction {
            val updated = repo.applyLastWorkout(draft)
            val message = if (updated.exercises == draft.exercises) R.string.template_no_changes
            else R.string.template_applied
            _state.update { it.copy(draft = updated, notice = message) }
        }
    }

    fun save() {
        val current = state.value
        val draft = current.draft ?: return
        if (!current.canSave) return
        runAction {
            repo.save(
                draft.copy(
                    name = draft.name.trim(),
                    notes = draft.notes?.trim()?.ifEmpty { null },
                    defaultRestSeconds = current.rest.toInt(),
                ),
            )
            _state.update { it.copy(saved = true) }
        }
    }

    private fun runAction(block: suspend () -> Unit) {
        val current = state.value
        if (current.busy || current.saved) return
        _state.value = current.copy(busy = true, loadFailed = false, notice = null)
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update {
                    if (it.draft == null) it.copy(loadFailed = true)
                    else it.copy(notice = R.string.template_action_failed)
                }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
