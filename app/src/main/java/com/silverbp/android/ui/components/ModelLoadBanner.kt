package com.silverbp.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun ModelLoadBanner(phase: ModelLoadPhase, modifier: Modifier = Modifier) {
    val message = when (phase) {
        ModelLoadPhase.Ready -> return
        ModelLoadPhase.Idle -> stringResource(R.string.model_idle)
        is ModelLoadPhase.Downloading -> {
            val pct = (phase.fraction * 100f).toInt().coerceIn(0, 100)
            stringResource(R.string.model_downloading, pct)
        }
        ModelLoadPhase.Loading -> stringResource(R.string.model_loading)
        is ModelLoadPhase.Failed -> stringResource(R.string.model_failed, phase.message)
    }
    val failed = phase is ModelLoadPhase.Failed
    val colors = MaterialTheme.colorScheme
    StandardCard(
        modifier = modifier.padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.itemGap),
        containerColor = if (failed) colors.errorContainer else colors.primaryContainer,
        contentPadding = AppSpacing.compactCardPadding,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Icon(
                imageVector = if (failed) Icons.Filled.Warning else Icons.Filled.Info,
                contentDescription = null,
                tint = if (failed) colors.onErrorContainer else colors.onPrimaryContainer,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (failed) colors.onErrorContainer else colors.onSurface,
            )
        }
        if (phase is ModelLoadPhase.Downloading) {
            LinearProgressIndicator(
                progress = { phase.fraction },
                modifier = Modifier.fillMaxWidth(),
                trackColor = colors.surface,
            )
        } else if (phase is ModelLoadPhase.Loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), trackColor = colors.surface)
        }
    }
}
