package com.silverbp.android.ui.premium

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.billing.Entitlement
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.paywall.PaywallViewModel
import com.silverbp.android.ui.paywall.SubscriptionMessage
import com.silverbp.android.ui.paywall.SubscriptionPlanCard
import com.silverbp.android.ui.paywall.openManageSubscription
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

/**
 * Full-screen Premium subscription page — the prominent, icon-led replacement for
 * the old plain Settings card. Opened from the Today top-bar crown
 * ([com.silverbp.android.ui.today.TodayScreen]) via the `premium` route.
 *
 * Reuses the existing billing stack: [PaywallViewModel] for the live Play plans +
 * purchase/restore, [openManageSubscription] for the Play deep link, and the real
 * [com.silverbp.android.billing.EntitlementManager.entitlement] to pick the state:
 *  - FREE → hero crown + 5 benefits + family note + month/year plan cards +
 *    Subscribe CTA + Restore + Manage.
 *  - PREMIUM → hero crown + "Premium — active" + unlocked list + Manage.
 *
 * Unlike the gate [com.silverbp.android.ui.paywall.PaywallSheet] this is not a
 * modal and does NOT auto-dismiss on purchase — it flips to the active state in
 * place so a subscriber sees a confirmation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PremiumScreen(
    onClose: () -> Unit,
    vm: PaywallViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val entitlement by ServiceLocator.entitlementManager.entitlement.collectAsStateWithLifecycle()
    val isPremium = entitlement == Entitlement.Premium

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.premium_badge_label),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.paywall_close),
                        )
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
                .padding(horizontal = AppSpacing.screenH)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            PremiumHero(isPremium = isPremium)

            if (isPremium) {
                ActiveState(onManage = { openManageSubscription(context) })
            } else {
                UpsellState(context = context, state = state, vm = vm)
            }
        }
    }
}

/** Keep subscription state above the list of benefits and plans. */
@Composable
private fun PremiumHero(isPremium: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Box(
            modifier = Modifier.size(56.dp).background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.WorkspacePremium,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(32.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            if (isPremium) {
                ReadingStatusLabel(
                    text = stringResource(R.string.settings_premium_status_premium),
                    status = ReadingStatus.Normal,
                    pill = true,
                )
            } else {
                Text(
                    stringResource(R.string.paywall_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
            Text(
                stringResource(if (isPremium) R.string.premium_active_thanks else R.string.paywall_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** FREE state: benefits + family note + plan cards + CTA + restore/manage. */
@Composable
private fun UpsellState(
    context: Context,
    state: PaywallViewModel.UiState,
    vm: PaywallViewModel,
) {
    var selected by remember { mutableStateOf<String?>(null) }
    val effectiveSelected = selected ?: state.yearly?.basePlanId ?: state.monthly?.basePlanId

    BenefitsCard(
        benefits = listOf(
            stringResource(R.string.paywall_benefit_members),
            stringResource(R.string.paywall_benefit_glucose),
            stringResource(R.string.paywall_benefit_pdf),
            stringResource(R.string.paywall_benefit_ai_coach),
            stringResource(R.string.paywall_benefit_ai_chat),
        ),
    )

    Text(
        stringResource(R.string.paywall_family_note),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    when {
        state.loading -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.paywall_loading))
            }
        }

        !state.available -> {
            Text(
                stringResource(R.string.paywall_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        else -> {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.selectableGroup(),
            ) {
                state.yearly?.let { plan ->
                    SubscriptionPlanCard(
                        planLabel = stringResource(R.string.paywall_plan_yearly),
                        priceText = stringResource(R.string.paywall_plan_price_yearly, plan.formattedPrice),
                        bestValue = true,
                        freeTrial = plan.hasFreeTrial,
                        selected = effectiveSelected == plan.basePlanId,
                        onSelect = { selected = plan.basePlanId },
                    )
                }
                state.monthly?.let { plan ->
                    SubscriptionPlanCard(
                        planLabel = stringResource(R.string.paywall_plan_monthly),
                        priceText = stringResource(R.string.paywall_plan_price_monthly, plan.formattedPrice),
                        bestValue = false,
                        freeTrial = plan.hasFreeTrial,
                        selected = effectiveSelected == plan.basePlanId,
                        onSelect = { selected = plan.basePlanId },
                    )
                }
            }

            ExpressivePrimaryButton(
                text = stringResource(R.string.paywall_subscribe),
                onClick = {
                    val plan = when (effectiveSelected) {
                        state.yearly?.basePlanId -> state.yearly
                        state.monthly?.basePlanId -> state.monthly
                        else -> null
                    } ?: return@ExpressivePrimaryButton
                    context.findActivity()?.let { vm.launchPurchase(it, plan) }
                },
                enabled = effectiveSelected != null,
                fillWidth = true,
            )
        }
    }

    TextButton(onClick = { vm.restorePurchases() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.paywall_restore))
    }
    TextButton(onClick = { openManageSubscription(context) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.paywall_manage))
    }

    state.message?.let { SubscriptionMessage(it) }
}

/** PREMIUM state: the unlocked-features list + a Manage button. No plan cards. */
@Composable
private fun ActiveState(onManage: () -> Unit) {
    BenefitsCard(
        title = stringResource(R.string.premium_unlocked_title),
        benefits = listOf(
            stringResource(R.string.paywall_benefit_members),
            stringResource(R.string.paywall_benefit_glucose),
            stringResource(R.string.paywall_benefit_pdf),
            stringResource(R.string.paywall_benefit_ai_coach),
            stringResource(R.string.paywall_benefit_ai_chat),
        ),
        checkTint = LocalSilverBpColors.current.normal,
    )
    ExpressivePrimaryButton(
        text = stringResource(R.string.paywall_manage),
        onClick = onManage,
        fillWidth = true,
    )
}

/** A surface card listing benefit rows, each with a coloured check. */
@Composable
private fun BenefitsCard(
    benefits: List<String>,
    title: String? = null,
    checkTint: Color = MaterialTheme.colorScheme.primary,
) {
    StandardCard(
        title = title,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        benefits.forEach { BenefitRow(it, checkTint) }
    }
}

@Composable
private fun BenefitRow(text: String, tint: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}

/** Walk the ContextWrapper chain to the hosting Activity for the billing flow. */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
