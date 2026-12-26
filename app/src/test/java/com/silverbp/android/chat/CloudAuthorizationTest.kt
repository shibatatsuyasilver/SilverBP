package com.silverbp.android.chat

import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAuthorizationTest {
    @Test fun providerSwitchCredentialRemovalAndRevocationCancelPendingCloudCalls() = runTest {
        val approved = UserSettings(
            recognitionBackend = RecognitionBackend.OpenAI,
            openAiApiKey = "sk-test",
            coachHealthPolicy = HealthContextPolicy.defaults(HealthContextScope.Coach).copy(includeHealthContext = true),
        )
        for (scope in HealthContextScope.entries) {
            val revoked = when (scope) {
                HealthContextScope.Chat -> approved.copy(chatHealthPolicy = approved.chatHealthPolicy.copy(includeHealthContext = false))
                HealthContextScope.Coach -> approved.copy(enableCoach = false)
            }
            for (change in listOf(
                approved.copy(recognitionBackend = RecognitionBackend.Anthropic),
                approved.copy(openAiApiKey = ""),
                revoked,
            )) {
                val settings = MutableStateFlow(approved)
                val started = CompletableDeferred<Unit>()
                var cancelled = false
                val generation = async {
                    runCatching {
                        settings.whileAuthorized(approved, scope) {
                            started.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                cancelled = true
                            }
                        }
                    }
                }
                started.await()
                settings.value = change
                assertTrue(generation.await().isFailure)
                assertTrue(cancelled)
            }
        }
    }
}
