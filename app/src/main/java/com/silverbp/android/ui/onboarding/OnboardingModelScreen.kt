package com.silverbp.android.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.chat.chatOptional
import com.silverbp.android.core.NetworkInfo
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.DeviceCapabilities
import com.silverbp.android.recognition.DeviceCapabilities.RecommendedBackend
import com.silverbp.android.recognition.ModelBootstrap
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.ModelVariant
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.approxSizeLabel
import com.silverbp.android.ui.components.rememberCellularDownloadGate
import com.silverbp.android.ui.components.rememberModelDownloadPermissionGate
import com.silverbp.android.ui.settings.ProviderKeyField
import com.silverbp.android.ui.settings.GeminiPaidConfirmation
import com.silverbp.android.ui.settings.cloudProviderTitle
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.launch

private const val AI_STUDIO_KEY_URL = "https://aistudio.google.com/app/apikey"

private fun RecommendedBackend.toBackend(): RecognitionBackend? = when (this) {
    RecommendedBackend.AICore -> RecognitionBackend.AICore
    RecommendedBackend.OnDevice -> RecognitionBackend.Local
    RecommendedBackend.None -> null
}

/**
 * First-launch AI backend picker. Shown by [com.silverbp.android.ui.nav.AppNavHost]
 * after onboarding is complete but before the Google sign-in gate, whenever
 * `pickedAiBackend` is still false. Only pre-select a suitable on-device model.
 *
 * The on-device choice only kicks off the multi-GB download when on Wi-Fi and
 * after an explicit confirm; the "type readings myself" escape hatch sets the
 * flag and proceeds without any download. [onCompleted] runs exactly once and
 * releases HOME.
 */
