package com.silverbp.android.ui.coach

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.billing.EntitlementManager
import com.silverbp.android.chat.chatFailureMessage
import com.silverbp.android.coach.CoachEngine
import com.silverbp.android.coach.CoachNarrator
import com.silverbp.android.coach.WeeklyReport
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.settings.UserSettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class WeeklyReportUiState(
    val report: WeeklyReport? = null,
    val loading: Boolean = true,
    val error: Int? = null,
    val narrationPremium: Boolean = true,
)

/** Reading the free, local report never sends it to an AI backend. */
class CoachWeeklyReportViewModel(
    private val engine: CoachEngine = ServiceLocator.coachEngine,
    internal val narrator: CoachNarrator = ServiceLocator.coachNarrator,
    private val entitlements: EntitlementManager = ServiceLocator.entitlementManager,
    settings: UserSettingsRepository = ServiceLocator.userSettings,
) : ViewModel() {
    internal val feedback = CoachFeedbackController(viewModelScope, settings)
    private val _state = MutableStateFlow(WeeklyReportUiState())
    val state = _state.asStateFlow()

    init {
        regenerate()
    }

    fun regenerate() {
        feedback.reset()
        _state.value = WeeklyReportUiState()
        viewModelScope.launch {
            try {
                _state.value = WeeklyReportUiState(
                    report = engine.computeWeeklyReport(),
                    loading = false,
                    narrationPremium = entitlements.isPremium(),
                )
            } catch (failure: Exception) {
                _state.value = WeeklyReportUiState(loading = false, error = chatFailureMessage(failure))
            }
        }
    }
}
