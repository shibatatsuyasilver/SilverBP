package com.silverbp.android.ui.coach

import com.silverbp.android.R
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.chatFailureMessage
import com.silverbp.android.coach.CoachAuthorization
import com.silverbp.android.coach.CoachModelUnavailable
import com.silverbp.android.coach.CoachNarrator
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.settings.UserSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Shared daily and weekly controls. A change of task/report cancels its previous response. */
internal class CoachFeedbackController(
    private val scope: CoroutineScope,
    private val settings: Flow<UserSettings>,
    private val save: suspend (HealthContextPolicy, RecognitionBackend) -> Unit,
) {
    constructor(scope: CoroutineScope, settings: UserSettingsRepository) :
        this(scope, settings.flow, { policy, backend ->
            settings.setHealthContextPolicy(HealthContextScope.Coach, policy, backend)
        })

    private val _state = MutableStateFlow(NarrationUi())
    val state = _state.asStateFlow()
    private var job: Job? = null

    fun authorization(request: CoachNarrator.Request) =
        settings.map { request.authorization(it) }.distinctUntilChanged()

    fun reset() {
        job?.cancel()
        _state.value = NarrationUi()
    }

    fun submit(
        request: CoachNarrator.Request,
        expected: CoachAuthorization,
        preview: HealthContextPreview? = null,
        remember: Boolean = false,
        send: Boolean = true,
    ) {
        if (job?.isActive == true) return
        job = scope.launch {
            val sending = expected.copy(policy = preview?.policy ?: expected.policy)
            _state.value = if (send) NarrationUi(sending = sending) else _state.value.copy(error = null)
            try {
                check(expected.enabled && authorization(request).first() == expected)
                val authorized = if (remember && preview != null) {
                    check(preview.backend == expected.backend)
                    save(preview.policy, if (expected.weeklyFallback) RecognitionBackend.AICore else expected.backend)
                    sending
                } else expected
                if (!send) return@launch
                val response = StringBuilder()
                request.narrate(authorized, preview).collect {
                    response.append(it)
                    _state.value = NarrationUi(text = response.toString(), sending = sending)
                }
                _state.value = NarrationUi(text = response.toString())
            } catch (failure: Exception) {
                val message = if (failure is CoachModelUnavailable) {
                    when (failure.backend) {
                        RecognitionBackend.Cloud, RecognitionBackend.OpenAI,
                        RecognitionBackend.Anthropic, RecognitionBackend.XAI ->
                            R.string.chat_err_no_api_key
                        RecognitionBackend.Local -> R.string.coach_ai_gemma_unavailable
                        RecognitionBackend.AICore -> R.string.coach_ai_aicore_unavailable
                    }
                } else chatFailureMessage(failure)
                _state.value = _state.value.copy(sending = null, error = message)
            } finally {
                request.discardPreview()
            }
        }
    }
}
