package com.silverbp.android.ui.report

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.reporting.VisitSummaryPdf
import com.silverbp.android.reporting.shareFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.ZoneId

@Composable
fun VisitSummaryScreen(onClose: () -> Unit, vm: VisitSummaryViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val english = LocalConfiguration.current.locales[0].language != "zh"
    val text = state.summary?.text(english, ZoneId.systemDefault())
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var shareFailed by remember { mutableStateOf(false) }
    Scaffold(topBar = {
        AppTopBar(title = stringResource(R.string.visit_summary_title), navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cancel))
            }
        })
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                listOf(7, 30, 90).forEach { days ->
                    ExpressiveFilterChip(
                        label = stringResource(R.string.visit_summary_days, days),
                        selected = state.days == days,
                        onClick = { vm.setDays(days) },
                    )
                }
            }
            if (state.loading) CircularProgressIndicator()
            if (state.failed) {
                Text(stringResource(R.string.visit_summary_error))
                TextButton(onClick = vm::retry) { Text(stringResource(R.string.visit_summary_retry)) }
            }
            if (text != null) {
                val shareTitle = stringResource(R.string.visit_summary_title)
                val shareLabel = stringResource(R.string.share)
                StandardCard { SelectionContainer { Text(text) } }
                Text(stringResource(R.string.visit_summary_share_notice))
                ExpressiveSecondaryButton(
                    text = shareLabel,
                    icon = Icons.Filled.Share,
                    fillWidth = true,
                    onClick = {
                        shareFailed = false
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                            putExtra(Intent.EXTRA_SUBJECT, shareTitle)
                        }
                        runCatching { context.startActivity(Intent.createChooser(intent, shareLabel)) }
                            .onFailure { shareFailed = true }
                    },
                )
                ExpressiveSecondaryButton(
                    text = stringResource(R.string.visit_summary_pdf),
                    icon = Icons.Filled.Share,
                    fillWidth = true,
                    enabled = !exporting,
                    onClick = {
                        val summary = state.summary ?: return@ExpressiveSecondaryButton
                        exporting = true
                        shareFailed = false
                        val zone = ZoneId.systemDefault()
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) { VisitSummaryPdf.render(context, summary, english, zone) }
                                shareFile(context, file, "application/pdf")
                            } catch (error: CancellationException) { throw error }
                            catch (_: Exception) { shareFailed = true }
                            finally { exporting = false }
                        }
                    },
                )
                if (shareFailed) Text(stringResource(R.string.visit_summary_share_error))
            }
        }
    }
}
