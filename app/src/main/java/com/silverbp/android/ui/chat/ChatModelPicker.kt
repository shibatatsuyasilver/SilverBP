package com.silverbp.android.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.R
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelAction
import com.silverbp.android.chat.ChatModelDirectory
import com.silverbp.android.chat.ChatModelOption
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.assistantProviders
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.ui.settings.ProviderMark
import com.silverbp.android.ui.settings.palette

@Composable
private fun ChatModelOption.Mark(modifier: Modifier) {
    if (model.backend == RecognitionBackend.AICore) {
        ProviderMark(RecognitionBackend.Cloud, hudColors().cyan, modifier)
    } else {
        ProviderMark(model.backend, model.backend.palette().mark, modifier)
    }
}

private val ReasoningEffort.label get() = when (this) {
    ReasoningEffort.Low -> R.string.hud_low
    ReasoningEffort.Medium -> R.string.hud_medium
    ReasoningEffort.High -> R.string.hud_high
    ReasoningEffort.ExtraHigh -> R.string.hud_extra
}

internal val ChatModelOption.unavailableReason get() = when {
    model.backend == RecognitionBackend.Local -> R.string.provider_not_downloaded
    model.backend == RecognitionBackend.Cloud && model.id.startsWith("gemma-", true) -> R.string.hud_photo_only
    else -> R.string.hud_locked
}

private val ChatModelOption.badge get() = when {
    custom -> R.string.hud_custom
    model.backend == RecognitionBackend.XAI -> R.string.hud_text
    else -> R.string.hud_local
}

@Composable
private fun OptionTag(option: ChatModelOption) {
    val label = option.effort?.coerceAtMost(effortLevelsFor(option.model, true).last())?.label ?: option.badge
    val colors = hudColors()
    Text(
        stringResource(label), fontSize = 11.sp, lineHeight = 17.sp, color = colors.text,
        modifier = Modifier.background(colors.muted.copy(.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

@Composable
internal fun ModelPill(
    option: ChatModelOption?,
    expanded: Boolean,
    enabled: Boolean,
    compact: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = hudColors()
    val action = stringResource(if (expanded) R.string.hud_dismiss else R.string.hud_switch)
    Row(
        modifier.hudPanel(colors, if (expanded) HudPanel.PillOpen else HudPanel.Pill)
            .clip(RoundedCornerShape(11.dp))
            .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = action, onClick = onToggle)
            .heightIn(min = 48.dp).padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 5.dp),
    ) {
        if (option != null) {
            Box {
                option.Mark(Modifier.size(if (compact) 18.dp else 22.dp))
                Spacer(Modifier.size(6.dp).align(Alignment.BottomStart)
                    .background(if (option.available) colors.success else colors.amber, CircleShape))
            }
        }
        FlowRow(
            Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                option?.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.hud_models),
                color = colors.text, fontSize = if (compact) 12.sp else 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
                maxLines = if (option?.custom == true) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            )
            if (option != null && option.title.isNotBlank()) OptionTag(option)
        }
        Icon(Icons.Filled.KeyboardArrowDown, null,
            Modifier.size(if (compact) 16.dp else 19.dp).rotate(if (expanded) 180f else 0f), colors.ice)
    }
}

private val RecognitionBackend.label get() = when (this) {
    RecognitionBackend.Cloud -> R.string.hud_gemini
    RecognitionBackend.OpenAI -> R.string.hud_openai
    RecognitionBackend.XAI -> R.string.hud_xai
    RecognitionBackend.Anthropic -> R.string.hud_anthropic
    RecognitionBackend.Local -> R.string.hud_local
    RecognitionBackend.AICore -> R.string.provider_aicore
}

private val CelestialBody.label get() = when (this) {
    CelestialBody.Moon -> R.string.hud_moon
    CelestialBody.Planet -> R.string.hud_planet
    CelestialBody.Sun -> R.string.hud_sun
    CelestialBody.Galaxy -> R.string.hud_galaxy
    CelestialBody.BlackHole -> R.string.hud_black_hole
    CelestialBody.ElementTile -> R.string.hud_element_tile
    CelestialBody.Nebula -> R.string.hud_nebula
}

