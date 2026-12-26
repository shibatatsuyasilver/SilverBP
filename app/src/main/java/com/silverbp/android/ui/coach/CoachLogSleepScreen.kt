package com.silverbp.android.ui.coach

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.health.connect.client.PermissionController
import com.silverbp.android.R
import com.silverbp.android.core.db.SleepLogEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.coach.components.CoachSectionHeader
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.colorForModule
import com.silverbp.android.ui.theme.AppSpacing
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoachLogSleepScreen(onClose: () -> Unit) {
    val repo = remember { ServiceLocator.coachRepository }
    val scope = rememberCoroutineScope()
    val dayStart = remember { todayDayStartMillis() }

    var hours by remember { mutableFloatStateOf(7f) }
    var syncing by remember { mutableStateOf(false) }
    var syncStatus by remember { mutableStateOf<SleepSyncResult?>(null) }

    LaunchedEffect(dayStart) {
        repo.sleepForDay(dayStart)?.let {
            hours = (it.durationMin / 60f).coerceIn(4f, 12f)
        }
    }

    // Pull the last 14 days of sleep from Health Connect on demand and report
    // the outcome, so a silent permission/empty failure is no longer invisible.
    val doSync = {
        if (!syncing) {
            syncing = true
            scope.launch {
                val bridge = ServiceLocator.healthConnectBridge
                syncStatus = runCatching {
                    if (!bridge.hasSleepReadPermission()) {
                        SleepSyncResult.NeedsPermission
                    } else {
                        val zone = ZoneId.systemDefault()
                        val today = LocalDate.now(zone)
                        val entries = bridge.querySleep(today.minusDays(13), today, zone)
                        when {
                            entries == null -> SleepSyncResult.Failed
                            entries.isEmpty() -> SleepSyncResult.NoData
                            else -> {
                                val now = System.currentTimeMillis()
                                entries.forEach {
                                    repo.upsertSleep(
                                        SleepLogEntity(
                                            dayStart = it.dayStartMillis,
                                            durationMin = it.durationMin,
                                            sourceRaw = "hc",
                                            updatedAt = now,
                                        )
                                    )
                                }
                                SleepSyncResult.Synced(entries.size)
                            }
                        }
                    }
                }.getOrDefault(SleepSyncResult.Failed)
                repo.sleepForDay(dayStart)?.let {
                    hours = (it.durationMin / 60f).coerceIn(4f, 12f)
                }
                syncing = false
            }
        }
        Unit
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract(),
    ) {
        // Don't trust the callback payload (Android 15 HC quirk) — just re-sync,
        // which re-checks the granted permission directly.
        doSync()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.coach_log_sleep_title),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cancel))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            StandardCard {
                CoachSectionHeader(
                    icon = Icons.Filled.Bedtime,
                    tint = colorForModule(ModuleKey.Sleep),
                    title = stringResource(R.string.coach_log_sleep_duration),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${"%.1f".format(hours)} ${stringResource(R.string.coach_unit_hours)}",
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                }
                Slider(
                    value = hours,
                    onValueChange = { hours = it },
                    valueRange = 4f..12f,
                    steps = 15,                 // 0.5h granularity
                )
            }

            StandardCard {
                CoachSectionHeader(
                    icon = Icons.Filled.Sync,
                    title = stringResource(R.string.coach_sleep_sync_section),
                )
                when (val status = syncStatus) {
                    SleepSyncResult.NeedsPermission -> {
                        ReadingStatusLabel(
                            text = stringResource(R.string.coach_sleep_sync_needs_permission),
                            status = ReadingStatus.High,
                        )
                        ExpressiveSecondaryButton(
                            text = stringResource(R.string.coach_sleep_sync_grant),
                            onClick = {
                                val bridge = ServiceLocator.healthConnectBridge
                                permLauncher.launch(
                                    bridge.sleepReadPermissions + bridge.backgroundReadPermissions,
                                )
                            },
                            fillWidth = true,
                        )
                    }
                    is SleepSyncResult.Synced -> ReadingStatusLabel(
                        text = stringResource(R.string.coach_sleep_sync_synced, status.nights),
                        status = ReadingStatus.Normal,
                        pill = true,
                    )
                    SleepSyncResult.NoData -> Text(
                        stringResource(R.string.coach_sleep_sync_nodata),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    SleepSyncResult.Failed -> ReadingStatusLabel(
                        text = stringResource(R.string.coach_sleep_sync_failed),
                        status = ReadingStatus.High,
                    )
                    null -> Unit
                }
                ExpressiveSecondaryButton(
                    text = stringResource(
                        if (syncing) R.string.coach_sleep_syncing
                        else R.string.coach_sleep_sync_button,
                    ),
                    onClick = doSync,
                    icon = Icons.Filled.Sync,
                    enabled = !syncing,
                    fillWidth = true,
                )
            }

            ExpressivePrimaryButton(
                text = stringResource(R.string.coach_log_save),
                onClick = {
                    scope.launch {
                        repo.upsertSleep(
                            SleepLogEntity(
                                dayStart = dayStart,
                                durationMin = (hours * 60f).toInt(),
                                sourceRaw = "manual",
                                updatedAt = System.currentTimeMillis(),
                            )
                        )
                        onClose()
                    }
                },
                fillWidth = true,
            )
        }
    }
}

private sealed interface SleepSyncResult {
    data class Synced(val nights: Int) : SleepSyncResult
    data object NoData : SleepSyncResult
    data object NeedsPermission : SleepSyncResult
    data object Failed : SleepSyncResult
}
