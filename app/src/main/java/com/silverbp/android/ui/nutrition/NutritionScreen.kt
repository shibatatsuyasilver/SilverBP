package com.silverbp.android.ui.nutrition

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.nutrition.MealType
import com.silverbp.android.nutrition.SodiumLevel
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.BarcodeRegion
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.capture.PhotoConsentDialog
import com.silverbp.android.ui.capture.photoRestriction
import com.silverbp.android.ui.coach.components.GoalRing
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ModelLoadBanner
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.approxSizeLabel
import com.silverbp.android.ui.components.rememberCellularDownloadGate
import com.silverbp.android.ui.components.rememberModelDownloadPermissionGate
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NutritionScreen(
    onOpenConfirmNew: () -> Unit,
    onOpenConfirmEdit: (String) -> Unit,
    onOpenBarcode: () -> Unit,
    vm: NutritionViewModel = viewModel(),
    copyVm: MealCopyViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val copyState by copyVm.state.collectAsStateWithLifecycle()
    val favorites by copyVm.favorites.collectAsStateWithLifecycle(initialValue = emptyList())
    val capture by vm.capturePhase.collectAsStateWithLifecycle()
    val readiness by vm.readiness.collectAsStateWithLifecycle()
    PhotoConsentDialog(vm.photoConsent)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val cameraPermissionDenied = stringResource(R.string.camera_permission_denied)
    val requestModelDownloadPermission = rememberModelDownloadPermissionGate()
    // Gate the multi-GB model download on the active network: confirm before
    // spending mobile data (and only when the user has opted in via Settings).
    val downloadSettings by ServiceLocator.userSettings.flow
        .collectAsStateWithLifecycle(initialValue = UserSettings())
    val cellularGate = rememberCellularDownloadGate(downloadSettings.allowDownloadOverCellular)
    val downloadSizeLabel = approxSizeLabel(
        ModelCatalog.byId(downloadSettings.selectedModelId).approxSizeGB,
    )
    // Barcode lookup (Open Food Facts) only pays off in well-covered regions; hide
    // it elsewhere so Taiwan users aren't misled into scanning 超商 hot food.
    val barcodeSupported = remember { BarcodeRegion.isBarcodeSupported(context) }

    val gallery = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) vm.analyzeUri(uri, onOpenConfirmNew)
    }
    val camera = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bmp: Bitmap? ->
        if (bmp != null) vm.analyzeBitmap(bmp, onOpenConfirmNew)
    }
    // 相機需要 CAMERA 權限,未授權就啟動 TakePicturePreview 會擲出 SecurityException。
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            camera.launch(null)
        } else {
            scope.launch { snackbarHostState.showSnackbar(cameraPermissionDenied) }
        }
    }

    if (copyState.open) {
        QuickMealSheet(copyState, favorites, copyVm)
    } else {
        copyState.notice?.let { notice ->
            val message = stringResource(notice)
            LaunchedEffect(notice, message) {
                snackbarHostState.showSnackbar(message)
                copyVm.noticeShown()
            }
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(title = stringResource(R.string.tab_nutrition))
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(AppSpacing.tabContentPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            ) {
                ExpressivePrimaryButton(
                    text = stringResource(R.string.quick_meal_title),
                    onClick = copyVm::browse,
                    enabled = !copyState.busy,
                    icon = Icons.Filled.Bolt,
                    fillWidth = true,
                )
                DailySummaryCard(state)
                SodiumTrendCard(state)

                // On-device model not yet ready: show download/loading progress and
                // disable recognition until the model is fully downloaded and loaded.
                readiness.photoRestriction?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (readiness.showModelBanner) {
                    ModelLoadBanner(phase = readiness.phase)
                    if (readiness.backend == RecognitionBackend.Local &&
                        (readiness.phase is ModelLoadPhase.Idle || readiness.phase is ModelLoadPhase.Failed)
                    ) {
                        ExpressivePrimaryButton(
                            text = stringResource(R.string.nutrition_download_model_cta),
                            onClick = {
                                requestModelDownloadPermission {
                                    cellularGate.request(
                                        downloadSizeLabel,
                                        onProceed = { allowMetered -> vm.downloadModel(allowMetered) },
                                        onBlocked = {},
                                    )
                                }
                            },
                            fillWidth = true,
                        )
                    }
                }

                val config = LocalConfiguration.current
                val actionsPerRow = if (config.screenWidthDp >= 340 * config.fontScale) 2 else 1
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    maxItemsInEachRow = actionsPerRow,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.nutrition_photo_short),
                        onClick = {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.CAMERA,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                camera.launch(null)
                            } else {
                                cameraPermission.launch(Manifest.permission.CAMERA)
                            }
                        },
                        icon = Icons.Filled.PhotoCamera,
                        enabled = readiness.ready,
                        modifier = Modifier.weight(1f),
                    )
                    if (barcodeSupported) {
                        ExpressiveSecondaryButton(
                            text = stringResource(R.string.nutrition_scan_barcode),
                            onClick = onOpenBarcode,
                            icon = Icons.Filled.QrCodeScanner,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    maxItemsInEachRow = actionsPerRow,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.nutrition_pick_gallery),
                        onClick = {
                            gallery.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        icon = Icons.Filled.PhotoLibrary,
                        enabled = readiness.ready,
                        modifier = Modifier.weight(1f),
                    )
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.nutrition_add_manual),
                        onClick = { vm.stageManual(); onOpenConfirmNew() },
                        icon = Icons.Filled.Edit,
                        modifier = Modifier.weight(1f),
                    )
                }

                StandardCard(title = stringResource(R.string.nutrition_recent_title)) {
                    if (state.recent.isEmpty()) {
                        Text(
                            stringResource(R.string.nutrition_today_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.recent.take(20).forEachIndexed { idx, log ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        MealRow(log) { onOpenConfirmEdit(log.id.toString()) }
                        MealActions(log, favorites, copyVm, enabled = !copyState.busy)
                    }
                }
            }

            when (val phase = capture) {
                NutritionCapturePhase.Analyzing -> CaptureOverlay {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(AppSpacing.itemGap))
                    Text(stringResource(R.string.nutrition_analyzing), color = MaterialTheme.colorScheme.onSurface)
                }
                is NutritionCapturePhase.Error -> CaptureOverlay {
                    Text(
                        phase.message,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(AppSpacing.sectionGap))
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.nutrition_manual_entry),
                        onClick = { vm.resetCapture(); onOpenConfirmNew() },
                    )
                    Spacer(Modifier.height(AppSpacing.itemGap))
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.cancel),
                        onClick = { vm.resetCapture() },
                    )
                }
                NutritionCapturePhase.NeedsModel -> CaptureOverlay {
                    val modelPhase by ServiceLocator.modelLoadStatus.phase
                        .collectAsStateWithLifecycle()
                    Text(
                        stringResource(R.string.nutrition_needs_model_title),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(AppSpacing.tight))
                    val nano = readiness.backend == RecognitionBackend.AICore
                    Text(
                        stringResource(if (nano) R.string.photo_nutrition_nano else R.string.nutrition_needs_model_body),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(AppSpacing.sectionGap))
                    // Progress while the model downloads / loads (reuses the banner).
                    if (!nano) {
                        ModelLoadBanner(phase = modelPhase)
                        when (modelPhase) {
                            ModelLoadPhase.Ready -> {
                                Text(
                                    stringResource(R.string.nutrition_model_ready_reselect),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Spacer(Modifier.height(AppSpacing.itemGap))
                                ExpressivePrimaryButton(
                                    text = stringResource(R.string.nutrition_done),
                                    onClick = { vm.resetCapture() },
                                )
                            }
                            is ModelLoadPhase.Downloading, ModelLoadPhase.Loading -> Unit
                            else -> {
                                ExpressivePrimaryButton(
                                    text = stringResource(R.string.nutrition_download_model_cta),
                                    onClick = {
                                        requestModelDownloadPermission {
                                            cellularGate.request(
                                                downloadSizeLabel,
                                                onProceed = { allowMetered -> vm.downloadModel(allowMetered) },
                                                onBlocked = {},
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(AppSpacing.itemGap))
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.nutrition_manual_entry),
                        onClick = { vm.resetCapture(); onOpenConfirmNew() },
                    )
                    Spacer(Modifier.height(AppSpacing.tight))
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.cancel),
                        onClick = { vm.resetCapture() },
                    )
                }
                NutritionCapturePhase.ModelLoading -> CaptureOverlay {
                    val modelPhase by ServiceLocator.modelLoadStatus.phase
                        .collectAsStateWithLifecycle()
                    Text(
                        stringResource(R.string.nutrition_model_loading_title),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(AppSpacing.tight))
                    Text(
                        stringResource(R.string.nutrition_model_loading_body),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(AppSpacing.sectionGap))
                    ModelLoadBanner(phase = modelPhase)
                    if (modelPhase is ModelLoadPhase.Ready) {
                        Text(
                            stringResource(R.string.nutrition_model_ready_reselect),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(AppSpacing.itemGap))
                        ExpressivePrimaryButton(
                            text = stringResource(R.string.nutrition_done),
                            onClick = { vm.resetCapture() },
                        )
                    }
                    Spacer(Modifier.height(AppSpacing.itemGap))
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.nutrition_manual_entry),
                        onClick = { vm.resetCapture(); onOpenConfirmNew() },
                    )
                    Spacer(Modifier.height(AppSpacing.tight))
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.cancel),
                        onClick = { vm.resetCapture() },
                    )
                }
                NutritionCapturePhase.Idle -> Unit
            }
        }
    }
}

