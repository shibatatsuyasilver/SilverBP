package com.silverbp.android.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.silverbp.android.R
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.HealthContextSource
import com.silverbp.android.chat.chatOptional
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.SettingsDivider
import com.silverbp.android.ui.components.SettingsGroup
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.SwitchListRow
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
internal fun backendLabel(backend: RecognitionBackend) = stringResource(
    when (backend) {
        RecognitionBackend.Cloud -> R.string.ai_data_cloud
        RecognitionBackend.OpenAI -> R.string.ai_data_openai
        RecognitionBackend.Anthropic -> R.string.ai_data_anthropic
        RecognitionBackend.XAI -> R.string.ai_data_xai
        RecognitionBackend.Local -> R.string.ai_data_gemma
        RecognitionBackend.AICore -> R.string.ai_data_aicore
    },
)

@Composable
private fun scopeLabel(scope: HealthContextScope) = stringResource(
    if (scope == HealthContextScope.Chat) R.string.ai_data_chat else R.string.ai_data_coach,
)

@Composable
private fun categoryLabel(category: HealthCategory) = stringResource(
    when (category) {
        HealthCategory.BloodPressure -> R.string.ai_data_bp
        HealthCategory.Glucose -> R.string.ai_data_glucose
        HealthCategory.Weight -> R.string.ai_data_weight
        HealthCategory.Exercise -> R.string.ai_data_exercise
        HealthCategory.Sleep -> R.string.ai_data_sleep
        HealthCategory.Diet -> R.string.ai_data_diet
        HealthCategory.Medication -> R.string.ai_data_medication
    },
)

