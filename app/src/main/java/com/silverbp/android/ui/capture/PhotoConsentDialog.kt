package com.silverbp.android.ui.capture

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.ui.chat.backendLabel
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
internal fun PhotoConsentDialog(consent: PhotoConsent<Bitmap>) {
    val pending by consent.pending.collectAsStateWithLifecycle()
    val review = pending ?: return
    key(review) {
        Dialog(onDismissRequest = { review.decide(false) }) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(AppSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
                ) {
                    Text(stringResource(R.string.photo_review_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        backendLabel(review.backend),
                        style = MaterialTheme.typography.titleMedium,
                        color = LocalSilverBpColors.current.caution,
                    )
                    Image(
                        bitmap = review.image.asImageBitmap(),
                        contentDescription = stringResource(R.string.ai_data_preview),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                    )
                    Text(stringResource(R.string.photo_review_details), style = MaterialTheme.typography.bodyMedium)
                    review.customPrompt?.let {
                        Text(stringResource(R.string.photo_review_prompt), style = MaterialTheme.typography.titleSmall)
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.ai_data_confirm),
                        onClick = { review.decide(true) },
                        fillWidth = true,
                    )
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.cancel),
                        onClick = { review.decide(false) },
                        fillWidth = true,
                    )
                }
            }
        }
    }
}
