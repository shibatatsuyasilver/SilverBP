package com.silverbp.android.ui.coach

import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachVoiceGateTest {
    private val owner = MutableStateFlow<String?>("self")
    private val settings = MutableStateFlow(UserSettings(
        enableCoach = true,
        recognitionBackend = RecognitionBackend.Local,
        xaiKeyVersion = 1,
        coachHealthPolicy = HealthContextPolicy(true, setOf(HealthCategory.Exercise)),
    ))
    private val gate = CoachVoiceGate(owner, settings)
    private val actions = mutableListOf<String>()

    private suspend fun tap(current: Boolean = true) = gate.open(
        isCurrent = { current },
        onOtherMember = { actions += "switch prompt" },
        onSettings = { actions += "xAI settings" },
        onVoice = { actions += "voice review" },
    )

    @Test fun disabledCoachHidesBothEntriesAndIgnoresTaps() = runTest {
        settings.value = settings.value.copy(enableCoach = false)
        assertNull(gate.mode.first())
        tap()
        assertTrue(actions.isEmpty())
    }

    @Test fun otherMemberSeesShortcutButOnlyGetsSwitchPromptEvenWithoutKey() = runTest {
        owner.value = null
        settings.value = settings.value.copy(xaiKeyVersion = 0)
        assertEquals(VoiceEntryMode.OtherMember, gate.mode.first())
        tap()
        assertEquals(listOf("switch prompt"), actions)
    }

    @Test fun ownerWithoutKeyGoesToXaiSettings() = runTest {
        settings.value = settings.value.copy(xaiKeyVersion = 0)
        assertEquals(VoiceEntryMode.NoKey, gate.mode.first())
        tap()
        assertEquals(listOf("xAI settings"), actions)
    }

    @Test fun readyOwnerOpensVoiceReviewEvenWithLocalChatModel() = runTest {
        assertEquals(VoiceEntryMode.Ready, gate.mode.first())
        tap()
        assertEquals(listOf("voice review"), actions)
    }

    @Test fun chatHealthSharingCannotGrantCoachSummariesOrPreventGeneralVoice() = runTest {
        settings.value = settings.value.copy(
            chatHealthPolicy = HealthContextPolicy(true, setOf(HealthCategory.BloodPressure)),
            coachHealthPolicy = HealthContextPolicy(false, setOf(HealthCategory.BloodPressure)),
        )
        assertEquals(VoiceEntryMode.General, gate.mode.first())
        tap()
        assertEquals(listOf("voice review"), actions)
    }

    @Test fun tapRechecksSelectionKeyAndCoachAfterRenderingReady() = runTest {
        assertEquals(VoiceEntryMode.Ready, gate.mode.first())
        owner.value = null
        tap()
        owner.value = "self"
        settings.value = settings.value.copy(xaiKeyVersion = 0)
        tap()
        settings.value = settings.value.copy(enableCoach = false, xaiKeyVersion = 2)
        tap()
        assertEquals(listOf("switch prompt", "xAI settings"), actions)
    }

    @Test fun leavingOriginBeforeCheckCompletesCancelsNavigation() = runTest {
        tap(current = false)
        assertTrue(actions.isEmpty())
    }
}
