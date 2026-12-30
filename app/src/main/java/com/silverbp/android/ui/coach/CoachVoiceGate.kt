package com.silverbp.android.ui.coach

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.coach.voice.observeVoiceOwner
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal enum class VoiceEntryMode { OtherMember, NoKey, General, Ready }

/** Both entry points read the raw owner selection, which never creates a member. */
internal class CoachVoiceGate(
    owner: Flow<String?> = observeVoiceOwner(),
    settings: Flow<UserSettings> = ServiceLocator.userSettings.flow,
) {
    val mode: Flow<VoiceEntryMode?> = combine(owner, settings) { id, prefs ->
        when {
            !prefs.enableCoach -> null
            id.isNullOrBlank() -> VoiceEntryMode.OtherMember
            !prefs.coachVoiceEligible -> VoiceEntryMode.NoKey
            prefs.coachHealthPolicy.enabledCategories.none {
                it == HealthCategory.Exercise || it == HealthCategory.BloodPressure
            } -> VoiceEntryMode.General
            else -> VoiceEntryMode.Ready
        }
    }

    suspend fun open(
        isCurrent: () -> Boolean,
        onOtherMember: () -> Unit,
        onSettings: () -> Unit,
        onVoice: () -> Unit,
    ) {
        // Recollect both sources on tap. The destination checks access and safety again before review.
        val latest = mode.first() ?: return
        if (!isCurrent()) return
        when (latest) {
            VoiceEntryMode.OtherMember -> onOtherMember()
            VoiceEntryMode.NoKey -> onSettings()
            VoiceEntryMode.General, VoiceEntryMode.Ready -> onVoice()
        }
    }
}

internal class VoiceEntryAction(val mode: VoiceEntryMode, val onClick: () -> Unit)

@Composable
internal fun rememberCoachVoiceEntry(onVoice: () -> Unit, onSettings: () -> Unit): VoiceEntryAction? {
    val gate = remember { CoachVoiceGate() }
    val mode by gate.mode.collectAsStateWithLifecycle(initialValue = null)
    val visible = mode ?: return null
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    return VoiceEntryAction(visible) {
        scope.launch {
            gate.open(
                isCurrent = { lifecycle.currentState == Lifecycle.State.RESUMED },
                onOtherMember = { Toast.makeText(context, R.string.voice_coach_self_only, Toast.LENGTH_SHORT).show() },
                onSettings = onSettings,
                onVoice = onVoice,
            )
        }
    }
}