private val ChatModelOption.capability get() = when {
    custom -> R.string.hud_custom
    model.backend.supportsImages -> R.string.hud_images
    else -> R.string.hud_text
}
private val ice = Color(0xFF9AC6FF)
private val white = Color(0xFFF2F6FC)
private val glass = Color.White.copy(.08f)

@Composable
internal fun ChatModelPicker(
    directory: ChatModelDirectory,
    categoryCount: Int,
    onSelect: (ChatModel, ReasoningEffort?) -> Unit,
    onRefresh: () -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onEffortChange: (ChatModel, ReasoningEffort) -> Unit = onSelect,
    openGeneration: Int = 0,
    effortSyncNonce: Int = 0,
    initialBackendOverride: RecognitionBackend? = null,
    initialModelIdOverride: String? = null,
    scrubProgressOverride: Float? = null,
    decorativeSpinOverride: Float? = null,
    animTimeSeconds: Float? = null,
) {
    val providers = (assistantProviders + RecognitionBackend.AICore).filter { !directory.groups[it].isNullOrEmpty() }
    if (providers.isEmpty()) return
    val active = directory.active.model
    val requested = initialBackendOverride ?: initialModelIdOverride?.let { id ->
        providers.find { backend -> directory.groups[backend]?.any { it.model.id == id } == true }
    } ?: active.backend
    val initialProvider = requested.takeIf { it in providers } ?: providers.first()
    var provider by remember(providers, initialBackendOverride, initialModelIdOverride) {
        mutableStateOf(initialProvider)
    }
    val options = remember(directory.groups, provider) { orderedCelestialOptions(directory.groups.getValue(provider)) }
    val reduce = reducePickerMotion()
    val scope = rememberCoroutineScope()
    val initialIndex = options.indexOfFirst {
        if (initialModelIdOverride != null) it.model.id == initialModelIdOverride else it.model == active
    }.coerceAtLeast(0)
    // A settings emission following an effort edit must not reset the carousel to its active model.
    val carousel = remember(options.map { it.model }, initialModelIdOverride, reduce) {
        CelestialCarousel(initialIndex, options.lastIndex, reduce, scope)
    }
    // AnimatedVisibility can keep the previous preview alive throughout the exit animation.
    LaunchedEffect(openGeneration) {
        provider = initialProvider
        carousel.reset(initialIndex)
    }
    val fixedTime = animTimeSeconds?.takeIf { it.isFinite() }
    val fixedSpin = decorativeSpinOverride?.takeIf { it.isFinite() }
    carousel.Animate(!reduce && fixedTime == null)
    val option = options[carousel.index]
    val levels = effortLevelsFor(option.model, option.effort != null)
    val saved = option.effort ?: ReasoningEffort.Low
    var chosen by remember(option.model, saved, effortSyncNonce, openGeneration) { mutableStateOf(saved) }
    val initial = effortToProgress(chosen, levels)
    val progress = scrubProgressOverride?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        ?: carousel.scrub.takeIf { it.isFinite() } ?: initial
    val level = progressToEffort(progress, levels).takeIf { levels.isNotEmpty() }
    val badge = stringResource(level?.label ?: option.badge)
    val haptics = LocalHapticFeedback.current
    val confirm by rememberUpdatedState { onSelect(option.model, chosen.takeIf { it != saved }) }
    val commit by rememberUpdatedState<(ReasoningEffort) -> Unit> {
        chosen = it
        onEffortChange(option.model, it)
    }
    var info by remember(openGeneration) { mutableStateOf<ChatModelOption?>(null) }
    BackHandler(onBack = onDismiss)
    val title = stringResource(R.string.hud_models)
    val card = RoundedCornerShape(24.dp)
    val tall = provider == RecognitionBackend.Cloud || provider == RecognitionBackend.XAI
    BoxWithConstraints(
        modifier.widthIn(max = 384.dp).fillMaxWidth().height(if (tall) 466.dp else 426.dp)
            .semantics { paneTitle = title }
            .clip(card).border(1.dp, Color.White.copy(.16f), card),
    ) {
        CelestialSky(options, carousel, fixedTime, Modifier.matchParentSize())
        val gated = option.action != ChatModelAction.Select
        val compact = maxHeight < (if (gated) 386.dp else 334.dp) * LocalDensity.current.fontScale
        Column(
            Modifier.fillMaxSize().then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ProviderChips(providers, provider, { provider = it }, onRefresh, onManage, reduce)
            val about = stringResource(R.string.hud_info, option.title)
            Column(
                Modifier.testTag("chat.info.${option.model.id}").clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClickLabel = about) { info = option.copy(effort = level) }
                    .heightIn(min = 52.dp).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(badge, color = ice, fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(option.title, Modifier.weight(1f, fill = false), color = white, fontSize = 16.sp,
                        lineHeight = 25.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("  ›", color = white, fontSize = 18.sp, lineHeight = 25.sp)
                }
            }
            if (gated) GateAction(option, confirm)
            val description = stringResource(R.string.hud_body_description, option.title,
                stringResource(provider.label), stringResource(option.body.label), badge)
            val actions = stageActions(carousel, options.lastIndex, level, levels, commit)
            val selectLabel = stringResource(when (option.action) {
                ChatModelAction.Select -> R.string.hud_switch
                ChatModelAction.ConfirmGemini -> R.string.hud_confirm
                ChatModelAction.OpenSettings -> R.string.hud_settings
            })
            CelestialStage(
                options, carousel, progress, fixedTime, fixedSpin,
                Modifier.fillMaxWidth().then(if (compact) Modifier.height(220.dp) else Modifier.weight(1f))
                    .testTag("chat.model.${option.model.id}")
                    .semantics {
                        role = Role.Button
                        contentDescription = description
                        customActions = actions
                        onClick(selectLabel) { confirm(); true }
                    }
                    .carouselGestures(carousel, option.body, levels, initial,
                        onTick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) },
                        onCommit = { commit(it) }, onConfirm = { confirm() }),
            )
            PickerFooter(option, levels, level, commit)
        }
    }
    info?.let { ModelInfoDialog(it, categoryCount, directory.geminiPaidConfirmed) { info = null } }
}

