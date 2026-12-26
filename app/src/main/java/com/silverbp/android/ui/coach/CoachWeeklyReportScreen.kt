package com.silverbp.android.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.coach.WeeklyReport
import com.silverbp.android.ui.coach.components.CoachSectionHeader
import com.silverbp.android.ui.coach.components.NarrationBlock
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.ui.exercise.WorkoutSafetyBanner
import com.silverbp.android.ui.exercise.rememberTrainingSafety
import com.silverbp.android.ui.paywall.GateReason
import com.silverbp.android.ui.paywall.LocalPaywallController
import com.silverbp.android.ui.theme.AppSpacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoachWeeklyReportScreen(
    onClose: () -> Unit,
    vm: CoachWeeklyReportViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val safety = rememberTrainingSafety()
    LaunchedEffect(safety) {
        if (safety != TrainingSafety.Allow) vm.feedback.reset()
    }
    // Premium gate (Phase 3): the app-wide hoisted paywall (PaywallHost). The
    // narration upsell CTA opens it with the AiCoach reason.
    val paywall = LocalPaywallController.current

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.coach_weekly_report_title),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cancel),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { vm.regenerate() }, enabled = !state.loading) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.coach_regenerate_report))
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
            if (state.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            state.error?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            state.report?.let { report -> ReportSummaryCard(report) }
            // Premium tiering (Phase 3): the report numbers above are FREE. Only
            // the AI-written narrative is gated. Free tier shows an upsell card in
            // place of the prose. Premium users can review and request feedback.
            // With PREMIUM_ENFORCED=false narrationPremium is always true → no change.
            if (safety != TrainingSafety.Allow) {
                WorkoutSafetyBanner(safety)
            } else if (!state.narrationPremium) {
                StandardCard {
                    CoachSectionHeader(
                        icon = Icons.Filled.AutoAwesome,
                        title = stringResource(R.string.coach_narration_title),
                    )
                    Text(
                        stringResource(R.string.gate_ai_coach_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.gate_ai_coach_body),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.gate_upgrade_cta),
                        onClick = { paywall.show(GateReason.AiCoach) },
                        icon = Icons.Filled.AutoAwesome,
                        fillWidth = true,
                    )
                }
            } else {
                state.report?.let { report ->
                    NarrationBlock(
                        controller = vm.feedback,
                        request = remember(report) { vm.narrator.weeklyReport(report) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReportSummaryCard(r: WeeklyReport) {
    StandardCard {
        CoachSectionHeader(
            icon = Icons.Filled.Insights,
            title = stringResource(R.string.coach_weekly_progress_title),
        )
        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            ReportLine(
                stringResource(R.string.systolic_full),
                stringResource(R.string.coach_ai_week_sbp, r.sbpMean, r.sbpDelta),
            )
            ReportLine(stringResource(R.string.coach_module_exercise), "${r.aerobicMin} / ${r.aerobicTarget} ${stringResource(R.string.coach_unit_minutes)}")
            ReportLine(stringResource(R.string.coach_module_sleep), "${"%.1f".format(r.sleepMeanH)} ${stringResource(R.string.coach_unit_hours)}")
            ReportLine(stringResource(R.string.coach_module_diet), stringResource(R.string.coach_sodium_days_over, r.sodiumDaysOver))
            ReportLine(stringResource(R.string.coach_module_medication), "${(r.medAdherence * 100).toInt()}%")
        }
    }
}

@Composable
private fun ReportLine(label: String, value: String) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = AppSpacing.itemGap),
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