@Composable
private fun CaptureOverlay(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.65f),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(AppSpacing.screenH),
            contentAlignment = Alignment.Center,
        ) {
            StandardCard {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun DailySummaryCard(state: NutritionUiState) {
    val colors = LocalSilverBpColors.current
    StandardCard(
        title = stringResource(R.string.nutrition_today_title),
        titleTrailing = {
            Row(
                modifier = Modifier
                    .background(colors.cautionContainer, PillShape)
                    .padding(horizontal = 10.dp, vertical = AppSpacing.tight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = colors.caution, modifier = Modifier.size(16.dp))
                Text(
                    stringResource(R.string.nutrition_estimate_tag),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.caution,
                )
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.cardPadding),
        ) {
            if (state.todaySodiumMg != null && state.sodiumTargetMg > 0) {
                GoalRing(
                    ratio = (state.todaySodiumMg / state.sodiumTargetMg).toFloat(),
                    icon = Icons.Filled.Restaurant,
                    sizeDp = 76,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
                Text(
                    stringResource(
                        R.string.nutrition_sodium_summary,
                        nutritionNumber(state.todaySodiumMg),
                        state.sodiumTargetMg,
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    stringResource(R.string.nutrition_calories_summary, nutritionNumber(state.todayCalories)),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            stringResource(
                R.string.nutrition_macros_summary,
                nutritionNumber(state.todayProteinG),
                nutritionNumber(state.todayCarbsG),
                nutritionNumber(state.todayFatG),
            ),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.today.any {
                it.sodiumMg == null || it.calories == null || it.proteinG == null || it.carbsG == null || it.fatG == null
            }
        ) {
            Text(
                stringResource(R.string.quick_known_only),
                style = MaterialTheme.typography.bodySmall,
                color = colors.caution,
            )
        }
    }
}

@Composable
private fun SodiumTrendCard(state: NutritionUiState) {
    val days = state.last7DaysSodium
    if (days.isEmpty()) return
    // Follow the in-app language (per-app locale), not the device locale —
    // Locale.getDefault() returns the device locale here and would render the
    // weekday labels in Chinese even when English is selected.
    val locale = LocalConfiguration.current.locales[0]
    val scaleMax = (days.mapNotNull { it.sodiumMg } + state.sodiumTargetMg.toDouble()).max().coerceAtLeast(1.0)
    StandardCard(title = stringResource(R.string.nutrition_trend_title)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            days.forEachIndexed { index, d ->
                val dayLabel = stringResource(
                    R.string.nutrition_sodium_day,
                    d.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale),
                    nutritionNumber(d.sodiumMg),
                )
                Column(
                    modifier = Modifier.weight(1f).clearAndSetSemantics { contentDescription = dayLabel },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
                ) {
                    if (d.sodiumMg == null) {
                        Text(stringResource(R.string.quick_dash), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        SodiumBar(d.sodiumMg, scaleMax, state.sodiumTargetMg, index == days.lastIndex)
                    }
                    Text(
                        d.date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SodiumBar(sodiumMg: Double, scaleMax: Double, target: Int, today: Boolean) {
    val frac = (sodiumMg / scaleMax).coerceIn(0.0, 1.0)
    val overTarget = sodiumMg > target
    val barColor = when {
        overTarget -> LocalSilverBpColors.current.danger
        today -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.74f)
    }
    val hatch = LocalSilverBpColors.current.dangerContainer
    Box(
        modifier = Modifier
            .width(23.dp)
            .height((4 + (52 * frac)).dp)
            .clip(RoundedCornerShape(6.dp))
            .background(barColor)
            .drawBehind {
                if (overTarget) {
                    var x = -size.height
                    while (x < size.width) {
                        drawLine(
                            color = hatch,
                            start = Offset(x, size.height),
                            end = Offset(x + size.height, 0f),
                            strokeWidth = 2.dp.toPx(),
                        )
                        x += 8.dp.toPx()
                    }
                }
            },
    )
}

@Composable
private fun MealRow(log: FoodLog, onClick: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val fmt = remember(locale) {
        DateTimeFormatter.ofPattern("MM/dd HH:mm", locale).withZone(ZoneId.systemDefault())
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .heightIn(min = AppSpacing.touchTarget)
            .padding(vertical = AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        log.photoFilename?.let { name ->
            AsyncImage(
                model = com.silverbp.android.core.PrivateImageFiles.photoFile(context.filesDir, name),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(52.dp).clip(MaterialTheme.shapes.extraSmall),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                log.description.ifBlank { stringResource(mealTypeLabel(log.mealType)) },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                fmt.format(log.timestamp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                stringResource(R.string.nutrition_calories_summary, nutritionNumber(log.calories)),
                style = MaterialTheme.typography.titleSmall,
            )
            if (log.sodiumMg == null) {
                Text(
                    stringResource(R.string.quick_sodium_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ReadingStatusLabel(
                    text = stringResource(sodiumLevelLabel(log.sodiumLevel)),
                    status = when (log.sodiumLevel) {
                        SodiumLevel.Low -> ReadingStatus.Normal
                        SodiumLevel.Mid -> ReadingStatus.Caution
                        SodiumLevel.High -> ReadingStatus.High
                    },
                    pill = true,
                )
            }
        }
    }
}

internal fun mealTypeLabel(mt: MealType): Int = when (mt) {
    MealType.Breakfast -> R.string.nutrition_meal_breakfast
    MealType.Lunch -> R.string.nutrition_meal_lunch
    MealType.Dinner -> R.string.nutrition_meal_dinner
    MealType.Snack -> R.string.nutrition_meal_snack
}

internal fun sodiumLevelLabel(lvl: SodiumLevel): Int = when (lvl) {
    SodiumLevel.Low -> R.string.nutrition_sodium_low
    SodiumLevel.Mid -> R.string.nutrition_sodium_mid
    SodiumLevel.High -> R.string.nutrition_sodium_high
}
