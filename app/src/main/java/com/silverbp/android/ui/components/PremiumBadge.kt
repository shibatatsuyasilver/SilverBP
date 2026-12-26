package com.silverbp.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape

/**
 * The shared "進階" / "Premium" pill rendered on gated rows (e.g. the
 * "add member" affordance, the PDF detail toggle) so a free user can see at a
 * glance which affordances live behind the subscription.
 *
 * Pure UI: no state, no entitlement coupling. The caller decides *whether* to
 * show it (typically `if (!entitlementManager.isPremium())`). The pill carries
 * its own [R.string.premium_badge_cd] contentDescription so TalkBack announces it once.
 */
@Composable
fun PremiumBadge(modifier: Modifier = Modifier) {
    val cd = stringResource(R.string.premium_badge_cd)
    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.tertiaryContainer, PillShape)
            .padding(horizontal = 10.dp, vertical = AppSpacing.tight)
            .clearAndSetSemantics { contentDescription = cd },
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.WorkspacePremium,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = contentColor,
        )
        Text(
            text = stringResource(R.string.premium_badge_label),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = contentColor,
        )
    }
}