@Composable
private fun stageActions(
    carousel: CelestialCarousel,
    lastIndex: Int,
    current: ReasoningEffort?,
    levels: List<ReasoningEffort>,
    commit: (ReasoningEffort) -> Unit,
): List<CustomAccessibilityAction> {
    val actions = mutableListOf<CustomAccessibilityAction>()
    if (carousel.index < lastIndex) {
        actions += CustomAccessibilityAction(stringResource(R.string.hud_next_model)) { carousel.move(1); true }
    }
    if (carousel.index > 0) {
        actions += CustomAccessibilityAction(stringResource(R.string.hud_previous_model)) { carousel.move(-1); true }
    }
    if (current != null) {
        val index = levels.indexOf(current)
        if (index < levels.lastIndex) {
            actions += CustomAccessibilityAction(stringResource(R.string.hud_increase_effort)) {
                commit(levels[index + 1])
                true
            }
        }
        if (index > 0) {
            actions += CustomAccessibilityAction(stringResource(R.string.hud_decrease_effort)) {
                commit(levels[index - 1])
                true
            }
        }
    }
    return actions
}

@Composable
private fun ProviderChips(
    providers: List<RecognitionBackend>,
    active: RecognitionBackend,
    onProvider: (RecognitionBackend) -> Unit,
    onRefresh: () -> Unit,
    onManage: () -> Unit,
    reduce: Boolean,
) {
    Row(Modifier.fillMaxWidth().padding(start = 13.dp, end = 4.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            providers.forEach { provider ->
                val selected = provider == active
                val requester = remember(provider) { BringIntoViewRequester() }
                LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
                Box(
                    Modifier.bringIntoViewRequester(requester).testTag("chat.provider.${provider.name}")
                        .selectable(selected, role = Role.Tab) { onProvider(provider) }
                        .widthIn(min = 48.dp).heightIn(min = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(provider.label), fontSize = 11.sp, lineHeight = 16.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = 0.sp,
                        color = if (selected) white else Color(0xFFABB9CF),
                        modifier = Modifier.background(if (selected) Color(0xFF192F50) else glass, CircleShape)
                            .border(1.dp, if (selected) ice else Color.White.copy(.16f), CircleShape)
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
            }
        }
        var rotation by remember { mutableFloatStateOf(0f) }
        val angle by animateFloatAsState(rotation, label = "refresh")
        IconButton(onClick = { if (!reduce) rotation += 360f; onRefresh() }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Refresh, stringResource(R.string.hud_refresh), Modifier.size(20.dp).rotate(angle), white)
        }
        IconButton(onClick = onManage, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Outlined.Settings, stringResource(R.string.hud_manage), Modifier.size(20.dp), white)
        }
    }
}

