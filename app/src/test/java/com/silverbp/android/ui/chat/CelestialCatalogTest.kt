package com.silverbp.android.ui.chat

import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelAction
import com.silverbp.android.chat.ChatModelOption
import com.silverbp.android.chat.catalogIds
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CelestialCatalogTest {
    private fun checkTiers(backend: RecognitionBackend, vararg tiers: Pair<String, CelestialBody>) {
        val expected = tiers.map { it.first }
        // Local's middle tier is debug-only.
        assertEquals(emptySet<String>(), backend.catalogIds().toSet() - expected.toSet())
        val options = expected.reversed().map {
            ChatModelOption(ChatModel(backend, it), ChatModelAction.OpenSettings, null)
        }
        val actual = orderedCelestialOptions(options)
        assertEquals(expected, actual.map { it.model.id })
        assertEquals(tiers.map { it.second }, actual.map { it.body })
    }

    @Test fun providersUseIncreasingVisualTiersRegardlessOfAvailability() {
        checkTiers(RecognitionBackend.OpenAI,
            "gpt-6-luna" to CelestialBody.Moon, "gpt-6.1-terra" to CelestialBody.Planet,
            "gpt-6.2-sol" to CelestialBody.Sun, "gpt-6.3-astra" to CelestialBody.Galaxy)
        checkTiers(RecognitionBackend.Anthropic,
            "claude-haiku-5-5" to CelestialBody.Moon, "claude-sonnet-5-6" to CelestialBody.Planet,
            "claude-opus-5-6" to CelestialBody.Galaxy)
        checkTiers(RecognitionBackend.Cloud,
            "gemini-helium" to CelestialBody.ElementTile, "gemini-4-carbon" to CelestialBody.ElementTile,
            "gemini-4-neon" to CelestialBody.ElementTile)
        checkTiers(RecognitionBackend.Local,
            "gemma-4-E2B-it" to CelestialBody.Moon, "gemma-3n-E4B-it" to CelestialBody.Planet,
            "gemma-4-E4B-it" to CelestialBody.Sun)
        checkTiers(RecognitionBackend.XAI, "grok-4.7" to CelestialBody.BlackHole)
        checkTiers(RecognitionBackend.AICore, "gemini-nano" to CelestialBody.Moon)
    }

    @Test fun customModelsFollowKnownOnesAndNeverImpersonateAnotherProvider() {
        fun option(id: String, custom: Boolean) = ChatModelOption(
            ChatModel(RecognitionBackend.OpenAI, id), ChatModelAction.Select, null, custom,
        )
        val custom = option("gemini-4-neon", true)
        val unknown = option("test-model", false)
        val luna = option("gpt-6-luna", false)
        assertEquals(listOf(luna, custom, unknown), orderedCelestialOptions(listOf(custom, unknown, luna)))
        assertEquals("gemini-4-neon", custom.title)
        assertEquals(CelestialBody.Nebula, custom.body)
        assertEquals(CelestialBody.Nebula, unknown.body)
        assertEquals(CelestialBody.Nebula, celestialBodyFor("gpt-6-luna", RecognitionBackend.Cloud))
        assertEquals(CelestialBody.Nebula, celestialBodyFor("gpt-6-luna", RecognitionBackend.OpenAI, true))
    }

    @Test fun elementProperties() {
        assertEquals(ElementTileSpec("He", 2, "Helium", 0xFFFFD678), elementSpecFor("gemini-helium"))
        assertEquals(ElementTileSpec("C", 6, "Carbon", 0xFFBEC8D7), elementSpecFor("gemini-4-carbon"))
        assertEquals(ElementTileSpec("Ne", 10, "Neon", 0xFFFF6E5A), elementSpecFor("gemini-4-neon"))
        assertNull(elementSpecFor("gemini-nano"))
    }

    @Test fun effortCountsAndRoundTrips() {
        for (backend in RecognitionBackend.entries) {
            for (id in backend.catalogIds()) {
                val model = ChatModel(backend, id)
                val count = when {
                    !backend.isCloud || backend == RecognitionBackend.XAI -> 0
                    id == "gemini-4-carbon" -> 3
                    else -> 4
                }
                val levels = effortLevelsFor(model, count > 0)
                assertEquals(ReasoningEffort.entries.take(count), levels)
                assertEquals(0, effortLevelsFor(model, false).size)
                for (level in levels) {
                    assertEquals(level, progressToEffort(effortToProgress(level, levels), levels))
                }
            }
        }
    }

    @Test fun scrubIsContinuousButRoundsToNearestValidLevel() {
        val levels = ReasoningEffort.entries
        assertEquals(1f / 3f, effortToProgress(ReasoningEffort.Medium, levels), .0001f)
        assertEquals(1f, effortToProgress(ReasoningEffort.ExtraHigh, levels.take(3)), 0f)
        assertEquals(ReasoningEffort.Low, progressToEffort(-.5f, levels))
        assertEquals(ReasoningEffort.Medium, progressToEffort(.49f, levels))
        assertEquals(ReasoningEffort.High, progressToEffort(.5f, levels))
        assertEquals(ReasoningEffort.High, progressToEffort(1.5f, levels.take(3)))
        assertEquals(ReasoningEffort.Low, progressToEffort(.9f, emptyList()))
        assertEquals(0f, effortToProgress(ReasoningEffort.High, emptyList()), 0f)
        assertEquals(.75f, applyScrubDelta(.5f, 30f, 120f), 0f)
        assertEquals(.25f, applyScrubDelta(.5f, -30f, 120f), 0f)
        assertEquals(0f, applyScrubDelta(.5f, -90f, 120f), 0f)
        assertEquals(1f, applyScrubDelta(.5f, 150f, 120f), 0f)
        assertEquals(.5f, applyScrubDelta(.5f, 30f, 0f), 0f)
    }

    @Test fun nonFiniteProgressAndScrubInputsHaveSafeDefaults() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(ReasoningEffort.Low, progressToEffort(bad, ReasoningEffort.entries))
            assertEquals(0f, applyScrubDelta(bad, 30f, 120f), 0f)
            assertEquals(.5f, applyScrubDelta(.5f, bad, 120f), 0f)
            assertEquals(.5f, applyScrubDelta(.5f, 30f, bad), 0f)
        }
    }

    @Test fun springTargetsTheVisibleBodyAndReopeningClearsTransientState() = runTest {
        val carousel = CelestialCarousel(start = 1, last = 2, reduceMotion = false, scope = this)
        // Check the instant after release, before the spring's first animation frame.
        carousel.drag(.3f)
        carousel.move(1)
        assertEquals(1, carousel.index)
        carousel.settleOnVisibleBody()
        carousel.drag(.7f)
        assertEquals(1, carousel.index)
        carousel.move(1)
        assertEquals(2, carousel.index)

        carousel.scrub = .75f
        carousel.flare(.8f)
        carousel.reset(0)
        assertEquals(0, carousel.index)
        assertEquals(0f, carousel.position, 0f)
        assertTrue(carousel.scrub.isNaN())
        assertEquals(0f, carousel.spin, 0f)
    }
}
