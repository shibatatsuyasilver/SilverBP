package com.silverbp.android.ui.coach

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.coach.voice.VoiceOptions
import com.silverbp.android.coach.voice.VoicePhase
import com.silverbp.android.coach.voice.VoiceSessionController
import com.silverbp.android.coach.voice.VoiceState
import com.silverbp.android.settings.VoiceMode
import com.silverbp.android.ui.theme.SilverBpTheme
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoachVoiceUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fourPanelsAreSelectableWithMotionDisabled() {
        compose.setContent {
            SilverBpTheme {
                var selected by remember { mutableStateOf(VoiceMode.Ara) }
                VoiceSingularity(selected, { selected = it }, speaking = false, reducedMotion = true)
            }
        }
        VoiceMode.entries.forEach { mode ->
            compose.onNodeWithText(mode.name).assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        }
    }

    @Test fun displaysBothCaptionsAndTheCallControlsWithoutOpeningAudioOrNetwork() {
        val state = VoiceState(
            phase = VoicePhase.Speaking, options = VoiceOptions(VoiceMode.Rex, 0.9),
            attached = true, elapsedMs = 138_000,
            userText = "我練了幾天？", coachText = "近一週有 4 天。",
        )
        compose.setContent {
            SilverBpTheme {
                val scope = rememberCoroutineScope()
                val session = remember {
                    VoiceSessionController(scope, emptyFlow(), { false }, { error("Offline") }, { error("No audio") })
                }
                LiveVoice(state, session, close = {}, reducedMotion = true)
            }
        }
        listOf("已載入近 7 天摘要 · 唯讀", "02:18", "約 US$0.18", "AI 教練正在說話", state.userText, state.coachText)
            .forEach { compose.onNodeWithText(it).assertExists() }
        listOf("Rex · 0.9x", "靜音", "插話", "結束通話").forEach {
            compose.onNodeWithText(it).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertHasClickAction()
        }
    }
}
