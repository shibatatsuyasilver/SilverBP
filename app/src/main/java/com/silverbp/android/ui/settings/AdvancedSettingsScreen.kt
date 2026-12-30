package com.silverbp.android.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.BpPrompt
import com.silverbp.android.recognition.DeviceCapabilities
import com.silverbp.android.recognition.ModelBootstrap
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.ModelDownloader
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.ModelVariant
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.VisionBackendOverride
import com.silverbp.android.ui.chat.CHAT_SYSTEM_PERSONA
import com.silverbp.android.ui.chat.HealthContextBadge
import com.silverbp.android.ui.chat.HealthContextReviewSheet
import com.silverbp.android.ui.chat.backendLabel
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.SwitchListRow
import com.silverbp.android.ui.components.approxSizeLabel
import com.silverbp.android.ui.components.rememberCellularDownloadGate
import com.silverbp.android.ui.components.rememberModelDownloadPermissionGate
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.launch

/**
 * Technical AI / model configuration split out of the main Settings screen so
 * the everyday screen stays uncluttered for elderly users. Reuses the same
 * [SettingsViewModel] (a fresh instance here, but both back onto the singleton
 * UserSettingsRepository, so changes persist and reflect on the main screen).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedSettingsScreen(
    onClose: () -> Unit = {},
    vm: SettingsViewModel = viewModel(),
    browseXai: Boolean = false,
    browseProvider: RecognitionBackend? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by vm.state.collectAsStateWithLifecycle()
    val modelPhase by ServiceLocator.modelLoadStatus.phase.collectAsStateWithLifecycle()
    val requestModelDownloadPermission = rememberModelDownloadPermissionGate()
    val cellularGate = rememberCellularDownloadGate(state.allowDownloadOverCellular)
    var hfToken by remember { mutableStateOf("") }
    // Bumped after a model delete so each ModelVariantRow re-reads the disk and
    // drops its "Downloaded" chip (file existence isn't a reactive State).
    var modelsRefresh by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<ModelVariant?>(null) }

    val downloader = remember(context) { ModelDownloader(context) }
    val localDownloaded = remember(state.selectedModelId, modelPhase, modelsRefresh) {
        downloader.isDownloaded(ModelCatalog.byId(state.selectedModelId))
    }

    val active = state.recognitionBackend
    var showConsent by remember(active) { mutableStateOf(false) }
    var editingPolicy by remember(active) { mutableStateOf<HealthContextScope?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val policyError = stringResource(R.string.ai_data_save_error)
    LaunchedEffect(vm, active) {
        vm.policySaveErrors.collect {
            showConsent = false
            snackbar.showSnackbar(policyError)
        }
    }
    if (showConsent) {
        ModalBottomSheet(onDismissRequest = { showConsent = false }) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(AppSpacing.screenH),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            ) {
                Text(stringResource(R.string.ai_data_title), style = MaterialTheme.typography.titleLarge)
                HealthContextScope.entries.forEach { policyScope ->
                    HealthContextBadge(policyScope, active, state.healthPolicy(policyScope), onClick = {
                        showConsent = false
                        editingPolicy = policyScope
                    })
                }
                if (active.isCloud && state.enableCoach) {
                    SwitchListRow(
                        title = stringResource(R.string.training_ai_cloud_consent, backendLabel(active)),
                        subtitle = stringResource(R.string.training_ai_cloud_disclosure),
                        checked = state.trainingCloudConsent,
                        onCheckedChange = { vm.setTrainingCloudConsent(it, active) },
                    )
                } else if (active == RecognitionBackend.AICore) {
                    Text(stringResource(R.string.ai_data_weekly_local), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    editingPolicy?.let { selected ->
        HealthContextReviewSheet(
            scope = selected,
            backend = active,
            initialPolicy = state.healthPolicy(selected),
            onDismiss = { editingPolicy = null },
            onConfirm = { preview, _ ->
                vm.setHealthContextPolicy(selected, preview.policy, preview.backend)
                editingPolicy = null
            },
        )
    }

    Scaffold(
        modifier = Modifier.providerBackdrop(providerDark),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Box(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.76f))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.widthIn(max = 640.dp)) { ProviderNavigation(active, onClose) }
                HorizontalDivider(Modifier.align(Alignment.BottomCenter))
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .clipToBounds()
                .wrapContentWidth()
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            ProviderSettings(
                browseXai = browseXai,
                browseProvider = browseProvider,
                settings = state,
                localDownloaded = localDownloaded,
                onActivate = vm::setRecognitionBackend,
                save = vm::saveCloudProvider,
                onGeminiPaidConfirmed = vm::setGeminiPaidConfirmed,
                onConsent = { showConsent = true },
                localControls = {
                    ModelCatalog.variants.forEach { variant ->
                        val isSelected = state.selectedModelId == variant.id
                        val isDownloaded = remember(variant.id, modelPhase, modelsRefresh) {
                            downloader.isDownloaded(variant)
                        }
                        val rowDownloadFraction = (modelPhase as? ModelLoadPhase.Downloading)
                            ?.takeIf { it.variantId == variant.id || (it.variantId == null && isSelected) }
                            ?.fraction
                        val rowLoading = modelPhase is ModelLoadPhase.Loading && isSelected
                        ModelVariantRow(
                            variant = variant,
                            isSelected = isSelected,
                            isDownloaded = isDownloaded,
                            onSelect = {
                                vm.setSelectedModelId(variant.id)
                                ModelBootstrap.switchTo(context, variant)
                            },
                            onDownload = {
                                requestModelDownloadPermission {
                                    cellularGate.request(
                                        approxSizeLabel(variant.approxSizeGB),
                                        onProceed = { allowMetered ->
                                            ModelBootstrap.downloadAndPreload(
                                                context,
                                                variant,
                                                hfToken.takeIf { it.isNotBlank() },
                                                allowMetered = allowMetered,
                                            )
                                        },
                                        onBlocked = {},
                                    )
                                }
                            },
                            onDelete = { pendingDelete = variant },
                            canDelete = !ServiceLocator.modelLoadStatus.isBusy,
                            inProgress = rowDownloadFraction != null || rowLoading,
                            downloadFraction = rowDownloadFraction,
                        )
                        HorizontalDivider()
                    }

                    (modelPhase as? ModelLoadPhase.Failed)?.let { failed ->
                        Spacer(Modifier.size(AppSpacing.tight))
                        Text(
                            stringResource(R.string.model_failed, failed.message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    OutlinedTextField(
                        value = hfToken,
                        onValueChange = { hfToken = it },
                        label = { Text(stringResource(R.string.settings_hf_token_label)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Text(
                        stringResource(R.string.settings_hf_token_help),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = AppSpacing.tight),
                    )

                    HorizontalDivider(Modifier.padding(vertical = AppSpacing.itemGap))

                    SwitchListRow(
                        title = stringResource(R.string.settings_allow_cellular_download_label),
                        subtitle = stringResource(R.string.settings_allow_cellular_download_help),
                        checked = state.allowDownloadOverCellular,
                        onCheckedChange = { vm.setAllowDownloadOverCellular(it) },
                    )
                },
            )

            val cardMargin = Modifier.padding(horizontal = AppSpacing.screenH)
            if (active == RecognitionBackend.Local) {
                StandardCard(cardMargin, title = stringResource(R.string.settings_model_tuning_section)) {
                    Text(stringResource(R.string.settings_max_tokens_label), fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.settings_max_tokens_help),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.size(AppSpacing.tight))
                    MaxTokensDropdown(
                        selected = state.maxNumTokens,
                        onSelect = { vm.setMaxNumTokens(it) },
                    )
                    Spacer(Modifier.size(AppSpacing.itemGap))
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.settings_apply_reload),
                        onClick = { ModelBootstrap.reloadCurrentVariant(context) },
                        enabled = !ServiceLocator.modelLoadStatus.isBusy,
                    )

                    HorizontalDivider(Modifier.padding(vertical = AppSpacing.itemGap))

                    Text(stringResource(R.string.settings_vision_backend_label), fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.settings_vision_backend_help),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.size(AppSpacing.tight))
                    val socHint = remember { DeviceCapabilities.currentSocModel() }
                    VisionBackendDropdown(
                        selected = state.visionBackendOverride,
                        socHint = socHint,
                        onSelect = { vm.setVisionBackendOverride(it) },
                    )

                    HorizontalDivider(Modifier.padding(vertical = AppSpacing.itemGap))

                    val selectedVariant = remember(state.selectedModelId) {
                        ModelCatalog.byId(state.selectedModelId)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_speculative_label), fontWeight = FontWeight.Medium)
                            Text(
                                if (selectedVariant.supportsSpeculativeDecoding) {
                                    stringResource(R.string.settings_speculative_supported_help)
                                } else {
                                    stringResource(
                                        R.string.settings_speculative_unsupported_help,
                                        stringResource(selectedVariant.displayNameRes),
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = state.enableSpeculativeDecoding,
                            onCheckedChange = { vm.setEnableSpeculativeDecoding(it) },
                            enabled = selectedVariant.supportsSpeculativeDecoding,
                        )
                    }

                    HorizontalDivider(Modifier.padding(vertical = AppSpacing.itemGap))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.settings_ocr_prompt_label),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.setSystemPrompt("") }) {
                            Text(stringResource(R.string.settings_action_reset))
                        }
                    }
                    Text(
                        stringResource(R.string.settings_ocr_prompt_help),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.size(AppSpacing.tight))
                    OutlinedTextField(
                        value = state.systemPrompt,
                        onValueChange = { vm.setSystemPrompt(it) },
                        placeholder = { Text(BpPrompt.defaultSystem.take(120) + "…") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 6,
                        maxLines = 14,
                    )
                }
            }

            // Android also offers a system-managed model outside the provider deck.
            if (active != RecognitionBackend.AICore) {
                Column(
                    cardMargin.fillMaxWidth().frosted(24.dp).padding(AppSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Text(stringResource(R.string.settings_backend_aicore_title), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.settings_backend_aicore_desc), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.provider_switch_notice), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(
                        onClick = { vm.setRecognitionBackend(RecognitionBackend.AICore) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
                    ) {
                        Text(stringResource(R.string.provider_activate, RecognitionBackend.AICore.providerName()),
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            } else {
                StandardCard(cardMargin, title = stringResource(R.string.settings_aicore_section)) {
                    Text(
                        stringResource(R.string.settings_aicore_help),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.size(AppSpacing.itemGap))
                    val socHint = remember { DeviceCapabilities.currentSocModel() }
                    if (socHint.isNotEmpty()) {
                        Text(
                            stringResource(R.string.settings_aicore_soc, socHint),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Spacer(Modifier.size(AppSpacing.tight))
                    when (val phase = modelPhase) {
                        is ModelLoadPhase.Downloading -> {
                            val pct = (phase.fraction * 100f).toInt().coerceIn(0, 100)
                            LinearProgressIndicator(
                                progress = { phase.fraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                stringResource(R.string.settings_aicore_downloading, pct),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = AppSpacing.tight),
                            )
                        }
                        is ModelLoadPhase.Loading -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                stringResource(R.string.settings_aicore_warming),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = AppSpacing.tight),
                            )
                        }
                        is ModelLoadPhase.Ready -> {
                            ReadingStatusLabel(
                                stringResource(R.string.settings_aicore_ready),
                                status = ReadingStatus.Normal,
                                pill = true,
                            )
                        }
                        is ModelLoadPhase.Failed -> {
                            Text(
                                stringResource(R.string.settings_aicore_failed, phase.message),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        ModelLoadPhase.Idle -> {
                            Text(
                                stringResource(R.string.settings_aicore_idle),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Spacer(Modifier.size(AppSpacing.itemGap))
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.settings_aicore_check_button),
                        onClick = { ModelBootstrap.preloadAICore(context) },
                        enabled = !ServiceLocator.modelLoadStatus.isBusy,
                    )
                    Spacer(Modifier.size(AppSpacing.itemGap))
                    Text(
                        stringResource(R.string.settings_aicore_unavailable_help),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // ===== Chat persona (system-prompt override) =====
            StandardCard(cardMargin, title = stringResource(R.string.settings_chat_section)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.settings_chat_persona_label),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { vm.setChatPersona("") }) {
                        Text(stringResource(R.string.settings_action_reset))
                    }
                }
                Text(
                    stringResource(R.string.settings_chat_persona_help),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.size(AppSpacing.tight))
                OutlinedTextField(
                    value = state.chatPersona,
                    onValueChange = { vm.setChatPersona(it) },
                    placeholder = { Text(CHAT_SYSTEM_PERSONA.take(120) + "…") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 12,
                )
            }
        }

        pendingDelete?.let { variant ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text(stringResource(R.string.model_delete_dialog_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.model_delete_dialog_message,
                            stringResource(variant.displayNameRes),
                            variant.approxSizeGB,
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingDelete = null
                        scope.launch {
                            ModelBootstrap.deleteVariant(context, variant)
                            modelsRefresh++
                        }
                    }) {
                        Text(
                            stringResource(R.string.action_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun ModelVariantRow(
    variant: ModelVariant,
    isSelected: Boolean,
    isDownloaded: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    canDelete: Boolean,
    inProgress: Boolean,
    downloadFraction: Float? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.tight)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = isSelected,
                    enabled = isDownloaded,
                    role = Role.RadioButton,
                    onClick = onSelect,
                )
                .heightIn(min = AppSpacing.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = isSelected, onClick = null, enabled = isDownloaded)
            Spacer(Modifier.size(AppSpacing.itemGap))
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(variant.displayNameRes), style = MaterialTheme.typography.titleSmall)
                Text(
                    "%.2f GB · %s".format(variant.approxSizeGB, stringResource(variant.notesRes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isDownloaded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReadingStatusLabel(
                    text = stringResource(R.string.model_chip_downloaded),
                    status = ReadingStatus.Normal,
                    pill = true,
                    modifier = Modifier.weight(1f, fill = false),
                )
                TextButton(onClick = onDelete, enabled = canDelete) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            val tint = if (inProgress) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
            OutlinedButton(
                onClick = onDownload, enabled = !inProgress,
                border = BorderStroke(1.dp, tint.copy(alpha = 0.65f)),
            ) {
                Text(
                    stringResource(if (inProgress) R.string.model_button_downloading else R.string.model_button_download),
                    color = tint,
                )
            }
        }
        if (downloadFraction != null) {
            val pct = (downloadFraction * 100f).toInt().coerceIn(0, 100)
            Spacer(Modifier.size(AppSpacing.tight))
            LinearProgressIndicator(
                progress = { downloadFraction },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.model_download_progress, pct),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 2.dp),
            )
        } else if (inProgress) {
            Spacer(Modifier.size(AppSpacing.tight))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun MaxTokensDropdown(selected: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val options = listOf(1024, 1536, 2048, 3072, 4096)
    Column {
        OutlinedTextField(
            value = selected.toString(),
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.settings_max_tokens_dropdown)) },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "▲" else "▼") }
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { v ->
                DropdownMenuItem(
                    text = { Text(v.toString()) },
                    onClick = { onSelect(v); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun VisionBackendDropdown(
    selected: VisionBackendOverride,
    socHint: String,
    onSelect: (VisionBackendOverride) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val display = when (selected) {
        VisionBackendOverride.Auto ->
            if (socHint.isNotEmpty()) "Auto (SoC=$socHint)" else "Auto"
        VisionBackendOverride.ForceGPU -> "Force GPU"
        VisionBackendOverride.ForceCPU -> "Force CPU"
    }
    Column {
        OutlinedTextField(
            value = display,
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.settings_vision_backend_dropdown)) },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "▲" else "▼") }
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            VisionBackendOverride.entries.forEach { v ->
                val label = when (v) {
                    VisionBackendOverride.Auto ->
                        if (socHint.isNotEmpty()) "Auto (SoC=$socHint)" else "Auto"
                    VisionBackendOverride.ForceGPU -> "Force GPU"
                    VisionBackendOverride.ForceCPU -> "Force CPU"
                }
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { onSelect(v); expanded = false },
                )
            }
        }
    }
}