@Composable
private fun GateAction(option: ChatModelOption, confirm: () -> Unit) {
    val label = if (option.available) stringResource(R.string.hud_confirm)
    else stringResource(option.unavailableReason) + " · " + stringResource(R.string.hud_settings)
    Box(
        Modifier.testTag("chat.gate.${option.model.id}").clickable(role = Role.Button, onClick = confirm)
            .heightIn(min = 48.dp).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color(0xFFFFCD86), fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
            lineHeight = 18.sp, textAlign = TextAlign.Center,
            modifier = Modifier.background(Color(0xFF352716), CircleShape)
                .border(1.dp, Color(0x8BFFBE67), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp))
    }
}

@Composable
private fun PickerFooter(
    option: ChatModelOption,
    levels: List<ReasoningEffort>,
    current: ReasoningEffort?,
    commit: (ReasoningEffort) -> Unit,
) {
    val provider = option.model.backend
    Row(
        Modifier.fillMaxWidth().padding(start = 9.dp, end = 17.dp, bottom = 6.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            if (provider == RecognitionBackend.XAI) {
                Spacer(Modifier.padding(start = 12.dp).size(6.dp).background(white, CircleShape))
                Text(stringResource(R.string.hud_xai_flagship), Modifier.padding(start = 7.dp),
                    color = Color(0xFFA6B5CC), fontSize = 11.sp, lineHeight = 16.sp)
            }
            levels.forEachIndexed { index, level ->
                val selected = current == level
                val label = stringResource(R.string.hud_choose_effort, option.title) + " · " + stringResource(level.label)
                Canvas(
                    Modifier.weight(1f, fill = false).size(48.dp).testTag("chat.level.${level.name}")
                        .selectable(selected, role = Role.RadioButton) { commit(level) }
                        .semantics { contentDescription = label },
                ) { drawEffortDot(option, index, selected) }
            }
        }
        Text(
            stringResource(option.capability), color = Color(0xFFCEDBED), fontSize = 11.sp, lineHeight = 16.sp,
            modifier = Modifier.background(glass, CircleShape).border(1.dp, Color(0x48AFC5E3), CircleShape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ModelInfoDialog(item: ChatModelOption, categoryCount: Int, paid: Boolean, onDismiss: () -> Unit) {
    val provider = item.model.backend
    val description = when {
        item.custom -> R.string.hud_info_custom
        provider == RecognitionBackend.Cloud -> R.string.hud_info_gemini
        provider == RecognitionBackend.OpenAI -> R.string.hud_info_openai
        provider == RecognitionBackend.Anthropic -> R.string.hud_info_anthropic
        provider == RecognitionBackend.XAI -> R.string.hud_info_xai
        else -> R.string.hud_info_local
    }
    val details = buildString {
        append(stringResource(provider.label) + " · " + stringResource(item.capability))
        append("\n\n" + stringResource(description))
        if (provider == RecognitionBackend.Cloud && paid) append("\n" + stringResource(R.string.hud_paid))
        item.effort?.let { effort ->
            val detail = when (effort) {
                ReasoningEffort.Low -> R.string.hud_low_detail
                ReasoningEffort.Medium -> R.string.hud_medium_detail
                ReasoningEffort.High -> R.string.hud_high_detail
                ReasoningEffort.ExtraHigh -> R.string.hud_extra_detail
            }
            append("\n\n" + stringResource(R.string.hud_effort) + " · " + stringResource(effort.label))
            append("\n" + stringResource(detail))
            append("\n" + stringResource(R.string.hud_effort_note))
        }
        append("\n\n" + item.model.id)
        if (provider.isCloud) append("\n\n" + stringResource(R.string.hud_status, categoryCount, HealthCategory.entries.size))
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(item.title) },
        text = { Text(details, Modifier.verticalScroll(rememberScrollState()), fontSize = 17.sp, lineHeight = 26.sp) },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
