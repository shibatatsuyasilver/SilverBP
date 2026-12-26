package com.silverbp.android.ui.paywall

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.BuildConfig
import com.silverbp.android.R
import com.silverbp.android.billing.Entitlement
import com.silverbp.android.billing.PREMIUM_PRODUCT_ID
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape

/**
 * The subscription paywall, shown as a [ModalBottomSheet] over whatever screen
 * triggered it (mirrors [com.silverbp.android.ui.member.MemberEditorSheet]'s
 * structure: scrollable Column, navigation-bar padding, big elderly-friendly
 * type). Hosted once by [PaywallHost]; opened via [PaywallController.show].
 *
 * Layout (top→bottom):
 *  - contextual gate header (only when [reason] names a gate),
 *  - title + family-payer framing subtitle,
 *  - benefit bullets,
 *  - two price cards (monthly / yearly — yearly badged "best value" + the
 *    7-day-trial chip when Play reports a trial offer),
 *  - Subscribe (launches the selected plan's Play flow),
 *  - Restore purchases + Manage subscription deep link,
 *  - graceful "not available" placeholder when Play returned no products.
 *
 * Auto-dismisses once [EntitlementManager.entitlement] flips to Premium (the
 * purchase listener resolves asynchronously after the Play sheet completes).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaywallSheet(
    reason: GateReason,
    sheetState: SheetState,
    onDismiss: () -> Unit,
    vm: PaywallViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val entitlement by ServiceLocator.entitlementManager.entitlement.collectAsStateWithLifecycle()

    // Selected plan: default to yearly (best value) once available, else monthly.
    var selected by remember { mutableStateOf<String?>(null) }
    val effectiveSelected = selected
        ?: state.yearly?.basePlanId
        ?: state.monthly?.basePlanId

    // Close automatically the moment the real entitlement resolves to Premium —
    // covers a successful purchase as well as a "restore" that found a sub.
    LaunchedEffect(entitlement) {
        if (entitlement == Entitlement.Premium) onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = AppSpacing.screenH)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(reason.titleRes ?: R.string.paywall_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.paywall_close))
                }
            }
            if (reason.titleRes != null) {
                Text(
                    stringResource(R.string.gate_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.paywall_title),
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            Text(
                stringResource(R.string.paywall_subtitle),
                style = MaterialTheme.typography.bodyLarge,
            )

            // Benefit bullets.
            StandardCard {
                BenefitRow(stringResource(R.string.paywall_benefit_members))
                BenefitRow(stringResource(R.string.paywall_benefit_pdf))
                BenefitRow(stringResource(R.string.paywall_benefit_ai))
            }

            // Family-payer framing (the adult child pays for the elder).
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
                    // Emulator / not-yet-published: no products. Never crash —
                    // show a graceful note and still offer "restore".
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

            // Restore + manage are always available (an existing subscriber may
            // open this even when product details didn't load).
            TextButton(
                onClick = { vm.restorePurchases() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.paywall_restore))
            }
            TextButton(
                onClick = { openManageSubscription(context) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.paywall_manage))
            }
            TextButton(
                onClick = { openTermsPolicy(context) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.paywall_terms))
            }

            state.message?.let { SubscriptionMessage(it) }
        }
    }
}

@Composable
private fun BenefitRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}

/** Shared selection and price treatment for the full page and the contextual sheet. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubscriptionPlanCard(
    planLabel: String,
    priceText: String,
    bestValue: Boolean,
    freeTrial: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val cardCd = stringResource(R.string.paywall_plan_card_cd, planLabel, priceText)
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    StandardCard(
        modifier = Modifier
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = AppSpacing.touchTarget)
            .then(if (selected) Modifier.border(2.dp, colors.primary, shape) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = cardCd },
        containerColor = if (selected) colors.primaryContainer else colors.surface,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
                ) {
                    Text(
                        planLabel,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                    if (bestValue) {
                        Text(
                            stringResource(R.string.paywall_plan_best_value),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.onTertiaryContainer,
                            modifier = Modifier.background(colors.tertiaryContainer, PillShape)
                                .padding(horizontal = AppSpacing.itemGap, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    priceText,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                if (freeTrial) {
                    Text(
                        stringResource(R.string.paywall_plan_free_trial),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.primary,
                    )
                }
            }
            RadioButton(selected = selected, onClick = null)
        }
    }
}

@Composable
internal fun SubscriptionMessage(message: PaywallViewModel.PaywallMessage) {
    val label = when (message) {
        PaywallViewModel.PaywallMessage.RestoreFound -> R.string.paywall_restore_found
        PaywallViewModel.PaywallMessage.RestoreNone -> R.string.paywall_restore_none
        PaywallViewModel.PaywallMessage.Pending -> R.string.paywall_pending
        PaywallViewModel.PaywallMessage.Unavailable -> R.string.paywall_unavailable
    }
    ReadingStatusLabel(
        text = stringResource(label),
        status = when (message) {
            PaywallViewModel.PaywallMessage.RestoreFound -> ReadingStatus.Normal
            PaywallViewModel.PaywallMessage.RestoreNone -> null
            PaywallViewModel.PaywallMessage.Pending -> ReadingStatus.Caution
            PaywallViewModel.PaywallMessage.Unavailable -> ReadingStatus.High
        },
        icon = if (message == PaywallViewModel.PaywallMessage.Pending) Icons.Filled.Schedule else null,
    )
}

fun openTermsPolicy(context: Context) {
    openUrl(context, BuildConfig.TERMS_POLICY_URL)
}

/**
 * Deep-link to the Play subscription management page for this product. Shared by
 * the paywall's "Manage subscription" button and the Settings Premium card's
 * manage CTA (so an existing subscriber goes straight to Play, not via the sheet).
 */
fun openManageSubscription(context: Context) {
    val url = "https://play.google.com/store/account/subscriptions" +
        "?sku=$PREMIUM_PRODUCT_ID&package=${context.packageName}"
    openUrl(context, url)
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
        )
    }
}

/** Walk the ContextWrapper chain to the hosting Activity for the billing flow. */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
