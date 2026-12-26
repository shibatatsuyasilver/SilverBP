package com.silverbp.android.ui.coach.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.coach.CoachNarrator
import com.silverbp.android.ui.chat.HealthContextBadge
import com.silverbp.android.ui.chat.HealthContextReviewSheet
import com.silverbp.android.ui.coach.CoachFeedbackController
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard

private enum class Sheet { Edit, Send }

@Composable
internal fun NarrationBlock(
    controller: CoachFeedbackController,
    request: CoachNarrator.Request,
    canGenerate: Boolean = true,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val authorization by remember(request) {
        controller.authorization(request)
    }.collectAsStateWithLifecycle(initialValue = null)
    val auth = authorization?.takeIf { it.enabled } ?: return
    var sheet by remember(request, auth) { mutableStateOf<Sheet?>(null) }
    val displayed = state.sending ?: auth
    val review = auth.policy.reviewBeforeSend || auth.policy.enabledCategories.isEmpty()

    var expanded by remember(request) { mutableStateOf(true) }
    StandardCard(
        title = stringResource(R.string.coach_narration_title),
        titleTrailing = {
            if (state.text.isNotBlank()) {
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = stringResource(R.string.coach_toggle_feedback),
                    )
                }
            }
        },
    ) {
        HealthContextBadge(
            scope = HealthContextScope.Coach,
            backend = displayed.backend,
            policy = displayed.policy,
            onClick = { sheet = Sheet.Edit },
            enabled = !state.isStreaming,
        )
        if (displayed.weeklyFallback) {
            Text(
                stringResource(R.string.ai_data_weekly_local),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.isStreaming) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (expanded && state.text.isNotBlank()) Text(state.text, style = MaterialTheme.typography.bodyLarge)
        state.error?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        if (canGenerate && !state.isStreaming) {
            ExpressiveSecondaryButton(
                text = stringResource(if (review) R.string.coach_ai_review else R.string.coach_ai_generate),
                icon = Icons.Filled.AutoAwesome,
                fillWidth = true,
                onClick = {
                    expanded = true
                    if (review) sheet = Sheet.Send else controller.submit(request, auth)
                },
            )
        }
    }

    sheet?.let { mode ->
        val source = remember(request, auth, mode) { request.forReview() }
        HealthContextReviewSheet(
            scope = HealthContextScope.Coach,
            backend = auth.backend,
            initialPolicy = auth.policy,
            source = source,
            send = mode == Sheet.Send,
            onDismiss = {
                source.discardPreview()
                sheet = null
            },
            onConfirm = { preview, remember ->
                sheet = null
                controller.submit(source, auth, preview, remember, send = mode == Sheet.Send)
            },
        )
    }
}