@Composable
fun HealthContextBadge(
    scope: HealthContextScope,
    backend: RecognitionBackend,
    policy: HealthContextPolicy,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val semantic = LocalSilverBpColors.current
    val cloud = backend.isCloud
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
        shape = MaterialTheme.shapes.medium,
        color = if (cloud) semantic.cautionContainer else semantic.normalContainer,
        contentColor = if (cloud) semantic.caution else semantic.normal,
    ) {
        Row(
            Modifier.padding(horizontal = AppSpacing.sectionGap, vertical = AppSpacing.itemGap),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (cloud) Icons.Filled.Cloud else Icons.Filled.PhoneAndroid, contentDescription = null)
            Column(Modifier.weight(1f)) {
                Text(backendLabel(backend), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(
                        R.string.ai_data_badge, scopeLabel(scope), policy.enabledCategories.size, HealthCategory.entries.size,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

/**
 * Only the policy may be remembered by the caller. Draft edits, identifiers and the exact
 * text stay in memory for the lifetime of this sheet, including while switching tabs.
 */
@Composable
fun HealthContextReviewSheet(
    scope: HealthContextScope,
    backend: RecognitionBackend,
    initialPolicy: HealthContextPolicy,
    onDismiss: () -> Unit,
    onConfirm: (HealthContextPreview, Boolean) -> Unit,
    source: HealthContextSource = remember { RecordsContextBuilder() },
    onSendWithoutContext: (() -> Unit)? = null,
    send: Boolean = false,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        key(scope, backend, initialPolicy, send, source) {
            var policy by remember { mutableStateOf(initialPolicy) }
            var rememberChoices by remember { mutableStateOf(!send) }
            val coach = scope == HealthContextScope.Coach
            var showingPreview by remember {
                mutableStateOf(send && (!coach || initialPolicy.enabledCategories.isNotEmpty()))
            }
            var retry by remember { mutableStateOf(0) }
            // A policy change synchronously invalidates the old snapshot and the confirm
            // button. A cancelled, slower query cannot enable sending a stale selection.
            var preview by remember(policy, retry) { mutableStateOf<HealthContextPreview?>(null) }
            var failed by remember(policy, retry) { mutableStateOf(false) }
            LaunchedEffect(policy, retry) {
                val requested = policy
                preview = chatOptional { source.build(requested, backend) }
                    ?.takeIf { it.policy == requested && it.backend == backend }
                failed = preview == null
            }

            val snapshot = preview
            val needsPreview = send && !showingPreview
            val canConfirm = snapshot != null && (!send || !coach || snapshot.renderedText.isNotBlank())
            Column(
                Modifier.fillMaxWidth().padding(horizontal = AppSpacing.screenH)
                    .padding(bottom = AppSpacing.itemGap),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                key(showingPreview) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.ai_data_scope_title, scopeLabel(scope)),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                val semantic = LocalSilverBpColors.current
                                Text(
                                    backendLabel(backend),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (backend.isCloud) semantic.caution else semantic.normal,
                                )
                            }
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel))
                            }
                        }
                        if (coach && backend == RecognitionBackend.AICore) {
                            Text(stringResource(R.string.ai_data_weekly_local), style = MaterialTheme.typography.bodyMedium)
                        }
                        SegmentedControl(
                            options = listOf(stringResource(R.string.ai_data_preview), stringResource(R.string.ai_data_choices)),
                            selectedIndex = if (showingPreview) 0 else 1,
                            onSelect = { showingPreview = it == 0 },
                        )
                        if (failed) {
                            Text(stringResource(R.string.ai_data_error), color = MaterialTheme.colorScheme.error)
                            OutlinedButton(onClick = { retry++ }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                                Text(stringResource(R.string.ai_data_retry))
                            }
                        } else if (snapshot == null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        if (showingPreview) {
                            if (snapshot != null) PreviewText(snapshot, coach)
                        } else {
                            CategoryChoices(policy, snapshot, scope) { policy = it }
                        }
                        if (send) {
                            SwitchListRow(
                                title = stringResource(R.string.ai_data_remember),
                                subtitle = stringResource(
                                    if (rememberChoices) R.string.ai_data_default_hint else R.string.ai_data_once_hint,
                                ),
                                checked = rememberChoices,
                                onCheckedChange = { rememberChoices = it },
                            )
                        }
                        if (rememberChoices) {
                            SwitchListRow(
                                title = stringResource(R.string.ai_data_review),
                                subtitle = stringResource(
                                    if (coach) R.string.ai_data_auto_coach else R.string.ai_data_auto_chat,
                                ),
                                checked = policy.reviewBeforeSend,
                                onCheckedChange = { policy = policy.copy(reviewBeforeSend = it) },
                            )
                        }
                    }
                }

                val action = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
                Button(
                    modifier = action,
                    enabled = (needsPreview && (!coach || policy.enabledCategories.isNotEmpty())) || canConfirm,
                    onClick = {
                        if (needsPreview) showingPreview = true
                        else if (snapshot != null) onConfirm(snapshot, rememberChoices)
                    },
                ) {
                    Text(stringResource(when {
                        needsPreview -> R.string.ai_data_preview
                        send -> R.string.ai_data_confirm
                        else -> R.string.ai_data_save
                    }))
                }
                if (send && onSendWithoutContext != null) {
                    OutlinedButton(onClick = onSendWithoutContext, modifier = action) {
                        Text(stringResource(R.string.ai_data_without))
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewText(preview: HealthContextPreview, coach: Boolean) {
    val policy = preview.policy
    Text(
        stringResource(if (coach) R.string.ai_data_coach_hint else R.string.ai_data_chat_hint),
        style = MaterialTheme.typography.bodyMedium,
    )
    if (preview.renderedText.isBlank()) {
        Text(
            stringResource(if (coach) R.string.ai_data_coach_empty else R.string.ai_data_empty),
            style = MaterialTheme.typography.titleSmall,
        )
    } else {
        Text(
            stringResource(
                R.string.ai_data_privacy,
                stringResource(if (policy.includeNotes) R.string.ai_data_notes_on else R.string.ai_data_notes_off),
                stringResource(if (policy.includeIdentifiers) R.string.ai_data_name_on else R.string.ai_data_name_off),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val accent = MaterialTheme.colorScheme.primary
        StandardCard(accent = accent) {
            // Style section headings without removing or rewriting any prompt text.
            val text = remember(preview.renderedText, accent) {
                buildAnnotatedString {
                    append(preview.renderedText)
                    val heading = SpanStyle(color = accent, fontWeight = FontWeight.Bold)
                    for (title in Regex("(?m)^## .+$").findAll(preview.renderedText)) {
                        addStyle(heading, title.range.first, title.range.last + 1)
                    }
                }
            }
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun CategoryChoices(
    policy: HealthContextPolicy,
    preview: HealthContextPreview?,
    scope: HealthContextScope,
    onChange: (HealthContextPolicy) -> Unit,
) {
    SettingsGroup(stringResource(R.string.ai_data_categories)) {
        SwitchListRow(
            title = stringResource(R.string.ai_data_attach),
            subtitle = stringResource(R.string.ai_data_owner),
            checked = policy.includeHealthContext,
            onCheckedChange = { onChange(policy.copy(includeHealthContext = it)) },
        )
        if (policy.includeHealthContext) {
            SettingsDivider()
            HealthCategory.entries.forEach { category ->
                val label = categoryLabel(category)
                val count = preview?.sections?.firstOrNull { it.category == category }?.count
                SwitchListRow(
                    title = if (count == null) label else stringResource(R.string.ai_data_count, label, count),
                    checked = category in policy.categories,
                    onCheckedChange = { enabled ->
                        val selected = if (enabled) policy.categories + category else policy.categories - category
                        onChange(policy.copy(categories = selected))
                    },
                )
            }
        }
    }
    if (policy.enabledCategories.isNotEmpty()) {
        SettingsGroup(stringResource(R.string.ai_data_privacy_title)) {
            SwitchListRow(
                title = stringResource(R.string.ai_data_notes),
                subtitle = stringResource(R.string.ai_data_note_warning),
                checked = policy.includeNotes,
                onCheckedChange = { onChange(policy.copy(includeNotes = it)) },
            )
            SettingsDivider()
            SwitchListRow(
                title = stringResource(R.string.ai_data_name),
                subtitle = stringResource(R.string.ai_data_name_hint),
                checked = policy.includeIdentifiers,
                onCheckedChange = { onChange(policy.copy(includeIdentifiers = it)) },
            )
        }
    }
    TextButton(
        onClick = { onChange(HealthContextPolicy.defaults(scope)) },
        modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
    ) {
        Text(stringResource(R.string.ai_data_reset))
    }
}
