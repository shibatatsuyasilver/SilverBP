package com.silverbp.android.ui.member

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.Member
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.NavListRow
import com.silverbp.android.ui.components.SettingsDivider
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape
import kotlinx.coroutines.launch

/**
 * TopAppBar chip that shows the current member's avatar + name and opens a sheet
 * to switch between active members or jump to member management (roadmap §3-6).
 *
 * Hidden entirely when only one active member exists, so single-user installs are
 * unaffected (mirrors the enableCoach "default unchanged" philosophy). Reads its
 * own state straight off [ServiceLocator] — it's a self-contained app-bar widget,
 * not tied to any screen ViewModel.
 *
 * @param currentId can be hoisted so the chip and timeline use the same selection.
 * @param onManageMembers navigates to [com.silverbp.android.ui.nav.Routes.MEMBER_MANAGE].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemberSwitcherChip(
    currentId: String = ServiceLocator.currentMemberStore.flow.collectAsStateWithLifecycle(initialValue = "").value,
    onManageMembers: () -> Unit,
) {
    val repo = remember { ServiceLocator.memberRepository }
    val store = remember { ServiceLocator.currentMemberStore }
    val scope = rememberCoroutineScope()

    val members by repo.observeActive().collectAsStateWithLifecycle(initialValue = emptyList())

    // 只有一位成員時完全隱藏 — 現有單人使用者無感.
    if (members.size <= 1) return

    val current = members.firstOrNull { it.id.toString() == currentId } ?: members.first()
    var showSheet by remember { mutableStateOf(false) }

    // TalkBack reads the chip as "Recording for <name>, tap to switch member" —
    // the avatar/name inside are decorative once the chip carries this label.
    val chipCd = stringResource(R.string.member_switcher_cd_current, displayNameOrFallback(current))

    Surface(
        onClick = { showSheet = true },
        shape = PillShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .padding(end = AppSpacing.tight)
            .widthIn(max = LocalConfiguration.current.screenWidthDp.dp * 0.4f)
            .heightIn(min = AppSpacing.touchTarget)
            .semantics { contentDescription = chipCd },
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MemberAvatar(current, size = 30.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                displayNameOrFallback(current),
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }

    if (showSheet) {
        val sheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .padding(horizontal = AppSpacing.screenH)
                    .padding(bottom = AppSpacing.screenV),
            ) {
                StandardCard(
                    title = stringResource(R.string.member_switcher_sheet_title),
                    contentPadding = AppSpacing.compactCardPadding,
                ) {
                    Column(Modifier.selectableGroup()) {
                        members.forEach { member ->
                            MemberRow(
                                member = member,
                                selected = member.id == current.id,
                                onClick = {
                                    scope.launch { store.setCurrent(member.id.toString()) }
                                    showSheet = false
                                },
                            )
                        }
                    }
                    SettingsDivider()
                    NavListRow(
                        title = stringResource(R.string.member_manage_entry),
                        icon = Icons.Filled.Group,
                        onClick = {
                            showSheet = false
                            onManageMembers()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MemberRow(member: Member, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = AppSpacing.touchTarget)
            .padding(AppSpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MemberAvatar(member, size = 36.dp)
        Spacer(Modifier.width(16.dp))
        Text(
            displayNameOrFallback(member),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Coloured circle with the member's first character. Local to the chip; the
 *  management screen has its own copy at a different size. */
@Composable
private fun MemberAvatar(member: Member, size: Dp) {
    val name = displayNameOrFallback(member)
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(MemberPalette.colorFor(member.colorIndex)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(1).uppercase(),
            color = MemberPalette.onColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Owner with an empty name shows the localized "Me"; a blank non-owner shows a neutral label. */
@Composable
internal fun displayNameOrFallback(member: Member): String =
    member.displayName.ifBlank {
        stringResource(if (member.isOwner) R.string.member_me else R.string.member_unnamed)
    }
