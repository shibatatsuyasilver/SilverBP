package com.silverbp.android.chat

import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

fun interface HealthContextSource {
    suspend fun build(policy: HealthContextPolicy, backend: RecognitionBackend): HealthContextPreview
}

data class HealthContextSection(
    val category: HealthCategory,
    val count: Int,
    val text: String,
) {
    override fun toString() = "HealthContextSection(category=$category)"
}

/**
 * A single-use snapshot. Render once, before confirmation, so a record arriving
 * while the sheet is open cannot change the payload. Never persist this text.
 */
data class HealthContextPreview(
    val policy: HealthContextPolicy,
    val backend: RecognitionBackend,
    val sections: List<HealthContextSection> = emptyList(),
    val identifier: String? = null,
) {
    override fun toString() = "HealthContextPreview(backend=$backend)"

    val isCloud: Boolean get() = backend.isCloud

    val renderedText: String = buildList {
        if (policy.enabledCategories.isNotEmpty() && policy.includeIdentifiers) {
            identifier?.let { add(it) }
        }
        for (section in sections) {
            if (section.category in policy.enabledCategories) add(section.text)
        }
    }.filter { it.isNotBlank() }.joinToString("\n\n").trim()
}

/** AICore's output limit is too short for the weekly narrative. */
fun RecognitionBackend.forWeeklyReport(): RecognitionBackend =
    if (this == RecognitionBackend.AICore) RecognitionBackend.Local else this

/**
 * Watch for revocation through image encoding, streaming and any same-provider retry.
 * The reviewed settings are already checked immediately before creating the recognizer.
 */
internal suspend fun Flow<UserSettings>.whileAuthorized(
    snapshot: UserSettings,
    scope: HealthContextScope,
    send: suspend () -> Unit,
) {
    if (!snapshot.recognitionBackend.isCloud) return send()
    coroutineScope {
        val monitor = launch(start = CoroutineStart.UNDISPATCHED) {
            collect { current ->
                if (current.recognitionBackend == snapshot.recognitionBackend && !GeminiUsagePolicy.allows(current)) {
                    throw GeminiPaidTierRequired()
                }
                check(snapshot.sameCloudProvider(current) && current.healthPolicy(scope) == snapshot.healthPolicy(scope))
                if (scope == HealthContextScope.Coach) check(current.enableCoach)
            }
        }
        try {
            ensureActive()
            send()
        } finally {
            monitor.cancel()
        }
    }
}
