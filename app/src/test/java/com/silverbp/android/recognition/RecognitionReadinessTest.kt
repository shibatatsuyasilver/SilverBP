package com.silverbp.android.recognition

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionReadinessTest {

    @Test
    fun `camera requires paid confirmation for Gemini and image support regardless of model phase`() {
        val readiness = RecognitionReadiness(RecognitionBackend.Cloud, ModelLoadPhase.Idle, geminiPaidConfirmed = true)

        assertTrue(readiness.ready)
        assertFalse(readiness.showModelBanner)
        assertFalse(RecognitionReadiness(RecognitionBackend.Cloud, ModelLoadPhase.Ready).ready)
        assertFalse(RecognitionReadiness(RecognitionBackend.XAI, ModelLoadPhase.Ready).ready)
        assertTrue(RecognitionReadiness(RecognitionBackend.OpenAI, ModelLoadPhase.Idle).ready)
    }

    @Test
    fun `local waits for ready phase`() {
        assertFalse(RecognitionReadiness(RecognitionBackend.Local, ModelLoadPhase.Idle).ready)
        assertTrue(RecognitionReadiness(RecognitionBackend.Local, ModelLoadPhase.Ready).ready)
    }

    @Test
    fun `aicore waits for ready phase`() {
        val loading = RecognitionReadiness(RecognitionBackend.AICore, ModelLoadPhase.Loading)

        assertFalse(loading.ready)
        assertTrue(loading.showModelBanner)
        assertTrue(RecognitionReadiness(RecognitionBackend.AICore, ModelLoadPhase.Ready).ready)
    }
}
