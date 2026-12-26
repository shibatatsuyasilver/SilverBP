package com.silverbp.android.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.silverbp.android.R
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.launch

@StringRes
internal fun cloudProviderTitle(backend: RecognitionBackend): Int = when (backend) {
    RecognitionBackend.Cloud -> R.string.settings_backend_cloud_title
    RecognitionBackend.OpenAI -> R.string.ai_data_openai
    RecognitionBackend.Anthropic -> R.string.ai_data_anthropic
    else -> error("Expected a cloud provider")
}

/** The saved key is never loaded into a text field or saved instance state. */
@Composable
internal fun ProviderKeyField(
    value: String,
    onValueChange: (String) -> Unit,
    isError: Boolean,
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
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        stringResource(if (isError) R.string.provider_invalid_key else R.string.provider_key_private),
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun CloudProviderSettings(
    settings: UserSettings,
    save: suspend (RecognitionBackend, String?, String?) -> Boolean,
) {
    val backend = settings.recognitionBackend
    val (hasKey, savedModel) = when (backend) {
        RecognitionBackend.Cloud -> settings.geminiApiKey.isNotEmpty() to settings.geminiModel
        RecognitionBackend.OpenAI -> settings.openAiApiKey.isNotEmpty() to settings.openAiModel
        RecognitionBackend.Anthropic -> settings.anthropicApiKey.isNotEmpty() to settings.anthropicModel
        else -> return
    }
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var model by remember(savedModel) { mutableStateOf(savedModel) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    val invalidKey = key.isNotEmpty() && !NativeCloudClient.isValidApiKey(key.trim(), backend)
    val invalidModel = !NativeCloudClient.isValidModelId(model.trim())

    fun submit(newKey: String?, newModel: String?) {
        saving = true
        scope.launch {
            failed = !save(backend, newKey, newModel)
            if (!failed) key = ""
            saving = false
        }
    }

    StandardCard(title = stringResource(cloudProviderTitle(backend))) {
        if (hasKey) {
            Text(stringResource(R.string.provider_key_saved), color = MaterialTheme.colorScheme.primary)
        }
        ProviderKeyField(
            value = key,
            onValueChange = { key = it; failed = false },
            isError = invalidKey,
            hasStoredKey = hasKey,
            enabled = !saving,
        )
        if (backend == RecognitionBackend.Cloud) {
            GeminiModelDropdown(selected = model, onSelect = { model = it })
            Text(stringResource(R.string.settings_gemini_help), style = MaterialTheme.typography.bodyMedium)
        } else {
            val defaultId = if (backend == RecognitionBackend.OpenAI) {
                NativeCloudClient.DEFAULT_OPENAI_MODEL
            } else NativeCloudClient.DEFAULT_ANTHROPIC_MODEL
            OutlinedTextField(
                value = model,
                onValueChange = { model = it; failed = false },
                label = { Text(stringResource(R.string.provider_model_id)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                isError = invalidModel,
                enabled = !saving,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (invalidModel) {
                Text(stringResource(R.string.provider_invalid_model), color = MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.provider_model_help), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = { model = defaultId },
                enabled = !saving && model != defaultId,
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.provider_default_model, defaultId)) }
        }
        if (failed) {
            Text(stringResource(R.string.provider_save_error), color = MaterialTheme.colorScheme.error)
        }
        ExpressivePrimaryButton(
            text = stringResource(R.string.save),
            onClick = { submit(key.trim().ifEmpty { null }, model.trim()) },
            enabled = !saving && !invalidKey && !invalidModel &&
                (key.isNotEmpty() || model.trim() != savedModel),
            fillWidth = true,
        )
        if (hasKey) {
            TextButton(
                onClick = { confirmRemove = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
                enabled = !saving,
            ) { Text(stringResource(R.string.provider_remove_key), color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.provider_remove_title, stringResource(cloudProviderTitle(backend)))) },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; submit("", null) }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun GeminiModelDropdown(selected: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.settings_gemini_model_label)) },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "▲" else "▼") }
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            GeminiCloudRecognizer.SUPPORTED_MODELS.forEach { id ->
                DropdownMenuItem(
                    text = { Text(id) },
                    onClick = { onSelect(id); expanded = false },
                )
            }
        }
    }
}
