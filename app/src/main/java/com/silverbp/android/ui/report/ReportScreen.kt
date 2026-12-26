package com.silverbp.android.ui.report

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.sharing.sharePdf
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.paywall.GateReason
import com.silverbp.android.ui.paywall.LocalPaywallController
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun ReportScreen(
    onClose: () -> Unit = {},
    onOpenVisitSummary: () -> Unit = {},
    onCsvExport: () -> Unit = {},
    vm: ReportViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    // Premium gate (Phase 3): the app-wide hoisted paywall (PaywallHost). The
    // inline PDF upsell card's CTA opens it with the PdfDetail reason.
    val paywall = LocalPaywallController.current

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.report_screen_title),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cancel))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            RangeChips(state.range, vm::setRange)

            ExpressiveSecondaryButton(
                text = stringResource(R.string.visit_summary_title),
                onClick = onOpenVisitSummary,
                icon = Icons.Filled.Description,
                fillWidth = true,
            )

            ExpressiveSecondaryButton(
                text = stringResource(R.string.csv_export_title),
                onClick = onCsvExport,
                icon = Icons.Filled.TableChart,
                fillWidth = true,
            )

            StandardCard {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Icon(
                        Icons.Filled.PictureAsPdf,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(64.dp)
                            .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.medium)
                            .padding(AppSpacing.sectionGap),
                    )
                    Text(
                        stringResource(R.string.report_title),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        stringResource(R.string.report_range_count, state.readings.size),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.hasMedicationRecords) {
                        Text(
                            stringResource(R.string.report_med_records, state.prescriptionChanges, state.doseLogs),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (state.isGenerating) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (state.generatedFile == null) {
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.generate_report) + if (state.isGenerating) "…" else "",
                        onClick = { vm.generate { /* file ready in state */ } },
                        icon = Icons.Filled.Description,
                        enabled = state.canGenerate,
                        fillWidth = true,
                    )
                } else {
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.generate_report),
                        onClick = { vm.generate { /* file ready in state */ } },
                        icon = Icons.Filled.Description,
                        enabled = state.canGenerate,
                        fillWidth = true,
                    )
                }
                state.errorMessage?.let { error ->
                    Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }

            state.generatedFile?.let { file ->
                StandardCard {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(file.name, style = MaterialTheme.typography.labelLarge)
                            Text(
                                stringResource(R.string.report_file_size_kb, file.length() / 1024),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.share),
                        onClick = { context.sharePdf(file) },
                        icon = Icons.Filled.Share,
                        fillWidth = true,
                    )
                }
            }

            // Premium tiering note (Phase 3): the free summary PDF is never
            // blocked — this only tells the free user the per-reading table is a
            // Premium add-on and offers an upgrade. Hidden when premium (which is
            // always the case while PREMIUM_ENFORCED=false → zero behaviour change).
            if (!state.isPremium) {
                StandardCard(
                    title = stringResource(R.string.gate_pdf_detail_title),
                ) {
                    Text(
                        stringResource(R.string.gate_pdf_detail_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { paywall.show(GateReason.PdfDetail) }) {
                        Text(stringResource(R.string.gate_upgrade_cta))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RangeChips(current: ReportRange, onSelect: (ReportRange) -> Unit) {
    val pairs = listOf(
        ReportRange.ThisMonth to stringResource(R.string.range_this_month),
        ReportRange.LastMonth to stringResource(R.string.range_last_month),
        ReportRange.Last30 to stringResource(R.string.range_30d),
        ReportRange.Last90 to stringResource(R.string.range_90d),
        ReportRange.AllTime to stringResource(R.string.range_all),
    )
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val labelWidth = pairs.maxOf { measurer.measure(it.second, labelStyle).size.width }
    val density = LocalDensity.current
    val gap = with(density) { AppSpacing.itemGap.roundToPx() }
    val tabWidth = with(density) { maxOf(AppSpacing.touchTarget.roundToPx(), labelWidth + 2 * gap) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (tabWidth * pairs.size <= constraints.maxWidth) {
            SegmentedControl(
                options = pairs.map { it.second },
                selectedIndex = pairs.indexOfFirst { it.first == current },
                onSelect = { onSelect(pairs[it].first) },
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                maxItemsInEachRow = if (2 * tabWidth + gap <= constraints.maxWidth) 2 else 1,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                pairs.forEach { (range, label) ->
                    ExpressiveFilterChip(
                        modifier = Modifier.weight(1f),
                        label = label,
                        selected = current == range,
                        onClick = { onSelect(range) },
                    )
                }
            }
        }
    }
}
