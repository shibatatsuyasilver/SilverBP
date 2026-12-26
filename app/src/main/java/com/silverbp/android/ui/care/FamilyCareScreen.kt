package com.silverbp.android.ui.care

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.care.legacyMedicationDose
import com.silverbp.android.reporting.shareFile
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.ui.coach.medicationChangeLabel
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.NavListRow
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun FamilyCareScreen(onClose: () -> Unit, onPairDevice: () -> Unit, vm: FamilyCareViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val failed by vm.failed.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    var adding by rememberSaveable { mutableStateOf(false) }
    var viewingId by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(topBar = {
        AppTopBar(title = stringResource(R.string.care_title), navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cancel)) }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
            StandardCard {
                Text(stringResource(R.string.care_explanation), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.care_copy_notice),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                NavListRow(title = stringResource(R.string.care_pair), icon = Icons.Filled.Sync, onClick = onPairDevice)
            }
            if (state.loading) CircularProgressIndicator()
            if (failed) Text(stringResource(R.string.care_error), color = MaterialTheme.colorScheme.error)
            ExpressivePrimaryButton(
                text = stringResource(R.string.care_add),
                icon = Icons.Filled.Add,
                onClick = { adding = true },
                enabled = state.members.isNotEmpty() && !busy,
                fillWidth = true,
            )
            if (state.grants.isEmpty() && !state.loading) {
                StandardCard { Text(stringResource(R.string.care_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            state.grants.forEach { item ->
                val grant = item.grant
                val active = grant.isActive(state.now)
                StandardCard(title = grant.memberName.ifBlank { stringResource(R.string.member_me) }) {
                    val recipientName = if (grant.recipientKind == CareRecipientKind.Member)
                        state.members.firstOrNull { it.id == grant.recipientId }?.displayName
                    else state.devices.firstOrNull { it.deviceId == grant.recipientId }?.name
                    Text(stringResource(if (item.incoming) R.string.care_received_from else R.string.care_recipient,
                        if (item.incoming) state.devices.firstOrNull { it.deviceId == grant.sourceDeviceId }?.name ?: grant.sourceDeviceId
                        else recipientName?.ifBlank { stringResource(R.string.member_me) } ?: grant.recipientId))
                    val status = when {
                        state.now >= grant.expiresAt -> R.string.care_expired
                        grant.revokedAt != null -> R.string.care_revoked
                        !active -> R.string.care_expired
                        !item.accepted -> R.string.care_pending
                        else -> R.string.care_active
                    }
                    ReadingStatusLabel(
                        text = stringResource(status),
                        status = when (status) {
                            R.string.care_active -> ReadingStatus.Normal
                            R.string.care_pending -> ReadingStatus.Caution
                            else -> ReadingStatus.High
                        },
                        icon = when (status) {
                            R.string.care_active -> Icons.Filled.Lock
                            R.string.care_pending -> Icons.Filled.Schedule
                            else -> Icons.Filled.Block
                        },
                        pill = true,
                    )
                    HorizontalDivider()
                    Text(
                        CareDataType.entries.filter(grant::includes).joinToString { resources.getString(typeLabel(it)) },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.care_period, date(grant.from), date(grant.until - 1)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.care_expires, dateTime(grant.expiresAt)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (active) {
                        if (item.incoming && !item.accepted) {
                            ExpressiveSecondaryButton(
                                text = stringResource(R.string.care_accept),
                                enabled = !busy,
                                onClick = { vm.accept(grant.id) },
                                fillWidth = true,
                            )
                        }
                        if (item.incoming && item.accepted) {
                            ExpressiveSecondaryButton(
                                text = stringResource(R.string.care_view, item.records.size),
                                onClick = { viewingId = grant.id },
                                fillWidth = true,
                            )
                        }
                        if (!item.incoming && item.accepted) {
                            ExpressiveSecondaryButton(
                                text = stringResource(R.string.care_export),
                                enabled = !busy,
                                onClick = { vm.export(grant.id) { shareFile(context, it, "application/json") } },
                                fillWidth = true,
                            )
                        }
                        TextButton(enabled = !busy, onClick = { vm.revoke(grant.id) }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.care_revoke),
                                color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
    if (adding) CareGrantDialog(state, busy, failed, { adding = false }) { member, kind, recipient, peer, types, from, until, days ->
        vm.create(member, kind, recipient, peer, types, from, until, days) { adding = false }
    }
    // Resolve by id on every update so an open preview clears at expiry/revocation too.
    val viewed = state.grants.firstOrNull { it.grant.id == viewingId && it.grant.isActive(state.now) }
    if (viewed != null) AlertDialog(
        onDismissRequest = { viewingId = null }, title = { Text(stringResource(R.string.care_read_only)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            viewed.records.take(200).forEachIndexed { index, record ->
                if (index > 0) HorizontalDivider()
                Text(
                    "${stringResource(typeLabel(record.type))} · ${dateTime(record.timestamp)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (record.legacyMedicationDose) Text(stringResource(R.string.medication_legacy_dose))
                record.values.forEach { (field, value) ->
                    fieldLabel(field)?.let { label -> Text("${stringResource(label)}: ${careValue(field, value)}") }
                }
            }
            if (viewed.records.isEmpty()) Text(stringResource(R.string.care_no_records))
            if (viewed.records.size > 200) Text(stringResource(R.string.care_more_records, viewed.records.size - 200))
        } }, confirmButton = { TextButton(onClick = { viewingId = null }) { Text(stringResource(R.string.confirm)) } },
    )
}

@Composable
private fun CareGrantDialog(state: FamilyCareState, busy: Boolean, failed: Boolean, onDismiss: () -> Unit,
    onCreate: (String, CareRecipientKind, String, String?, Set<CareDataType>, String, String, Int) -> Unit,
) {
    var memberId by rememberSaveable { mutableStateOf(state.members.firstOrNull()?.id.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(CareRecipientKind.Member) }
    var recipientId by rememberSaveable { mutableStateOf("") }
    var peerId by rememberSaveable { mutableStateOf("") }
    var mask by rememberSaveable { mutableStateOf(CareDataType.BloodPressure.bit) }
    var from by rememberSaveable { mutableStateOf(LocalDate.now().minusDays(29).toString()) }
    var through by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var days by rememberSaveable { mutableStateOf(30) }
    val member = state.members.firstOrNull { it.id == memberId }
    val types = CareDataType.entries.filter { mask and it.bit != 0L && (member?.isOwner == true || it !in CareGrantRepository.OWNER_ONLY_TYPES) }.toSet()
    val validDates = remember(from, through) { runCatching { LocalDate.parse(from) <= LocalDate.parse(through) }.getOrDefault(false) }
    val recipientValid = if (kind == CareRecipientKind.Device) state.devices.any { it.deviceId == peerId }
        else state.members.any { it.id == recipientId && it.id != memberId }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text(stringResource(R.string.care_add)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            Text(stringResource(R.string.care_source), style = MaterialTheme.typography.titleSmall)
            ChoiceRow { state.members.forEach { m -> ExpressiveFilterChip(
                label = m.displayName.ifBlank { stringResource(R.string.member_me) }, selected = m.id == memberId,
                onClick = { memberId = m.id; if (recipientId == memberId) recipientId = "" },
            ) } }
            Text(stringResource(R.string.care_recipient_type), style = MaterialTheme.typography.titleSmall)
            ChoiceRow { CareRecipientKind.entries.forEach { k -> ExpressiveFilterChip(
                label = stringResource(if (k == CareRecipientKind.Member) R.string.care_member else R.string.care_device),
                selected = kind == k, onClick = { kind = k },
            ) } }
            if (kind == CareRecipientKind.Member) ChoiceRow {
                state.members.filter { it.id != memberId }.forEach { m -> ExpressiveFilterChip(
                    label = m.displayName.ifBlank { stringResource(R.string.member_me) }, selected = recipientId == m.id,
                    onClick = { recipientId = m.id },
                ) }
            }
            Text(stringResource(if (kind == CareRecipientKind.Member) R.string.care_optional_device else R.string.care_device))
            ChoiceRow {
                if (kind == CareRecipientKind.Member) ExpressiveFilterChip(label = stringResource(R.string.care_export_only),
                    selected = peerId.isEmpty(), onClick = { peerId = "" })
                state.devices.forEach { device -> ExpressiveFilterChip(label = device.name, selected = peerId == device.deviceId,
                    onClick = { peerId = device.deviceId }) }
            }
            HorizontalDivider()
            Text(stringResource(R.string.care_owner_only), style = MaterialTheme.typography.bodyMedium)
            CareDataType.entries.forEach { type ->
                val enabled = member?.isOwner == true || type !in CareGrantRepository.OWNER_ONLY_TYPES
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = type in types, enabled = enabled, role = Role.Checkbox) { checked ->
                            mask = if (checked) mask or type.bit else mask and type.bit.inv()
                        }
                        .heightIn(min = AppSpacing.touchTarget),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Checkbox(checked = type in types, enabled = enabled, onCheckedChange = null)
                    Text(stringResource(typeLabel(type)), style = MaterialTheme.typography.bodyLarge)
                }
            }
            HorizontalDivider()
            OutlinedTextField(value = from, onValueChange = { from = it }, singleLine = true, label = { Text(stringResource(R.string.care_from)) }, isError = !validDates)
            OutlinedTextField(value = through, onValueChange = { through = it }, singleLine = true, label = { Text(stringResource(R.string.care_through)) }, isError = !validDates)
            Text(stringResource(R.string.care_validity), style = MaterialTheme.typography.titleSmall)
            ChoiceRow { listOf(1, 7, 30, 90).forEach { n -> ExpressiveFilterChip(
                label = stringResource(R.string.visit_summary_days, n), selected = days == n, onClick = { days = n },
            ) } }
            Text(stringResource(R.string.care_confirm_scope))
            if (failed) Text(stringResource(R.string.care_error), color = MaterialTheme.colorScheme.error)
        } },
        confirmButton = { TextButton(enabled = !busy && member != null && recipientValid && types.isNotEmpty() && validDates, onClick = {
            onCreate(memberId, kind, if (kind == CareRecipientKind.Device) peerId else recipientId, peerId.takeIf { it.isNotBlank() }, types, from, through, days)
        }) { Text(stringResource(R.string.care_add)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) { content() }
}

@StringRes
internal fun typeLabel(type: CareDataType): Int = when (type) {
    CareDataType.BloodPressure -> R.string.care_bp
    CareDataType.Glucose -> R.string.care_glucose
    CareDataType.Weight -> R.string.care_weight
    CareDataType.Medication -> R.string.care_medication
    CareDataType.Diet -> R.string.care_diet
    CareDataType.Exercise -> R.string.care_exercise
    CareDataType.Sleep -> R.string.care_sleep
}

private fun date(value: Long): String = Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).toLocalDate().toString()
private fun dateTime(value: Long): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))

@Composable
private fun careValue(field: String, value: String): String = when (field) {
    "changeType" -> stringResource(medicationChangeLabel(value))
    "irregularHeartbeat", "taken", "current" -> stringResource(if (value == "1" || value == "true") R.string.care_yes else R.string.care_no)
    "activeDurationMillis", "durationMillis" -> value.toDoubleOrNull()?.let { "%.1f".format(it / 60_000) } ?: "—"
    "measureContext" -> com.silverbp.android.core.MeasureContext.entries.firstOrNull { it.raw == value }
        ?.let { com.silverbp.android.ui.components.measureContextLabel(it) } ?: "—"
    "sodiumLevelRaw" -> when (value) {
        "low" -> stringResource(R.string.nutrition_sodium_low)
        "mid" -> stringResource(R.string.nutrition_sodium_mid)
        "high" -> stringResource(R.string.nutrition_sodium_high)
        else -> "—"
    }
    "activityKind" -> when (value) {
        "walking" -> stringResource(R.string.exercise_kind_walking)
        "running" -> stringResource(R.string.exercise_kind_running)
        "brisk_walking" -> stringResource(R.string.exercise_kind_brisk_walking)
        "cycling" -> stringResource(R.string.exercise_kind_cycling)
        "treadmill" -> stringResource(R.string.exercise_kind_treadmill)
        "indoor_bike" -> stringResource(R.string.exercise_kind_indoor_bike)
        "elliptical" -> stringResource(R.string.exercise_kind_elliptical)
        "rower" -> stringResource(R.string.exercise_kind_rower)
        "stair_climber" -> stringResource(R.string.exercise_kind_stair_climber)
        "strength" -> stringResource(R.string.care_strength)
        else -> "—"
    }
    else -> value
}

@StringRes
private fun fieldLabel(field: String): Int? = when (field) {
    "systolic" -> R.string.care_field_systolic
    "diastolic" -> R.string.care_field_diastolic
    "pulse" -> R.string.care_field_pulse
    "irregularHeartbeat" -> R.string.care_field_irregular
    "valueMgdl" -> R.string.care_field_glucose
    "measureContext" -> R.string.care_field_context
    "valueKg" -> R.string.care_field_weight
    "name" -> R.string.care_field_name
    "dose" -> R.string.care_field_dose
    "taken" -> R.string.care_field_taken
    "scheduledHour" -> R.string.care_field_hour
    "scheduledMinute" -> R.string.care_field_minute
    "current" -> R.string.care_field_current
    "changeType" -> R.string.medication_changes
    "caloriesKcal" -> R.string.care_field_calories
    "proteinG" -> R.string.care_field_protein
    "carbsG" -> R.string.care_field_carbs
    "fatG" -> R.string.care_field_fat
    "sodiumMg" -> R.string.care_field_sodium
    "sodiumLevelRaw" -> R.string.care_field_sodium_level
    "vegServings" -> R.string.care_field_veg
    "activityKind" -> R.string.care_field_activity
    "activeDurationMillis", "durationMillis" -> R.string.care_field_duration
    "distanceMeters" -> R.string.care_field_distance
    "stepCount" -> R.string.care_field_steps
    "durationMin" -> R.string.care_field_sleep
    else -> null
}
