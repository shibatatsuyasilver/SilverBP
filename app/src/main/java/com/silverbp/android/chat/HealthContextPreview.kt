package com.silverbp.android.chat

import com.silverbp.android.recognition.RecognitionBackend

fun interface HealthContextSource {
    suspend fun build(policy: HealthContextPolicy, backend: RecognitionBackend): HealthContextPreview
}

data class HealthContextSection(
    val category: HealthCategory,
    val count: Int,
    val text: String,
)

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
    val isCloud: Boolean get() = backend == RecognitionBackend.Cloud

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
