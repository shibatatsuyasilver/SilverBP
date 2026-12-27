package com.silverbp.android.ui.coach

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.coach.voice.GrokRealtimeClient
import com.silverbp.android.coach.voice.VoiceAccess
import com.silverbp.android.coach.voice.VoiceAudioEngine
import com.silverbp.android.coach.voice.VoiceOptions
import com.silverbp.android.coach.voice.VoiceSessionController
import com.silverbp.android.coach.voice.observeVoiceOwner
import com.silverbp.android.coach.voice.observeVoiceSafety
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.training.TrainingSafety
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

@OptIn(ExperimentalCoroutinesApi::class)
internal class CoachVoiceViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = ServiceLocator.userSettings
    // Settings changes invalidate the call immediately, without waiting for a fresh
    // training query. This also monitors xAI when a local text provider is active.
    private val access = observeVoiceOwner().flatMapLatest { owner ->
        val safety = owner?.let(::observeVoiceSafety) ?: flowOf(TrainingSafety.MeasureFirst)
        combine(settings.flow, safety) { s, verdict ->
            VoiceAccess(
                owner, s.enableCoach, s.xaiKeyVersion, s.coachHealthPolicy, verdict,
                VoiceOptions(s.coachVoice.mode),
            )
        }
    }.distinctUntilChanged()

    val session = VoiceSessionController(
        scope = viewModelScope,
        access = access,
        hasPermission = { app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
        connectionFactory = { GrokRealtimeClient(readKey = settings::readXaiApiKey) },
        audioFactory = { VoiceAudioEngine(app) },
        now = SystemClock::elapsedRealtime,
    )

    init { session.review() }

    override fun onCleared() = session.end()
}