@Composable
fun OnboardingModelScreen(onCompleted: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val requestModelDownloadPermission = rememberModelDownloadPermissionGate()

    var recommended by remember { mutableStateOf<RecommendedBackend?>(null) }
    var selected by remember { mutableStateOf<RecognitionBackend?>(null) }
    // Do not reuse typed credentials after switching to another provider.
    var apiKey by remember(selected) { mutableStateOf("") }
    var paidConfirmed by remember(selected, apiKey) { mutableStateOf(false) }
    var keyError by remember(selected) { mutableStateOf(false) }
    var saveError by remember(selected) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var showDownloadDialog by remember { mutableStateOf(false) }

    // On-device model choice. Pre-select the RAM-appropriate variant (E4B on
    // roomy phones, else E2B); the user can switch in the chooser below.
    val recommendedVariantId = remember { ModelCatalog.recommended(context).id }
    var selectedVariantId by remember { mutableStateOf(recommendedVariantId) }
    val chosenVariant = ModelCatalog.byId(selectedVariantId)

    // Cellular-download gate (toggle lives in Advanced Settings; off by default,
    // so on a first launch over mobile data the download simply defers to Wi-Fi).
    val settings by ServiceLocator.userSettings.flow
        .collectAsStateWithLifecycle(initialValue = UserSettings())
    val cellularGate = rememberCellularDownloadGate(settings.allowDownloadOverCellular)

    // Compute the recommendation once (AICore availability is a suspend probe).
    LaunchedEffect(Unit) {
        val rec = DeviceCapabilities.recommendBackend(context)
        recommended = rec
        selected = rec.toBackend()
    }

    fun applyAndFinish(backend: RecognitionBackend, download: Boolean, allowMetered: Boolean = false) {
        if (saving) return
        if (backend == RecognitionBackend.Cloud && !paidConfirmed) return
        val key = apiKey.trim()
        if (backend.isCloud && !NativeCloudClient.isValidApiKey(key, backend)) {
            keyError = true
            return
        }
        saving = true
        scope.launch {
            val s = ServiceLocator.userSettings
            val saved = chatOptional {
                if (backend.isCloud) {
                    s.setCloudProvider(
                        backend, key = key, select = true,
                        confirmGeminiPaid = backend == RecognitionBackend.Cloud && paidConfirmed,
                    )
                } else {
                    s.setRecognitionBackend(backend)
                    if (backend == RecognitionBackend.Local) s.setSelectedModelId(chosenVariant.id)
                }
                s.setPickedAiBackend(true)
            }
            if (saved == null) {
                saveError = true
                saving = false
                return@launch
            }
            // Kick off any background model work AFTER the flag is set so the
            // HOME ModelLoadBanner reflects progress. These return immediately.
            if (backend == RecognitionBackend.Local && download) {
                ModelBootstrap.downloadAndPreload(context, chosenVariant, allowMetered = allowMetered)
            } else if (backend == RecognitionBackend.AICore) {
                ModelBootstrap.preloadAICore(context)
            }
            onCompleted()
        }
    }

    fun onContinue(choice: RecognitionBackend) {
        if (choice != selected) return
        when (choice) {
            RecognitionBackend.Local ->
                if (!NetworkInfo.isMetered(context)) {
                    showDownloadDialog = true
                } else {
                    // On mobile data: confirm when the user has allowed cellular
                    // downloads, otherwise show the Wi-Fi-only notice and finish
                    // without downloading (it'll be ready in Settings on Wi-Fi).
                    cellularGate.request(
                        approxSizeLabel(chosenVariant.approxSizeGB),
                        onProceed = { allowMetered ->
                            requestModelDownloadPermission {
                                applyAndFinish(
                                    RecognitionBackend.Local,
                                    download = true,
                                    allowMetered = allowMetered,
                                )
                            }
                        },
                        onBlocked = { applyAndFinish(RecognitionBackend.Local, download = false) },
                    )
                }
            RecognitionBackend.Cloud, RecognitionBackend.OpenAI,
            RecognitionBackend.Anthropic, RecognitionBackend.XAI,
            RecognitionBackend.AICore -> applyAndFinish(choice, download = false)
        }
    }

    if (showDownloadDialog) {
        AlertDialog(
            onDismissRequest = { showDownloadDialog = false },
            title = { Text(stringResource(R.string.onboarding_model_download_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.onboarding_model_download_body,
                        approxSizeLabel(chosenVariant.approxSizeGB),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDownloadDialog = false
                    requestModelDownloadPermission {
                        applyAndFinish(RecognitionBackend.Local, download = true)
                    }
                }) { Text(stringResource(R.string.onboarding_model_download_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showDownloadDialog = false
                    applyAndFinish(RecognitionBackend.Local, download = false)
                }) { Text(stringResource(R.string.onboarding_model_download_later)) }
            },
        )
    }

    Scaffold { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            OnboardingHeroIcon(icon = Icons.Filled.AutoAwesome)
            Text(
                stringResource(R.string.onboarding_model_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(R.string.onboarding_model_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val choice = selected
            if (recommended == null) {
                Spacer(Modifier.size(AppSpacing.screenV))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Column
            }

            // On-device
            OptionCard(
                title = stringResource(R.string.onboarding_model_local_title),
                desc = stringResource(R.string.onboarding_model_local_desc),
                selected = selected == RecognitionBackend.Local,
                recommended = recommended == RecommendedBackend.OnDevice,
                onSelect = { if (!saving) selected = RecognitionBackend.Local },
            )

            for (provider in RecognitionBackend.entries.filter { it.isCloud }) {
                val gemini = provider == RecognitionBackend.Cloud
                OptionCard(
                    title = stringResource(if (gemini) R.string.onboarding_model_cloud_title else cloudProviderTitle(provider)),
                    desc = stringResource(when (provider) {
                        RecognitionBackend.Cloud -> R.string.onboarding_model_cloud_desc
                        RecognitionBackend.XAI -> R.string.provider_xai_onboarding
                        else -> R.string.provider_onboarding
                    }),
                    selected = selected == provider,
                    recommended = false,
                    onSelect = { if (!saving) selected = provider },
                ) {
                    if (selected == provider) {
                        if (gemini) {
                            ExpressiveSecondaryButton(
                                text = stringResource(R.string.onboarding_model_cloud_get_key),
                                onClick = { uriHandler.openUri(AI_STUDIO_KEY_URL) },
                            )
                            Text(
                                stringResource(R.string.onboarding_model_cloud_key_help),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        key(provider) {
                            ProviderKeyField(
                                value = apiKey,
                                onValueChange = {
                                    apiKey = it
                                    keyError = false
                                    saveError = false
                                },
                                isError = keyError,
                                enabled = !saving,
                            )
                            if (gemini) {
                                GeminiPaidConfirmation(paidConfirmed, { paidConfirmed = it }, enabled = !saving)
                            }
                        }
                    }
                }
            }

            // AICore — only when usable (recommended exactly when available).
            if (recommended == RecommendedBackend.AICore) {
                OptionCard(
                    title = stringResource(R.string.onboarding_model_aicore_title),
                    desc = stringResource(R.string.onboarding_model_aicore_desc),
                    selected = selected == RecognitionBackend.AICore,
                    recommended = true,
                    onSelect = { if (!saving) selected = RecognitionBackend.AICore },
                )
            }

            // On-device model chooser — its own card, shown only when the
            // on-device backend is selected. Pre-selects the RAM-appropriate
            // variant; the user can switch.
            if (selected == RecognitionBackend.Local) {
                StandardCard(title = stringResource(R.string.onboarding_model_choose_variant)) {
                    ModelCatalog.variants.forEachIndexed { index, variant ->
                        if (index > 0) HorizontalDivider()
                        VariantChooserRow(
                            variant = variant,
                            selected = selectedVariantId == variant.id,
                            recommended = variant.id == recommendedVariantId,
                            onSelect = { selectedVariantId = variant.id },
                        )
                    }
                    if (NetworkInfo.isMetered(context) && !settings.allowDownloadOverCellular) {
                        Spacer(Modifier.size(AppSpacing.tight))
                        Text(
                            stringResource(R.string.onboarding_model_local_wifi_needed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.size(AppSpacing.itemGap))
            if (saveError) {
                Text(stringResource(R.string.provider_save_error), color = MaterialTheme.colorScheme.error)
            }
            ExpressivePrimaryButton(
                text = stringResource(R.string.onboarding_model_confirm),
                onClick = { choice?.let { onContinue(it) } },
                enabled = !saving && choice != null && (choice != RecognitionBackend.Cloud || paidConfirmed),
                fillWidth = true,
            )
            TextButton(
                onClick = { applyAndFinish(RecognitionBackend.Local, download = false) },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(R.string.onboarding_model_skip),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun OptionCard(
    title: String,
    desc: String,
    selected: Boolean,
    recommended: Boolean,
    onSelect: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    StandardCard(
        modifier = Modifier
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = MaterialTheme.colorScheme.primary,
                    unselectedColor = MaterialTheme.colorScheme.outline,
                ),
            )
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
                if (recommended) RecommendedLabel()
                Text(
                    title,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        extra()
    }
}

/**
 * A selectable on-device model row in the onboarding picker: a leading
 * RadioButton, the variant name + approximate download size, a "recommended"
 * chip on the RAM-appropriate one, and the variant's one-line notes. Lighter
 * than the Settings [com.silverbp.android.ui.settings.AdvancedSettingsScreen]
 * row — no download/delete actions, just the choice.
 */
@Composable
private fun VariantChooserRow(
    variant: ModelVariant,
    selected: Boolean,
    recommended: Boolean,
    onSelect: () -> Unit,
) {
    // Strip the catalog's parenthetical qualifier ("Gemma 4 E2B (Recommended)"
    // → "Gemma 4 E2B"); onboarding shows its own RAM-based recommendation badge.
    val name = stringResource(variant.displayNameRes).substringBefore(" (")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = AppSpacing.touchTarget)
            .padding(vertical = AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.primary,
                unselectedColor = MaterialTheme.colorScheme.outline,
            ),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(
                approxSizeLabel(variant.approxSizeGB),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (recommended) RecommendedLabel()
            Text(
                stringResource(onboardingBlurbRes(variant.id)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Plain-language one-liner per variant for the onboarding chooser. */
@StringRes
private fun onboardingBlurbRes(variantId: String): Int = when (variantId) {
    "gemma-4-E2B-it" -> R.string.onboarding_model_blurb_e2b
    "gemma-4-E4B-it" -> R.string.onboarding_model_blurb_e4b
    else -> R.string.onboarding_model_blurb_other
}

@Composable
private fun RecommendedLabel() {
    ReadingStatusLabel(
        text = stringResource(R.string.onboarding_model_recommended),
        status = ReadingStatus.Normal,
        icon = Icons.Filled.Star,
        pill = true,
    )
}
