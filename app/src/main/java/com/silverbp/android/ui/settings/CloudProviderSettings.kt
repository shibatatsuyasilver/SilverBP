package com.silverbp.android.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.R
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ProviderConnectionResult
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.testProviderConnection
import com.silverbp.android.recognition.testXaiConnection
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@StringRes
internal fun cloudProviderTitle(backend: RecognitionBackend): Int = when (backend) {
    RecognitionBackend.Cloud -> R.string.settings_backend_cloud_title
    RecognitionBackend.OpenAI -> R.string.ai_data_openai
    RecognitionBackend.Anthropic -> R.string.ai_data_anthropic
    RecognitionBackend.XAI -> R.string.ai_data_xai
    RecognitionBackend.Local, RecognitionBackend.AICore -> error("Expected a cloud provider")
}

@Composable
internal fun GeminiPaidConfirmation(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().testTag("providers.geminiPaid")
            .toggleable(checked, enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .heightIn(min = AppSpacing.touchTarget).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(stringResource(R.string.gemini_paid_confirmation), style = MaterialTheme.typography.bodyMedium)
    }
}

/** The saved key is never loaded into a text field or saved instance state. */
@Composable
internal fun ProviderKeyField(
    value: String,
    onValueChange: (String) -> Unit,
    isError: Boolean,
    modifier: Modifier = Modifier,
    hasStoredKey: Boolean = false,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = {
            Text(stringResource(if (hasStoredKey) R.string.provider_replace_key else R.string.provider_api_key))
        },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        isError = isError,
        singleLine = true,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
    )
    Text(
        stringResource(if (isError) R.string.provider_invalid_key else R.string.provider_key_private),
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// The xAI connection lookup uses a version instead of exposing the stored credential to Compose.
private fun UserSettings.providerKey(backend: RecognitionBackend) = when (backend) {
    RecognitionBackend.Cloud -> geminiApiKey
    RecognitionBackend.OpenAI -> openAiApiKey
    RecognitionBackend.Anthropic -> anthropicApiKey
    RecognitionBackend.XAI, RecognitionBackend.Local, RecognitionBackend.AICore -> ""
}

internal fun UserSettings.hasProviderKey(backend: RecognitionBackend) =
    if (backend == RecognitionBackend.XAI) xaiKeyConfigured else providerKey(backend).isNotEmpty()

private fun UserSettings.providerModel(backend: RecognitionBackend) = when (backend) {
    RecognitionBackend.Cloud -> geminiModel
    RecognitionBackend.OpenAI -> openAiModel
    RecognitionBackend.Anthropic -> anthropicModel
    RecognitionBackend.XAI -> xaiModel
    RecognitionBackend.Local -> ModelCatalog.byId(selectedModelId).id
    RecognitionBackend.AICore -> error("AICore manages its own model")
}

@Composable
internal fun ProviderSettings(
    settings: UserSettings,
    localDownloaded: Boolean,
    onActivate: (RecognitionBackend) -> Unit,
    save: suspend (RecognitionBackend, String?, String?) -> Boolean,
    onGeminiPaidConfirmed: (Boolean, String) -> Unit,
    onConsent: () -> Unit,
    testConnection: suspend (RecognitionBackend, String, String) -> ProviderConnectionResult = ::testProviderConnection,
    testXai: suspend (Long) -> ProviderConnectionResult = ::testXaiConnection,
    browseXai: Boolean = false,
    browseProvider: RecognitionBackend? = null,
    localControls: @Composable () -> Unit = {},
) {
    val active = settings.recognitionBackend
    // SettingsViewModel initially emits Local while DataStore loads. Follow the actual
    // backend on load/change, but never write it back from a scroll or tile selection.
    val initial = when {
        browseXai -> RecognitionBackend.XAI
        browseProvider != null && browseProvider in deckProviders -> browseProvider
        active == RecognitionBackend.AICore -> RecognitionBackend.Local
        else -> active
    }
    val pager = key(initial) {
        rememberPagerState(initialPage = deckProviders.indexOf(initial)) { deckProviders.size }
    }
    val browsing = deckProviders[pager.currentPage]
    val savedKey = settings.providerKey(browsing)
    val hasKey = settings.hasProviderKey(browsing)
    val xaiVersion = if (browsing == RecognitionBackend.XAI) settings.xaiKeyVersion else 0L
    val model = settings.providerModel(browsing)
    val scope = rememberCoroutineScope()
    val keyFocus = remember { FocusRequester() }
    val selectedTileFocus = remember { FocusRequester() }
    val localAnchor = remember { BringIntoViewRequester() }
    var testing by remember(browsing, savedKey, xaiVersion, model) { mutableStateOf(false) }
    var result by remember(browsing, savedKey, xaiVersion, model) { mutableStateOf<ProviderConnectionResult?>(null) }
    LaunchedEffect(testing, browsing, savedKey, xaiVersion, model) {
        if (testing) {
            result = if (browsing == RecognitionBackend.XAI) testXai(xaiVersion)
            else testConnection(browsing, savedKey, model)
            testing = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
        ProviderDeck(pager, settings, localDownloaded, model, testing, result, selectedTileFocus) {
            when {
                !browsing.isCloud -> scope.launch { localAnchor.bringIntoView() }
                !hasKey -> keyFocus.requestFocus()
                else -> testing = true
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("providers.controls")
                .frosted(30.dp).padding(horizontal = 17.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (active != browsing) {
                ExpressivePrimaryButton(
                    text = stringResource(R.string.provider_activate, browsing.providerName()),
                    onClick = { onActivate(browsing) },
                    modifier = Modifier.testTag("providers.activate"),
                    fillWidth = true,
                )
                Text(stringResource(R.string.provider_switch_notice), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
            }
            if (browsing.isCloud) {
                // Never carry an unsaved key, model or delete confirmation into another account.
                key(browsing, xaiVersion) {
                    CloudControls(
                        browsing, model, hasKey, keyFocus, selectedTileFocus, scope, save,
                        geminiPaidConfirmed = settings.geminiPaidConfirmed,
                        onGeminiPaidConfirmed = { onGeminiPaidConfirmed(it, savedKey) },
                    )
                }
            } else {
                Column(Modifier.bringIntoViewRequester(localAnchor), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PanelHeading(Icons.Outlined.Layers,
                        if (active == browsing) R.string.settings_local_model_section else R.string.settings_backend_local_title)
                    Text(stringResource(R.string.settings_backend_local_desc), style = MaterialTheme.typography.bodySmall)
                    if (active != RecognitionBackend.Local) {
                        ModelCatalog.variants.forEach { variant ->
                            Text(stringResource(variant.displayNameRes), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (active == RecognitionBackend.Local) localControls()
            }
            HorizontalDivider()
            ConsentLink(settings, onConsent)
        }
        if (browsing.isCloud) {
            Text(
                stringResource(if (browsing == RecognitionBackend.XAI) R.string.provider_xai_summary else R.string.provider_cloud_summary),
                Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PanelHeading(icon: ImageVector, @StringRes title: Int, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun CloudControls(
    backend: RecognitionBackend,
    savedModel: String,
    hasKey: Boolean,
    keyFocus: FocusRequester,
    selectedTileFocus: FocusRequester,
    // A change of tile discards drafts but must not cancel a submitted write.
    saveScope: CoroutineScope,
    save: suspend (RecognitionBackend, String?, String?) -> Boolean,
    geminiPaidConfirmed: Boolean,
    onGeminiPaidConfirmed: (Boolean) -> Unit,
) {
    val focus = LocalFocusManager.current
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var editingKey by remember(hasKey) { mutableStateOf(false) }
    var draft by remember(hasKey) { mutableStateOf("") }
    var confirmRemove by remember(hasKey) { mutableStateOf(false) }
    val invalidKey = draft.isNotEmpty() && !NativeCloudClient.isValidApiKey(draft.trim(), backend)

    fun finishEditing() {
        // Clearing keyboard focus can focus the next pager preview and scroll to a different
        // provider just before activation. Keep focus on the tile being edited instead.
        if (!selectedTileFocus.requestFocus()) focus.clearFocus()
    }

    fun submit(newKey: String? = null, newModel: String? = null) {
        saving = true
        finishEditing()
        saveScope.launch {
            failed = !save(backend, newKey, newModel)
            if (!failed && newKey != null) {
                draft = ""
                editingKey = false
            }
            saving = false
        }
    }

    if (backend == RecognitionBackend.Cloud) {
        GeminiPaidConfirmation(
            checked = geminiPaidConfirmed,
            onCheckedChange = onGeminiPaidConfirmed,
            enabled = hasKey && !editingKey && !saving,
        )
        if (!hasKey || editingKey) {
            Text(stringResource(R.string.gemini_paid_after_save), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
    }
    if (backend == RecognitionBackend.XAI) {
        PanelHeading(Icons.Outlined.Layers, R.string.provider_text_model)
        Text(savedModel, Modifier.testTag("providers.model"), fontFamily = FontFamily.Monospace)
    } else {
        ModelChooser(backend, savedModel, !saving) { submit(newModel = it) }
    }
    HorizontalDivider()
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PanelHeading(Icons.Outlined.Key, R.string.provider_api_key)
        Text(stringResource(R.string.provider_keystore), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val colors = MaterialTheme.colorScheme
        Text(
            stringResource(if (hasKey) R.string.provider_saved else R.string.provider_no_key),
            Modifier.background(if (hasKey) colors.secondaryContainer else colors.tertiaryContainer, CircleShape)
                .padding(horizontal = 10.dp, vertical = 3.dp),
            color = if (hasKey) colors.secondary else colors.tertiary, style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }

    if (hasKey && !editingKey) {
        val status = stringResource(R.string.provider_key_saved)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).testTag("providers.updateKey").semantics { stateDescription = status }
                    .frosted(14.dp)
                    .clickable(enabled = !saving, role = Role.Button) { editingKey = true }
                    .heightIn(min = AppSpacing.touchTarget).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "••••••••••", Modifier.weight(1f).clearAndSetSemantics {}, letterSpacing = 2.sp,
                    maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(stringResource(R.string.provider_update_key), color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
            IconButton(
                onClick = { confirmRemove = true }, enabled = !saving,
                modifier = Modifier.size(AppSpacing.touchTarget).testTag("providers.deleteKey"),
            ) {
                Icon(Icons.Outlined.Delete, stringResource(R.string.provider_remove_key), tint = MaterialTheme.colorScheme.error)
            }
        }
    } else {
        ProviderKeyField(
            value = draft, onValueChange = { draft = it; failed = false }, isError = invalidKey,
            modifier = Modifier.focusRequester(keyFocus).testTag("providers.key"),
            hasStoredKey = hasKey, enabled = !saving,
        )
        LaunchedEffect(editingKey) { if (editingKey) keyFocus.requestFocus() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasKey) {
                OutlinedButton(
                    onClick = { finishEditing(); draft = ""; editingKey = false; failed = false },
                    enabled = !saving, modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                ) { Text(stringResource(R.string.cancel)) }
            }
            ExpressivePrimaryButton(
                text = stringResource(R.string.provider_save_key),
                onClick = { submit(newKey = draft.trim()) },
                modifier = Modifier.weight(1f).testTag("providers.saveKey"),
                enabled = !saving && draft.isNotBlank() && !invalidKey, fillWidth = true,
            )
        }
        if (backend == RecognitionBackend.Cloud) {
            Text(
                stringResource(R.string.settings_gemini_help),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (failed) Text(stringResource(R.string.provider_save_error), color = MaterialTheme.colorScheme.error)
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.provider_remove_title, backend.providerName())) },
            text = { Text(stringResource(R.string.provider_remove_notice)) },
            confirmButton = {
                TextButton(
                    onClick = { confirmRemove = false; submit(newKey = "") },
                    modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                ) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { confirmRemove = false }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ModelChooser(backend: RecognitionBackend, model: String, enabled: Boolean, onSave: (String) -> Unit) {
    val models = remember(backend, model) {
        val defaults = when (backend) {
            RecognitionBackend.Cloud -> GeminiCloudRecognizer.SUPPORTED_MODELS
            RecognitionBackend.OpenAI -> NativeCloudClient.OPENAI_MODELS
            RecognitionBackend.Anthropic -> NativeCloudClient.ANTHROPIC_MODELS
            RecognitionBackend.XAI, RecognitionBackend.Local, RecognitionBackend.AICore ->
                error("Expected a provider with a selectable cloud model")
        }
        (defaults + model).distinct()
    }
    var expanded by remember { mutableStateOf(false) }
    var custom by remember(model) { mutableStateOf(false) }
    var draft by remember(model) { mutableStateOf(model) }
    val invalid = !NativeCloudClient.isValidModelId(draft.trim())
    val colors = MaterialTheme.colorScheme
    val modelLabel = stringResource(if (backend == RecognitionBackend.Cloud) R.string.settings_gemini_model_label else R.string.provider_model)
    Column {
        FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PanelHeading(Icons.Outlined.Layers, R.string.provider_model, Modifier.padding(end = 8.dp))
            Box {
                Row(
                    Modifier.testTag("providers.model").frosted(14.dp)
                        .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = modelLabel) { expanded = true }
                        .heightIn(min = AppSpacing.touchTarget).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(model, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelSmall,
                        fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.size(6.dp))
                    Icon(Icons.Outlined.UnfoldMore, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    models.forEach { id ->
                        DropdownMenuItem(
                            text = {
                                Text(if (id == models.first()) stringResource(R.string.provider_default_model, id) else id)
                            },
                            onClick = { expanded = false; if (id != model) onSave(id) },
                            trailingIcon = { if (id == model) Icon(Icons.Filled.Check, null) },
                            modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().testTag("providers.custom").clickable(enabled = enabled, role = Role.Button) {
                custom = !custom
                draft = model
            }.heightIn(min = AppSpacing.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Code, null, Modifier.size(21.dp), tint = colors.primary)
            Text(stringResource(R.string.provider_custom), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = colors.primary)
            Icon(if (custom) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                null, tint = colors.primary)
        }
        if (custom) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                label = { Text(stringResource(R.string.provider_model_id)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                isError = invalid, enabled = enabled, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("providers.modelDraft"),
            )
            Text(
                stringResource(if (invalid) R.string.provider_invalid_model else R.string.provider_model_help),
                Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (invalid) colors.error else colors.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { onSave(draft.trim()) }, enabled = enabled && !invalid && draft.trim() != model,
                modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget).testTag("providers.applyModel"),
            ) { Text(stringResource(R.string.provider_apply_model)) }
        }
    }
}

@Composable
private fun ConsentLink(settings: UserSettings, onConsent: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().testTag("providers.consent").clickable(role = Role.Button, onClick = onConsent)
            .heightIn(min = 68.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Outlined.VerifiedUser, null, tint = colors.secondary,
            modifier = Modifier.background(colors.secondaryContainer, CircleShape).padding(9.dp).size(22.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ai_data_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(
                    R.string.provider_consent_status, settings.recognitionBackend.providerName(),
                    settings.chatHealthPolicy.enabledCategories.size, settings.coachHealthPolicy.enabledCategories.size,
                    HealthCategory.entries.size,
                ),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
    }
}
